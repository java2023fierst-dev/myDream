"""Метрики здоровья самого шлюза.

Без этих метрик остановленную машину невозможно отличить от сломанного сбора
данных — это отдельно оговорено в документе 04 (раздел «Здоровье сбора данных»).
"""

from __future__ import annotations

import threading
import time
from dataclasses import dataclass, field

_HELP = {
    "em63_session_success_total": "Успешно завершённые сессии EUROMAP 63",
    "em63_session_errors_total": "Сессии EUROMAP 63, завершившиеся ошибкой",
    "em63_last_success_timestamp": "Unix-время последнего успешного чтения данных",
    "em63_stale_files_removed_total": "Удалённые осиротевшие файлы каталога сессий",
    "em63_shots_total": "Прочитанные записи отливок",
    "em63_alarms_total": "Прочитанные события журнала аварий",
    "shot_gap_detected_total": "Пропущенные отливки по счётчику ActCntCyc",
    "gateway_queue_depth": "Глубина буфера неотправленных сообщений",
    "gateway_clock_offset_seconds": "Расхождение часов машины и шлюза",
    "gateway_publish_errors_total": "Ошибки публикации в систему мониторинга",
    "mqtt_connected": "Состояние подключения к брокеру MQTT (1/0)",
}


@dataclass
class Metrics:
    """Потокобезопасный набор счётчиков и датчиков в формате Prometheus."""

    machine_id: str
    _counters: dict[str, float] = field(default_factory=dict)
    _gauges: dict[str, float] = field(default_factory=dict)
    _lock: threading.Lock = field(default_factory=threading.Lock)

    def increment(self, name: str, amount: float = 1.0) -> None:
        with self._lock:
            self._counters[name] = self._counters.get(name, 0.0) + amount

    def set(self, name: str, value: float) -> None:
        with self._lock:
            self._gauges[name] = float(value)

    def mark_success(self) -> None:
        self.increment("em63_session_success_total")
        self.set("em63_last_success_timestamp", time.time())

    def mark_error(self) -> None:
        self.increment("em63_session_errors_total")

    def snapshot(self) -> dict[str, float]:
        with self._lock:
            return {**self._counters, **self._gauges}

    def render_prometheus(self) -> str:
        """Отрисовать метрики в text exposition format."""
        lines: list[str] = []
        for name, value in sorted(self.snapshot().items()):
            if name in _HELP:
                lines.append(f"# HELP {name} {_HELP[name]}")
                lines.append(f"# TYPE {name} {'counter' if name.endswith('_total') else 'gauge'}")
            lines.append(f'{name}{{machine="{self.machine_id}"}} {value:g}')
        return "\n".join(lines) + "\n"
