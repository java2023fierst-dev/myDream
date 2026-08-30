"""Нормализация значений машины к модели данных системы мониторинга."""

from __future__ import annotations

from datetime import datetime

from .models import AlarmEvent, MachineStatus, ShotRecord, Value
from .parser import parse_timestamp

MODE_BY_CODE = {
    "A": "AUTOMATIC",
    "S": "SEMI_AUTOMATIC",
    "M": "MANUAL",
    "U": "SETUP",
    "H": "HOLD_TO_RUN",
    "C": "COMMISSIONING",
    "I": "IDLE",
    "0": "UNKNOWN",
}


def decode_machine_status(raw: str) -> MachineStatus:
    """Расшифровать поле ActStsMach (5 символов) в структуру состояния.

    Позиции: питание / режим / вызов оператора / брак последнего цикла / авария.
    """
    field = (raw or "").strip().strip('"').ljust(5, "0")[:5]
    return MachineStatus(
        raw=field,
        powered=field[0] == "0",
        mode=MODE_BY_CODE.get(field[1].upper(), "UNKNOWN"),
        assistance_required=field[2] == "2",
        last_cycle_bad=field[3] == "1",
        alarm_active=field[4] == "1",
    )


def build_shot_record(
    machine_id: str,
    values: dict[str, Value],
    gateway_time: datetime,
) -> ShotRecord:
    """Собрать запись отливки из строки поциклового отчёта.

    Поля DATE, TIME и COUNT — служебные: они задают время машины и порядковый
    номер строки отчёта, поэтому в набор технологических значений не попадают.
    """
    payload = dict(values)
    date_field = payload.pop("DATE", None)
    time_field = payload.pop("TIME", None)
    sequence = payload.pop("COUNT", None)

    machine_time = None
    if date_field is not None and time_field is not None:
        machine_time = parse_timestamp(str(date_field), str(time_field))

    return ShotRecord(
        machine_id=machine_id,
        gateway_time=gateway_time,
        values=payload,
        machine_time=machine_time,
        sequence=int(sequence) if isinstance(sequence, (int, float)) else None,
    )


def build_alarm_event(
    machine_id: str,
    row: dict[str, Value],
    gateway_time: datetime,
) -> AlarmEvent:
    """Собрать событие аварии из строки журнала."""
    machine_time = row.get("machine_time")
    cycle_count = row.get("cycle_count")
    return AlarmEvent(
        machine_id=machine_id,
        gateway_time=gateway_time,
        index=int(row.get("index") or 0),
        active=bool(row.get("active")),
        code=str(row.get("code") or ""),
        text=str(row.get("text") or ""),
        machine_time=machine_time if isinstance(machine_time, datetime) else None,
        cycle_count=int(cycle_count) if isinstance(cycle_count, (int, float)) else None,
    )


def detect_shot_gap(previous: int | None, current: int | None) -> int:
    """Число пропущенных отливок между двумя значениями счётчика циклов.

    Сброс счётчика (например, после потери данных при севшей батарее) пропуском
    не считается — иначе один сброс дал бы выброс на весь диапазон счётчика.
    """
    if previous is None or current is None or current <= previous:
        return 0
    return current - previous - 1
