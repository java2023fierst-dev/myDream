"""Модели данных шлюза EUROMAP 63."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from typing import Any

Value = float | int | str | bool | None


@dataclass(frozen=True, slots=True)
class ParameterInfo:
    """Описание параметра машины из ответа на команду GETID."""

    name: str
    data_type: str
    integer_digits: int
    fractional_digits: int
    writable: bool
    unit: str
    description: str

    @property
    def is_numeric(self) -> bool:
        return self.data_type.upper() == "N"


@dataclass(frozen=True, slots=True)
class SessionResponse:
    """Ответ сессионного уровня на одну команду из файла SESSnnnn.REQ."""

    identifier: str
    processed: bool
    info: str = ""
    error_class: str = ""
    error_code: str = ""
    description: str = ""

    @property
    def failed(self) -> bool:
        return not self.processed


@dataclass(frozen=True, slots=True)
class JobCommandResult:
    """Ответ представительского уровня на одну команду из JOB-файла."""

    index: int
    processed: bool
    info: str = ""
    error_class: str = ""
    error_code: str = ""
    timestamp: datetime | None = None

    @property
    def failed(self) -> bool:
        return not self.processed


@dataclass(frozen=True, slots=True)
class MachineStatus:
    """Расшифровка пятисимвольного поля ActStsMach."""

    raw: str
    powered: bool
    mode: str
    assistance_required: bool
    last_cycle_bad: bool
    alarm_active: bool

    @property
    def producing(self) -> bool:
        return self.powered and self.mode in ("AUTOMATIC", "SEMI_AUTOMATIC")


@dataclass(frozen=True, slots=True)
class ShotRecord:
    """Одна строка поциклового отчёта — данные одной отливки."""

    machine_id: str
    gateway_time: datetime
    values: dict[str, Value] = field(default_factory=dict)
    machine_time: datetime | None = None
    sequence: int | None = None

    @property
    def cycle_count(self) -> int | None:
        raw = self.values.get("ActCntCyc")
        return int(raw) if isinstance(raw, (int, float)) else None

    def to_payload(self) -> dict[str, Any]:
        return {
            "machine_id": self.machine_id,
            "gateway_time": self.gateway_time.isoformat(),
            "machine_time": self.machine_time.isoformat() if self.machine_time else None,
            "sequence": self.sequence,
            "values": dict(self.values),
        }


@dataclass(frozen=True, slots=True)
class AlarmEvent:
    """Запись журнала аварий (команда EVENT ALARMS)."""

    machine_id: str
    gateway_time: datetime
    index: int
    active: bool
    code: str
    text: str
    machine_time: datetime | None = None
    cycle_count: int | None = None

    def to_payload(self) -> dict[str, Any]:
        return {
            "machine_id": self.machine_id,
            "gateway_time": self.gateway_time.isoformat(),
            "machine_time": self.machine_time.isoformat() if self.machine_time else None,
            "index": self.index,
            "active": self.active,
            "code": self.code,
            "text": self.text,
            "cycle_count": self.cycle_count,
        }


class Em63Error(RuntimeError):
    """Ошибка обмена по EUROMAP 63."""


class SessionTimeout(Em63Error):
    """Машина не ответила на файл-запрос сессии за отведённое время."""


class NoFreeSession(Em63Error):
    """Все номера сессий из пула MaxSessions заняты."""
