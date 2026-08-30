"""Сборщик данных одной машины: связывает клиент, нормализацию и публикацию."""

from __future__ import annotations

import logging
import threading
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

from .client import DatTailer, Em63Client
from .config import MachineConfig
from .health import Metrics
from .models import Em63Error, ParameterInfo
from .normalize import (
    build_alarm_event,
    build_shot_record,
    decode_machine_status,
    detect_shot_gap,
)
from .parser import parse_event_dat, parse_report_dat, parse_status_dat
from .publisher import Publisher

log = logging.getLogger(__name__)


@dataclass(slots=True)
class MachineCollector:
    """Периодический сбор данных с одной машины и публикация наверх."""

    config: MachineConfig
    publisher: Publisher
    topic_prefix: str = "plant/site/area/line"
    client: Em63Client = field(init=False)
    metrics: Metrics = field(init=False)
    parameters: dict[str, ParameterInfo] = field(default_factory=dict, init=False)
    _tailers: dict[str, DatTailer] = field(default_factory=dict, init=False)
    _last_cycle_count: int | None = field(default=None, init=False)
    _active_alarms: dict[str, str] = field(default_factory=dict, init=False)

    def __post_init__(self) -> None:
        self.client = Em63Client(
            session_dir=self.config.session_dir,
            work_dir=self.config.work_dir,
            max_sessions=self.config.max_sessions,
            response_timeout=self.config.response_timeout,
            allow_writes=self.config.allow_writes,
        )
        self.metrics = Metrics(machine_id=self.config.machine_id)

    @property
    def base_topic(self) -> str:
        return f"{self.topic_prefix}/{self.config.machine_id}"

    # --- пусконаладка -------------------------------------------------------

    def setup(self) -> None:
        """Проверить связь, выгрузить паспорт машины и запустить задания."""
        self.client.cleanup_stale_sessions(self.config.stale_file_age)

        if not self.client.connect():
            raise Em63Error(f"машина {self.config.machine_id} не отвечает на CONNECT")

        try:
            self.parameters = self.client.getid()
            log.info(
                "машина %s: получен паспорт, %d параметров",
                self.config.machine_id,
                len(self.parameters),
            )
        except Em63Error as error:
            log.warning("машина %s: GETID недоступен (%s)", self.config.machine_id, error)

        shot_target = self.config.work_dir / "shots.dat"
        status_target = self.config.work_dir / "status.dat"
        alarm_target = self.config.work_dir / "alarms.dat"

        self.client.start_shot_report(self._supported(self.config.shot_parameters), shot_target)
        self.client.start_status_report(
            self._supported(self.config.status_parameters),
            status_target,
            interval_seconds=self.config.status_interval,
        )
        self.client.start_alarm_log(alarm_target)

        self._tailers = {
            "shots": DatTailer(path=shot_target, mode="APPEND"),
            "status": DatTailer(path=status_target, mode="REWRITE"),
            "alarms": DatTailer(path=alarm_target, mode="APPEND"),
        }

        if self.config.sync_clock and self.config.allow_writes:
            self.client.sync_clock()

    def _supported(self, requested: list[str]) -> list[str]:
        """Отфильтровать параметры, которых нет в паспорте машины.

        Запрос неподдерживаемого токена приводит к ошибке всего задания, поэтому
        список сверяется с ответом GETID. Если паспорт недоступен, список
        передаётся как есть.
        """
        if not self.parameters:
            return requested

        supported = [name for name in requested if name in self.parameters]
        missing = sorted(set(requested) - set(supported))
        if missing:
            log.warning(
                "машина %s: параметры не поддерживаются и исключены: %s",
                self.config.machine_id,
                ", ".join(missing),
            )
        return supported

    # --- цикл сбора ---------------------------------------------------------

    def poll_once(self) -> int:
        """Прочитать новые данные и опубликовать их. Возвращает число сообщений."""
        published = 0
        try:
            published += self._collect_shots()
            published += self._collect_status()
            published += self._collect_alarms()
            self.metrics.mark_success()
        except Exception as error:  # noqa: BLE001 - сбор не должен падать целиком
            self.metrics.mark_error()
            log.exception("машина %s: ошибка сбора (%s)", self.config.machine_id, error)

        self._publish_health()
        return published

    def run(self, stop: threading.Event) -> None:
        """Основной цикл до установки события остановки."""
        self.setup()
        while not stop.is_set():
            self.poll_once()
            stop.wait(self.config.poll_interval)

    # --- отдельные потоки данных -------------------------------------------

    def _collect_shots(self) -> int:
        chunk = self._tailers["shots"].read_new()
        if not chunk.strip():
            return 0

        _, records = parse_report_dat(chunk)
        now = _utcnow()
        published = 0

        for values in records:
            record = build_shot_record(self.config.machine_id, values, now)
            gap = detect_shot_gap(self._last_cycle_count, record.cycle_count)
            if gap:
                self.metrics.increment("shot_gap_detected_total", gap)
                log.warning(
                    "машина %s: пропущено отливок по счётчику ActCntCyc: %d",
                    self.config.machine_id,
                    gap,
                )
            if record.cycle_count is not None:
                self._last_cycle_count = record.cycle_count

            self._track_clock_offset(record.machine_time, now)
            self.publisher.publish(f"{self.base_topic}/shot", record.to_payload())
            self.metrics.increment("em63_shots_total")
            published += 1

        return published

    def _collect_status(self) -> int:
        chunk = self._tailers["status"].read_new()
        if not chunk.strip():
            return 0

        values = parse_status_dat(chunk)
        if not values:
            return 0

        payload: dict[str, object] = {
            "machine_id": self.config.machine_id,
            "gateway_time": _utcnow().isoformat(),
            "values": values,
        }
        raw_status = values.get("ActStsMach")
        if raw_status is not None:
            status = decode_machine_status(str(raw_status))
            payload["state"] = {
                "powered": status.powered,
                "mode": status.mode,
                "assistance_required": status.assistance_required,
                "last_cycle_bad": status.last_cycle_bad,
                "alarm_active": status.alarm_active,
                "producing": status.producing,
            }

        self.publisher.publish(f"{self.base_topic}/status", payload)
        return 1

    def _collect_alarms(self) -> int:
        chunk = self._tailers["alarms"].read_new()
        if not chunk.strip():
            return 0

        now = _utcnow()
        published = 0
        for row in parse_event_dat(chunk):
            event = build_alarm_event(self.config.machine_id, row, now)
            if self._is_duplicate(event.code, event.active):
                continue
            self.publisher.publish(f"{self.base_topic}/alarm", event.to_payload())
            self.metrics.increment("em63_alarms_total")
            published += 1
        return published

    def _is_duplicate(self, code: str, active: bool) -> bool:
        """Отсечь повторную публикацию уже известного состояния аварии.

        Журнал аварий может перечитываться целиком после перезапуска задания,
        поэтому состояние каждой аварии отслеживается отдельно.
        """
        state = "1" if active else "0"
        if self._active_alarms.get(code) == state:
            return True
        self._active_alarms[code] = state
        return False

    def _track_clock_offset(self, machine_time: datetime | None, now: datetime) -> None:
        """Расхождение часов машины и шлюза — косвенный признак севшей батареи."""
        if machine_time is None:
            return
        reference = machine_time
        if reference.tzinfo is None:
            reference = reference.replace(tzinfo=timezone.utc)
        self.metrics.set("gateway_clock_offset_seconds", (now - reference).total_seconds())

    def _publish_health(self) -> None:
        self.publisher.publish(
            f"{self.base_topic}/health",
            {
                "machine_id": self.config.machine_id,
                "gateway_time": _utcnow().isoformat(),
                "metrics": self.metrics.snapshot(),
            },
        )

    def write_metrics_file(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(self.metrics.render_prometheus(), encoding="utf-8")


def _utcnow() -> datetime:
    return datetime.now(timezone.utc)
