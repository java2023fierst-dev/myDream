"""Тесты клиента каталога сессий и инкрементального чтения данных."""

from __future__ import annotations

import time

import pytest

from em63_gateway.client import DatTailer, Em63Client
from em63_gateway.models import Em63Error, NoFreeSession, SessionTimeout
from em63_gateway.protocol import SetSpec, connect_command, session_filename
from em63_gateway.simulator import MachineSimulator


@pytest.fixture()
def simulator(tmp_path):
    return MachineSimulator(session_dir=tmp_path / "session", machine_id="IMM-TEST")


@pytest.fixture()
def client(tmp_path, simulator):
    return Em63Client(
        session_dir=simulator.session_dir,
        work_dir=tmp_path / "work",
        max_sessions=4,
        response_timeout=2.0,
        poll_interval=0.01,
    )


def test_acquire_session_number_skips_occupied_slots(client):
    (client.session_dir / session_filename(0, "REQ")).write_text("x")
    (client.session_dir / session_filename(1, "RSP")).write_text("x")
    assert client.acquire_session_number() == 2


def test_acquire_session_number_raises_when_pool_exhausted(client):
    for number in range(client.max_sessions):
        (client.session_dir / session_filename(number, "REQ")).write_text("x")
    with pytest.raises(NoFreeSession):
        client.acquire_session_number()


def test_run_session_times_out_without_machine(client):
    with pytest.raises(SessionTimeout):
        client.run_session([connect_command()])


def test_run_session_cleans_up_after_timeout(client):
    with pytest.raises(SessionTimeout):
        client.run_session([connect_command()])
    assert not list(client.session_dir.glob("SESS*.REQ"))


def test_connect_against_simulator(client, simulator):
    _drive(simulator, lambda: client.connect(), expect=True)


def test_getid_returns_machine_passport(client, simulator):
    parameters = _drive(simulator, client.getid)
    assert "ActCntCyc" in parameters
    assert parameters["ActCntCyc"].unit == "Cycles"
    assert parameters["SetTimCyc"].writable is True
    assert parameters["ActCntCyc"].writable is False


def test_session_files_are_removed_after_exchange(client, simulator):
    _drive(simulator, client.connect)
    leftovers = [p.name for p in client.session_dir.glob("SESS*")]
    assert leftovers == []


def test_writes_are_rejected_unless_explicitly_allowed(client):
    with pytest.raises(Em63Error, match="allow_writes"):
        client.execute([SetSpec(token="SetTimCyc", value=11.0)], "setter")


def test_cleanup_stale_sessions_removes_only_old_files(client):
    fresh = client.session_dir / session_filename(0, "REQ")
    stale = client.session_dir / session_filename(1, "RSP")
    fresh.write_text("x")
    stale.write_text("x")
    old = time.time() - 3600
    import os

    os.utime(stale, (old, old))

    removed = client.cleanup_stale_sessions(max_age_seconds=300)
    assert removed == 1
    assert fresh.exists()
    assert not stale.exists()


def test_dat_tailer_returns_only_new_complete_lines(tmp_path):
    path = tmp_path / "shots.dat"
    path.write_text("A,B\n1,2\n", encoding="latin-1")
    tailer = DatTailer(path=path)

    assert tailer.read_new() == "A,B\n1,2\n"
    assert tailer.read_new() == ""

    with path.open("a", encoding="latin-1") as handle:
        handle.write("3,4\n5,6\n")
    assert tailer.read_new() == "A,B\n3,4\n5,6\n"


def test_dat_tailer_ignores_partially_written_line(tmp_path):
    path = tmp_path / "shots.dat"
    path.write_text("A,B\n", encoding="latin-1")
    tailer = DatTailer(path=path)
    tailer.read_new()

    with path.open("a", encoding="latin-1") as handle:
        handle.write("7,")
    assert tailer.read_new() == ""

    with path.open("a", encoding="latin-1") as handle:
        handle.write("8\n")
    assert tailer.read_new() == "A,B\n7,8\n"


def test_dat_tailer_handles_rewrite_of_identical_length(tmp_path):
    path = tmp_path / "status.dat"
    path.write_text("ActStsMach 0A000\n", encoding="latin-1")
    tailer = DatTailer(path=path, mode="REWRITE")
    assert "0A000" in tailer.read_new()

    # Перезапись той же длины: детектируется по содержимому, а не по размеру
    # или времени модификации.
    path.write_text("ActStsMach 0S001\n", encoding="latin-1")
    assert "0S001" in tailer.read_new()


def test_dat_tailer_skips_unchanged_snapshot(tmp_path):
    path = tmp_path / "status.dat"
    path.write_text("ActStsMach 0A000\n", encoding="latin-1")
    tailer = DatTailer(path=path, mode="REWRITE")

    assert tailer.read_new() != ""
    assert tailer.read_new() == ""

    path.write_text("ActStsMach 0A000\n", encoding="latin-1")
    assert tailer.read_new() == ""


def _drive(simulator: MachineSimulator, action, expect=None, timeout: float = 3.0):
    """Выполнить действие клиента, параллельно прокручивая симулятор машины."""
    import threading

    result: dict[str, object] = {}

    def worker() -> None:
        try:
            result["value"] = action()
        except Exception as error:  # noqa: BLE001 - пробрасываем в основной поток
            result["error"] = error

    thread = threading.Thread(target=worker)
    thread.start()

    deadline = time.monotonic() + timeout
    while thread.is_alive() and time.monotonic() < deadline:
        simulator.process_pending_sessions()
        time.sleep(0.01)
    thread.join(timeout=1.0)

    if "error" in result:
        raise result["error"]  # type: ignore[misc]
    if expect is not None:
        assert result["value"] == expect
    return result.get("value")
