"""Прикладной уровень EUROMAP 63: разбор файлов данных (.DAT) и MACHINE.INI."""

from __future__ import annotations

import configparser
import re
from datetime import datetime
from typing import Iterator

from .models import ParameterInfo, Value

_NUMERIC_RE = re.compile(r"^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?$")


def coerce(raw: str) -> Value:
    """Привести текстовое поле файла .DAT к числу, строке или None."""
    text = raw.strip().strip('"')
    if not text:
        return None
    if _NUMERIC_RE.match(text):
        number = float(text)
        return int(number) if number.is_integer() and "." not in text else number
    return text


def split_fields(line: str) -> list[str]:
    """Разбить строку по запятым с учётом кавычек и квадратных скобок.

    Обычный CSV-разбор здесь не подходит: имена массивных параметров содержат
    запятую внутри индекса (`ActTmpBrlZn[1,1]`, `SetDescMat[2,1]`), и такие
    имена машины пишут в заголовок отчёта и в ответ GETID без кавычек.
    """
    fields: list[str] = []
    current: list[str] = []
    depth = 0
    quoted = False

    for char in line:
        if char == '"':
            quoted = not quoted
        elif not quoted and char == "[":
            depth += 1
        elif not quoted and char == "]":
            depth = max(0, depth - 1)
        elif not quoted and depth == 0 and char == ",":
            fields.append("".join(current))
            current = []
            continue
        current.append(char)

    fields.append("".join(current))
    return fields


def _rows(text: str) -> Iterator[list[str]]:
    for line in text.splitlines():
        if not line.strip():
            continue
        yield [field.strip() for field in split_fields(line)]


def parse_report_dat(text: str) -> tuple[list[str], list[dict[str, Value]]]:
    """Разобрать файл отчёта: строка заголовка с именами токенов + строки данных.

    Возвращает список имён параметров и список записей. Строки, длина которых не
    совпадает с заголовком, пропускаются — при обрыве записи файла машиной
    последняя строка может оказаться неполной.
    """
    rows = list(_rows(text))
    if not rows:
        return [], []

    header = [field.strip().strip('"') for field in rows[0]]
    records: list[dict[str, Value]] = []
    for row in rows[1:]:
        if len(row) != len(header):
            continue
        records.append({name: coerce(value) for name, value in zip(header, row)})
    return header, records


def parse_status_dat(text: str) -> dict[str, Value]:
    """Разобрать файл статусного отчёта вида `ActStsMach 0A001`.

    Такой отчёт машина перезаписывает целиком (режим REWRITE), а формат — пары
    «токен значение». Файл в формате CSV с заголовком тоже поддерживается.
    """
    stripped = text.strip()
    if not stripped:
        return {}

    if "," in stripped.splitlines()[0]:
        header, records = parse_report_dat(text)
        return records[-1] if records else dict.fromkeys(header)

    values: dict[str, Value] = {}
    for line in stripped.splitlines():
        parts = line.split(None, 1)
        if len(parts) == 2:
            values[parts[0].strip()] = coerce(parts[1])
    return values


def parse_event_dat(text: str) -> list[dict[str, Value]]:
    """Разобрать журнал аварий.

    Формат строки по стандарту:
    `номер, дата, время, счётчик цикла, состояние, код, "текст"`,
    где состояние 1 — авария возникла, 0 — снята.
    """
    events: list[dict[str, Value]] = []
    for row in _rows(text):
        if len(row) < 7:
            continue
        events.append(
            {
                "index": coerce(row[0]),
                "machine_time": parse_timestamp(row[1], row[2]),
                "cycle_count": coerce(row[3]),
                "active": row[4].strip().strip('"') == "1",
                "code": row[5].strip().strip('"'),
                "text": row[6].strip().strip('"'),
            }
        )
    return events


def parse_getid_dat(text: str) -> dict[str, ParameterInfo]:
    """Разобрать ответ на GETID — паспорт доступных параметров машины.

    Формат записи: `имя, тип, целых разрядов, дробных разрядов, запись, "ед.", "описание"`.
    По стандарту записи разделяются символом `;`, но многие реализации пишут по
    одной записи на строку — поддерживаются оба варианта.
    """
    body = text.replace(";", "\n") if ";" in text else text
    parameters: dict[str, ParameterInfo] = {}

    for row in _rows(body):
        if len(row) < 7:
            continue
        name = row[0].strip().strip('"')
        if not name:
            continue
        parameters[name] = ParameterInfo(
            name=name,
            data_type=row[1].strip().strip('"').upper() or "A",
            integer_digits=_as_int(row[2]),
            fractional_digits=_as_int(row[3]),
            writable=_as_int(row[4]) == 1,
            unit=row[5].strip().strip('"'),
            description=row[6].strip().strip('"'),
        )
    return parameters


def parse_machine_ini(text: str) -> dict[str, dict[str, str]]:
    """Разобрать MACHINE.INI: список машин, их каталоги сессий и MaxSessions."""
    parser = configparser.ConfigParser(interpolation=None)
    parser.optionxform = str
    parser.read_string(text)

    machines: dict[str, dict[str, str]] = {}
    if parser.has_section("MACHINES"):
        for _, identifier in parser.items("MACHINES"):
            machines[identifier] = {}

    for section in parser.sections():
        if section == "MACHINES":
            continue
        entry = machines.setdefault(section, {})
        for key, value in parser.items(section):
            entry[key.upper()] = value
    return machines


def parse_timestamp(date_field: str, time_field: str) -> datetime | None:
    """Разобрать пару полей «дата, время» из файлов EUROMAP 63.

    Штатный формат даты — YYYYMMDD. В реальных файлах встречаются варианты с
    разделителями и с лишней цифрой, поэтому разбор сделан устойчивым.
    """
    date_text = re.sub(r"\D", "", date_field.strip().strip('"'))
    time_text = time_field.strip().strip('"')

    if len(date_text) == 9 and date_text.startswith("19"):
        date_text = date_text[:4] + date_text[5:]
    if len(date_text) != 8:
        return None

    for time_format in ("%H:%M:%S", "%H:%M:%S.%f", "%H%M%S"):
        try:
            return datetime.strptime(f"{date_text} {time_text}", f"%Y%m%d {time_format}")
        except ValueError:
            continue
    return None


def _as_int(raw: str) -> int:
    try:
        return int(float(raw.strip().strip('"')))
    except ValueError:
        return 0
