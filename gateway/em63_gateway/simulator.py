"""Симулятор ТПА с интерфейсом EUROMAP 63.

Отвечает на файлы-запросы сессий, выполняет JOB-задания и генерирует данные
литьевого цикла. Нужен, чтобы проверять шлюз, дашборды и правила оповещений
без доступа к реальной машине.
"""

from __future__ import annotations

import logging
import math
import random
import threading
import time
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path

from .models import JobCommandResult, SessionResponse
from .protocol import (
    SESSION_FILENAME_RE,
    EventSpec,
    GetIdSpec,
    ReportSpec,
    SetSpec,
    build_job_response,
    build_session_response,
    parse_job_file,
    parse_session_request,
)

log = logging.getLogger(__name__)

#: Паспорт параметров, которые «поддерживает» смоделированная машина.
PARAMETER_CATALOG: dict[str, tuple[str, int, int, int, str, str]] = {
    "ActStsMach": ("A", 5, 0, 0, "", "Actual Machine Status"),
    "ActStsCyc": ("A", 64, 0, 0, "", "Actual Cycle Status"),
    "ActCntCyc": ("N", 8, 0, 0, "Cycles", "Actual Cycle Count"),
    "ActCntPrt": ("N", 8, 0, 0, "Count", "Piece Counter"),
    "ActCntCycRej": ("N", 8, 0, 0, "Cycles", "Production Rejects - Process Control"),
    "ActCntPrtRej": ("N", 8, 0, 0, "Parts", "Production Rejects Parts"),
    "ActTimCyc": ("N", 3, 1, 0, "Seconds", "Actual Cycle Time"),
    "SetTimCyc": ("N", 3, 1, 1, "Seconds", "Overall Cycle Time Setpoint"),
    "ActTimFill[1]": ("N", 3, 2, 0, "Seconds", "Actual Fill Time for injection unit 1"),
    "ActTimPlst[1]": ("N", 3, 2, 0, "Seconds", "Actual Plasticization Time"),
    "ActStrCsh[1]": ("N", 3, 2, 0, "mm", "Actual Stroke Position at Cushion"),
    "ActPrsXfrHyd[1]": ("N", 4, 1, 0, "bar", "Hydraulic Pressure at Transfer"),
    "ActPrsHldHydMax": ("N", 4, 1, 0, "bar", "Hold Hydraulic Pressure Actual Maximum"),
    "ActPrsMachHydMax": ("N", 4, 1, 0, "bar", "Machine Hydraulic Pressure Maximum"),
    "ActSpdPlstAve[1]": ("N", 4, 1, 0, "RPM", "Plasticization Speed Actual Average"),
    "ActFrcClp": ("N", 5, 1, 0, "KN", "Clamp Force Actual"),
    "ActTmpMlt": ("N", 3, 1, 0, "Celsius", "Melt Actual Temperature"),
    "ActTmpOil": ("N", 3, 1, 0, "Celsius", "Oil Actual Temperature"),
    "ActTmpCab": ("N", 3, 1, 0, "Celsius", "Cabinet Actual Temperature"),
    "ActTmpBrlZn[1,1]": ("N", 3, 1, 0, "Celsius", "Barrel Zone 1 Actual Temperature"),
    "ActTmpBrlZn[1,2]": ("N", 3, 1, 0, "Celsius", "Barrel Zone 2 Actual Temperature"),
    "ActTmpBrlZn[1,3]": ("N", 3, 1, 0, "Celsius", "Barrel Zone 3 Actual Temperature"),
    "SetTmpBrlZn[1,1]": ("N", 3, 1, 1, "Celsius", "Barrel Zone 1 Set Temperature"),
    "SetDescJob": ("A", 256, 0, 1, "", "Job Name / Description"),
    "SetDescPrt": ("A", 256, 0, 1, "", "Part Name / Description"),
    "SetDescMld": ("A", 256, 0, 1, "", "Mold Name / Description"),
    "SetRecMld": ("A", 256, 0, 1, "", "Mold Setup (Recipe) File Name"),
    "SetDescOp": ("A", 256, 0, 1, "", "Operator ID"),
    "SetTimMach": ("A", 14, 0, 1, "", "Clock Synchronization"),
}


@dataclass(slots=True)
class _ActiveReport:
    spec: ReportSpec
    header_written: bool = False
    last_time_emit: float = 0.0


@dataclass(slots=True)
class MachineSimulator:
    """Файловый эмулятор машины с интерфейсом EUROMAP 63."""

    session_dir: Path
    machine_id: str = "IMM-SIM-01"
    max_sessions: int = 4
    cycle_time: float = 12.0
    reject_rate: float = 0.02
    seed: int = 1

    cycle_count: int = 0
    part_count: int = 0
    reject_count: int = 0
    mode: str = "A"
    alarm_active: bool = False

    _reports: list[_ActiveReport] = field(default_factory=list, init=False)
    _events: list[EventSpec] = field(default_factory=list, init=False)
    _event_index: int = field(default=0, init=False)
    _random: random.Random = field(init=False)
    _settings: dict[str, str] = field(default_factory=dict, init=False)

    def __post_init__(self) -> None:
        self.session_dir = Path(self.session_dir)
        self.session_dir.mkdir(parents=True, exist_ok=True)
        self._random = random.Random(self.seed)
        self._settings = {
            "SetDescJob": "ORDER-4711",
            "SetDescPrt": "Cap 28mm",
            "SetDescMld": "MOLD-1314",
            "SetRecMld": "cap28_v3",
            "SetDescOp": "op-17",
            "SetTimCyc": f"{self.cycle_time:.1f}",
        }
        self._write_machine_ini()

    # --- обработка запросов -------------------------------------------------

    def process_pending_sessions(self) -> int:
        """Обработать все файлы-запросы, лежащие в каталоге сессий."""
        handled = 0
        for path in sorted(self.session_dir.glob("SESS*.REQ")):
            match = SESSION_FILENAME_RE.match(path.name)
            if not match:
                continue
            try:
                self._handle_session(path, int(match.group(1)))
                handled += 1
            except OSError:
                continue
        return handled

    def _handle_session(self, request_path: Path, number: int) -> None:
        text = request_path.read_text(encoding="latin-1", errors="replace")
        responses: list[SessionResponse] = []

        for command in parse_session_request(text):
            if command.command == "CONNECT":
                responses.append(
                    SessionResponse(command.identifier, True, info=f"{self.machine_id}")
                )
            elif command.command == "EXECUTE" and command.argument:
                responses.append(self._execute_job(command.identifier, command.argument))
            else:
                responses.append(
                    SessionResponse(
                        command.identifier,
                        False,
                        error_class="05",
                        error_code="00000011",
                        description="Invalid session command.",
                    )
                )

        response_path = self.session_dir / f"SESS{number:04d}.RSP"
        response_path.write_text(build_session_response(responses), encoding="latin-1")
        request_path.unlink(missing_ok=True)

    def _execute_job(self, identifier: str, job_path_text: str) -> SessionResponse:
        job_path = Path(job_path_text)
        if not job_path.exists():
            return SessionResponse(
                identifier,
                False,
                error_class="05",
                error_code="00000014",
                description="Job file not found.",
            )

        job = parse_job_file(job_path.read_text(encoding="latin-1", errors="replace"))
        results = [JobCommandResult(index=1, processed=True, info="JOB command")]

        for index, command in enumerate(job.commands, start=2):
            results.append(self._apply_job_command(index, command))

        if job.response_path:
            Path(job.response_path).write_text(
                build_job_response(results), encoding="latin-1"
            )
        return SessionResponse(identifier, True)

    def _apply_job_command(self, index: int, command: object) -> JobCommandResult:
        if isinstance(command, ReportSpec):
            self._reports = [r for r in self._reports if r.spec.name != command.name]
            if command.mode == "REWRITE":
                Path(command.target).unlink(missing_ok=True)
            self._reports.append(_ActiveReport(spec=command))
            return JobCommandResult(index=index, processed=True, info="REPORT command")

        if isinstance(command, EventSpec):
            self._events = [e for e in self._events if e.name != command.name]
            if command.mode == "REWRITE":
                Path(command.target).unlink(missing_ok=True)
            self._events.append(command)
            return JobCommandResult(index=index, processed=True, info="EVENT command")

        if isinstance(command, GetIdSpec):
            self._write_getid(Path(command.target))
            return JobCommandResult(index=index, processed=True, info="GETID command")

        if isinstance(command, SetSpec):
            catalog = PARAMETER_CATALOG.get(command.token)
            if catalog is None or catalog[3] != 1:
                return JobCommandResult(
                    index=index,
                    processed=False,
                    info="SET value out of range",
                    error_class="06",
                    error_code="00000021",
                )
            self._settings[command.token] = str(command.value)
            return JobCommandResult(index=index, processed=True, info="SET command")

        return JobCommandResult(
            index=index,
            processed=False,
            info="Unsupported command",
            error_class="06",
            error_code="00000015",
        )

    # --- генерация данных ---------------------------------------------------

    def run_cycle(self, moment: datetime | None = None) -> dict[str, str]:
        """Отработать один литьевой цикл и записать данные в активные отчёты."""
        now = moment or datetime.now()
        self.cycle_count += 1
        self.part_count += 4

        rejected = self._random.random() < self.reject_rate
        if rejected:
            self.reject_count += 1

        values = self._sample(now, rejected)

        for report in self._reports:
            if report.spec.cyclic.upper().startswith("SHOT"):
                self._append_report(report, values, now)

        return values

    def tick_time_reports(self, now: datetime | None = None) -> None:
        """Обновить отчёты с периодом по времени (CYCLIC TIME hh:mm:ss)."""
        moment = now or datetime.now()
        monotonic = time.monotonic()

        for report in self._reports:
            cyclic = report.spec.cyclic.upper()
            if not cyclic.startswith("TIME"):
                continue
            interval = _parse_interval(cyclic)
            if monotonic - report.last_time_emit < interval:
                continue
            report.last_time_emit = monotonic
            values = self._sample(moment, rejected=False)
            if report.spec.mode == "REWRITE":
                report.header_written = False
                Path(report.spec.target).unlink(missing_ok=True)
            self._append_report(report, values, moment)

    def raise_alarm(self, code: str, text: str, active: bool = True) -> None:
        """Записать событие в активные журналы аварий."""
        self.alarm_active = active
        self._event_index += 1
        now = datetime.now()
        line = (
            f"{self._event_index},{now.strftime('%Y%m%d')},{now.strftime('%H:%M:%S')},"
            f"{self.cycle_count},{1 if active else 0},{code},\"{text}\"\n"
        )
        for event in self._events:
            target = Path(event.target)
            target.parent.mkdir(parents=True, exist_ok=True)
            with target.open("a", encoding="latin-1") as handle:
                handle.write(line)

    def _sample(self, now: datetime, rejected: bool) -> dict[str, str]:
        """Смоделировать значения параметров одного цикла."""
        rnd = self._random
        drift = math.sin(self.cycle_count / 40.0)
        cycle_time = self.cycle_time + rnd.gauss(0, 0.15)

        pool: dict[str, str] = {
            "DATE": now.strftime("%Y%m%d"),
            "TIME": now.strftime("%H:%M:%S"),
            "COUNT": str(self.cycle_count),
            "ActStsMach": self._status_field(),
            "ActStsCyc": "" if self.mode == "A" else "Machine not in automatic mode",
            "ActCntCyc": str(self.cycle_count),
            "ActCntPrt": str(self.part_count),
            "ActCntCycRej": str(self.reject_count),
            "ActCntPrtRej": str(self.reject_count * 4),
            "ActTimCyc": f"{cycle_time:.2f}",
            "SetTimCyc": self._settings.get("SetTimCyc", "12.0"),
            "ActTimFill[1]": f"{0.62 + rnd.gauss(0, 0.02):.3f}",
            "ActTimPlst[1]": f"{4.10 + rnd.gauss(0, 0.08):.3f}",
            "ActStrCsh[1]": f"{5.4 + drift * 0.2 + rnd.gauss(0, 0.06):.3f}",
            "ActPrsXfrHyd[1]": f"{132.0 + rnd.gauss(0, 1.5):.1f}",
            "ActPrsHldHydMax": f"{96.0 + rnd.gauss(0, 1.0):.1f}",
            "ActPrsMachHydMax": f"{148.0 + rnd.gauss(0, 2.0):.1f}",
            "ActSpdPlstAve[1]": f"{118.0 + rnd.gauss(0, 3.0):.1f}",
            "ActFrcClp": f"{1_600.0 + rnd.gauss(0, 6.0):.1f}",
            "ActTmpMlt": f"{238.0 + rnd.gauss(0, 0.8):.1f}",
            "ActTmpOil": f"{44.0 + drift + rnd.gauss(0, 0.3):.1f}",
            "ActTmpCab": f"{38.0 + drift * 2 + rnd.gauss(0, 0.4):.1f}",
            "ActTmpBrlZn[1,1]": f"{215.0 + rnd.gauss(0, 0.5):.1f}",
            "ActTmpBrlZn[1,2]": f"{228.0 + rnd.gauss(0, 0.5):.1f}",
            "ActTmpBrlZn[1,3]": f"{240.0 + rnd.gauss(0, 0.5):.1f}",
            "SetTmpBrlZn[1,1]": "215.0",
        }
        pool.update({key: value for key, value in self._settings.items() if key in PARAMETER_CATALOG})

        if rejected:
            pool["ActStrCsh[1]"] = f"{2.1 + rnd.gauss(0, 0.1):.3f}"
        return pool

    def _status_field(self) -> str:
        return f"0{self.mode}00{'1' if self.alarm_active else '0'}"

    def _append_report(
        self, report: _ActiveReport, values: dict[str, str], now: datetime
    ) -> None:
        target = Path(report.spec.target)
        target.parent.mkdir(parents=True, exist_ok=True)
        parameters = list(report.spec.parameters)

        needs_header = not target.exists() or target.stat().st_size == 0
        with target.open("a", encoding="latin-1") as handle:
            if needs_header:
                handle.write(",".join(parameters) + "\n")
                report.header_written = True
            handle.write(
                ",".join(_quote(values.get(name, "")) for name in parameters) + "\n"
            )

    def _write_getid(self, target: Path) -> None:
        target.parent.mkdir(parents=True, exist_ok=True)
        lines = [
            f'{name},{spec[0]},{spec[1]},{spec[2]},{spec[3]},"{spec[4]}","{spec[5]}"'
            for name, spec in PARAMETER_CATALOG.items()
        ]
        target.write_text("\n".join(lines) + "\n", encoding="latin-1")

    def _write_machine_ini(self) -> None:
        content = (
            "[MACHINES]\n"
            f"1={self.machine_id}\n"
            "\n"
            f"[{self.machine_id}]\n"
            f"SESSIONPATH={self.session_dir}\n"
            f"MAXSESSIONS={self.max_sessions}\n"
        )
        (self.session_dir / "MACHINE.INI").write_text(content, encoding="latin-1")


@dataclass(slots=True)
class SimulatorThread:
    """Фоновый запуск симулятора: обработка запросов и генерация циклов."""

    simulator: MachineSimulator
    cycle_period: float = 1.0
    poll_period: float = 0.05
    _stop: threading.Event = field(default_factory=threading.Event, init=False)
    _thread: threading.Thread | None = field(default=None, init=False)

    def start(self) -> None:
        self._thread = threading.Thread(target=self._loop, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=5.0)

    def wait(self, timeout: float) -> bool:
        """Подождать остановки; возвращает True, если симулятор остановлен."""
        return self._stop.wait(timeout)

    def _loop(self) -> None:
        next_cycle = time.monotonic() + self.cycle_period
        while not self._stop.is_set():
            self.simulator.process_pending_sessions()
            self.simulator.tick_time_reports()
            if time.monotonic() >= next_cycle:
                self.simulator.run_cycle()
                next_cycle = time.monotonic() + self.cycle_period
            self._stop.wait(self.poll_period)


def _parse_interval(cyclic: str) -> float:
    """Разобрать `TIME hh:mm:ss` в секунды."""
    parts = cyclic.split()
    if len(parts) < 2 or ":" not in parts[1]:
        return 10.0
    try:
        hours, minutes, seconds = (int(value) for value in parts[1].split(":"))
    except ValueError:
        return 10.0
    return max(hours * 3600 + minutes * 60 + seconds, 1)


def _quote(value: str) -> str:
    return f'"{value}"' if ("," in value or '"' in value) else value
