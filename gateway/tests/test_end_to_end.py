"""Сквозной тест: симулятор машины → шлюз → публикация."""

from __future__ import annotations

import json
import threading
import time
from pathlib import Path

import pytest

from em63_gateway.config import MachineConfig
from em63_gateway.publisher import BufferedPublisher, JsonlPublisher
from em63_gateway.runner import MachineCollector
from em63_gateway.simulator import MachineSimulator


class _FlakyPublisher:
    """Приёмник, который «падает» первые N раз — проверка store-and-forward."""

    def __init__(self, failures: int) -> None:
        self.remaining_failures = failures
        self.messages: list[tuple[str, dict]] = []

    def publish(self, topic: str, payload: dict) -> None:
        if self.remaining_failures > 0:
            self.remaining_failures -= 1
            raise RuntimeError("брокер недоступен")
        self.messages.append((topic, payload))

    def close(self) -> None:
        return None


@pytest.fixture()
def environment(tmp_path):
    simulator = MachineSimulator(
        session_dir=tmp_path / "session", machine_id="IMM-E2E", cycle_time=8.0
    )
    config = MachineConfig(
        machine_id="imm-e2e",
        session_dir=simulator.session_dir,
        work_dir=tmp_path / "work",
        poll_interval=0.05,
        status_interval=1,
        response_timeout=3.0,
    )
    return simulator, config


def _pump(simulator: MachineSimulator, action, timeout: float = 5.0):
    """Выполнить действие шлюза, параллельно обслуживая запросы симулятора."""
    result: dict[str, object] = {}

    def worker() -> None:
        try:
            result["value"] = action()
        except Exception as error:  # noqa: BLE001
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
    return result.get("value")


def test_full_chain_publishes_shots_status_and_alarms(environment, tmp_path):
    simulator, config = environment
    output = tmp_path / "out.jsonl"
    collector = MachineCollector(
        config=config,
        publisher=JsonlPublisher(path=output),
        topic_prefix="plant/test/line-a",
    )

    _pump(simulator, collector.setup)

    assert "ActCntCyc" in collector.parameters
    for _ in range(5):
        simulator.run_cycle()
    simulator.raise_alarm("0010", "Clamping force too high", active=True)
    simulator.tick_time_reports()

    collector.poll_once()

    messages = [json.loads(line) for line in output.read_text(encoding="utf-8").splitlines()]
    topics = [message["topic"] for message in messages]

    shots = [m for m in messages if m["topic"].endswith("/shot")]
    alarms = [m for m in messages if m["topic"].endswith("/alarm")]
    statuses = [m for m in messages if m["topic"].endswith("/status")]

    assert len(shots) == 5
    assert len(alarms) == 1
    assert statuses, "статусный отчёт не опубликован"
    assert all(topic.startswith("plant/test/line-a/imm-e2e/") for topic in topics)

    first_shot = shots[0]["payload"]
    assert first_shot["values"]["ActCntCyc"] == 1
    assert first_shot["values"]["ActTimCyc"] > 0
    assert "ActStrCsh[1]" in first_shot["values"]
    assert first_shot["machine_time"] is not None
    assert first_shot["sequence"] == 1

    alarm = alarms[0]["payload"]
    assert alarm["code"] == "0010"
    assert alarm["active"] is True
    assert alarm["text"] == "Clamping force too high"

    state = statuses[-1]["payload"]["state"]
    assert state["mode"] == "AUTOMATIC"
    assert state["alarm_active"] is True
    assert state["producing"] is True


def test_unsupported_parameters_are_dropped_from_report(environment):
    simulator, config = environment
    config.shot_parameters = ["ActCntCyc", "ActTimCyc", "@NoSuchParameter"]
    collector = MachineCollector(config=config, publisher=JsonlPublisher(path=config.work_dir / "o.jsonl"))

    _pump(simulator, collector.setup)
    simulator.run_cycle()
    collector.poll_once()

    lines = (config.work_dir / "o.jsonl").read_text(encoding="utf-8").splitlines()
    shot = next(
        json.loads(line)["payload"]
        for line in lines
        if json.loads(line)["topic"].endswith("/shot")
    )
    assert "@NoSuchParameter" not in shot["values"]
    assert shot["values"]["ActCntCyc"] == 1


def test_shot_gap_is_detected_and_counted(environment):
    simulator, config = environment
    collector = MachineCollector(config=config, publisher=JsonlPublisher(path=config.work_dir / "o.jsonl"))

    _pump(simulator, collector.setup)
    simulator.run_cycle()
    collector.poll_once()

    simulator.cycle_count += 3
    simulator.run_cycle()
    collector.poll_once()

    assert collector.metrics.snapshot()["shot_gap_detected_total"] == 3


def test_duplicate_alarm_states_are_not_republished(environment):
    simulator, config = environment
    collector = MachineCollector(config=config, publisher=JsonlPublisher(path=config.work_dir / "o.jsonl"))

    _pump(simulator, collector.setup)
    simulator.raise_alarm("0003", "Value out of range", active=True)
    collector.poll_once()
    simulator.raise_alarm("0003", "Value out of range", active=True)
    collector.poll_once()
    simulator.raise_alarm("0003", "Value out of range", active=False)
    collector.poll_once()

    assert collector.metrics.snapshot()["em63_alarms_total"] == 2


def test_buffered_publisher_resends_after_outage():
    flaky = _FlakyPublisher(failures=3)
    buffered = BufferedPublisher(target=flaky)

    for index in range(3):
        buffered.publish("topic", {"n": index})
    assert flaky.messages == []
    assert buffered.queue_depth == 3

    buffered.publish("topic", {"n": 3})

    assert [payload["n"] for _, payload in flaky.messages] == [0, 1, 2, 3]
    assert buffered.queue_depth == 0


def test_buffered_publisher_drops_oldest_when_queue_is_full():
    flaky = _FlakyPublisher(failures=1_000)
    buffered = BufferedPublisher(target=flaky, max_queue=10)

    for index in range(25):
        buffered.publish("topic", {"n": index})

    assert buffered.queue_depth == 10


def test_metrics_render_in_prometheus_format(environment):
    simulator, config = environment
    collector = MachineCollector(config=config, publisher=JsonlPublisher(path=config.work_dir / "o.jsonl"))
    _pump(simulator, collector.setup)
    simulator.run_cycle()
    collector.poll_once()

    rendered = collector.metrics.render_prometheus()
    assert 'em63_shots_total{machine="imm-e2e"}' in rendered
    assert "# TYPE em63_shots_total counter" in rendered
    assert "em63_last_success_timestamp" in rendered


def test_collector_survives_unavailable_machine(environment, tmp_path):
    simulator, config = environment
    collector = MachineCollector(config=config, publisher=JsonlPublisher(path=tmp_path / "o.jsonl"))
    _pump(simulator, collector.setup)

    # Каталог сессий и данные исчезли — сбор не должен падать, только считать ошибки.
    for path in Path(config.work_dir).glob("*.dat"):
        path.unlink()

    assert collector.poll_once() == 0
    assert collector.metrics.snapshot()["em63_session_success_total"] >= 1
