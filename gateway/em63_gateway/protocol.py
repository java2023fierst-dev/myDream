"""Сессионный и представительский уровни EUROMAP 63.

Формирование и разбор файлов обмена: SESSnnnn.REQ / SESSnnnn.RSP (сессионный
уровень) и JOB / RSP (представительский уровень). Прикладной уровень — файлы
.DAT — разбирается в модуле :mod:`em63_gateway.parser`.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from datetime import datetime
from typing import Iterable, Sequence

from .models import JobCommandResult, SessionResponse

SESSION_FILENAME_RE = re.compile(r"^SESS(\d{4})\.(REQ|RSP)$", re.IGNORECASE)

_COMMENT_RE = re.compile(r"//[^\n]*")
_SESSION_PROCESSED_RE = re.compile(
    r"(?P<id>\S+)\s+PROCESSED\s*(?P<info>[^;]*);",
    re.IGNORECASE,
)
_SESSION_ERROR_RE = re.compile(
    r"(?P<id>\S+)\s+ERROR\s+(?P<cls>\d{2})\s+(?P<code>\d{8})\s+"
    r'"(?P<desc>[^"]*)"\s*;',
    re.IGNORECASE,
)
_JOB_RESULT_RE = re.compile(
    r"COMMAND\s+(?P<index>\d+)\s+"
    r"(?:PROCESSED\s+\"(?P<info>[^\"]*)\""
    r"|ERROR\s+(?P<cls>\d{2})\s+(?P<code>\d{8})\s+\"(?P<desc>[^\"]*)\")"
    r"(?:\s+(?P<date>\d{8})\s+(?P<time>\d{2}:\d{2}:\d{2}))?",
    re.IGNORECASE,
)


def strip_comments(text: str) -> str:
    """Удалить комментарии `//` — они допустимы в файлах обмена."""
    return _COMMENT_RE.sub("", text)


def session_filename(number: int, extension: str = "REQ") -> str:
    """Имя файла сессии: SESS0000.REQ … SESS(MaxSessions-1).RSP."""
    if not 0 <= number <= 9999:
        raise ValueError(f"номер сессии вне диапазона 0000..9999: {number}")
    return f"SESS{number:04d}.{extension.upper()}"


def format_machine_time(moment: datetime) -> str:
    """Значение для `SET SetTimMach` — формат HHMMSSYYYYMMDD."""
    return moment.strftime("%H%M%S%Y%m%d")


@dataclass(frozen=True, slots=True)
class SessionCommand:
    """Команда сессионного уровня."""

    identifier: str
    command: str
    argument: str | None = None

    def render(self) -> str:
        if self.argument is None:
            return f"{self.identifier} {self.command};"
        return f'{self.identifier} {self.command} "{self.argument}";'


def connect_command(index: int = 0) -> SessionCommand:
    return SessionCommand(f"{index:08d}", "CONNECT")


def execute_command(job_path: str, index: int = 1) -> SessionCommand:
    return SessionCommand(f"{index:08d}", "EXECUTE", job_path)


def build_session_request(commands: Sequence[SessionCommand]) -> str:
    """Собрать содержимое файла SESSnnnn.REQ."""
    if not commands:
        raise ValueError("файл-запрос сессии не может быть пустым")
    return "\n".join(command.render() for command in commands) + "\n"


def parse_session_request(text: str) -> list[SessionCommand]:
    """Разобрать файл-запрос сессии (используется симулятором машины)."""
    commands: list[SessionCommand] = []
    for statement in strip_comments(text).split(";"):
        statement = statement.strip()
        if not statement:
            continue
        parts = statement.split(None, 2)
        if len(parts) < 2:
            continue
        identifier, command = parts[0], parts[1].upper()
        argument = parts[2].strip().strip('"') if len(parts) > 2 else None
        commands.append(SessionCommand(identifier, command, argument or None))
    return commands


def build_session_response(entries: Iterable[SessionResponse]) -> str:
    lines = []
    for entry in entries:
        if entry.processed:
            info = f" {entry.info}" if entry.info else ""
            lines.append(f"{entry.identifier} PROCESSED{info} ;")
        else:
            lines.append(
                f"{entry.identifier} ERROR {entry.error_class} "
                f'{entry.error_code} "{entry.description}" ;'
            )
    return "\n".join(lines) + "\n"


def parse_session_response(text: str) -> list[SessionResponse]:
    """Разобрать файл-ответ сессии SESSnnnn.RSP."""
    cleaned = strip_comments(text)
    results: list[tuple[int, SessionResponse]] = []

    for match in _SESSION_ERROR_RE.finditer(cleaned):
        results.append(
            (
                match.start(),
                SessionResponse(
                    identifier=match.group("id"),
                    processed=False,
                    error_class=match.group("cls"),
                    error_code=match.group("code"),
                    description=match.group("desc"),
                ),
            )
        )

    error_spans = [match.span() for match in _SESSION_ERROR_RE.finditer(cleaned)]
    for match in _SESSION_PROCESSED_RE.finditer(cleaned):
        if any(start <= match.start() < end for start, end in error_spans):
            continue
        results.append(
            (
                match.start(),
                SessionResponse(
                    identifier=match.group("id"),
                    processed=True,
                    info=match.group("info").strip(),
                ),
            )
        )

    results.sort(key=lambda item: item[0])
    return [entry for _, entry in results]


@dataclass(slots=True)
class ReportSpec:
    """Команда REPORT: циклический отчёт технологических параметров."""

    name: str
    target: str
    parameters: Sequence[str]
    mode: str = "APPEND"
    start: str = "IMMEDIATE"
    stop: str = "NEVER"
    cyclic: str = "SHOT 1"
    session: int | None = None

    def render(self) -> str:
        lines = [f'REPORT {self.name} {self.mode} "{self.target}"']
        lines.append(f"  START {self.start}")
        lines.append(f"  STOP {self.stop}")
        lines.append(f"  CYCLIC {self.cyclic}")
        if self.session is not None:
            lines.append(f"  SESSION {self.session}")
        lines.append("  PARAMETERS")
        lines.append("    " + ",\n    ".join(self.parameters) + ";")
        return "\n".join(lines)


@dataclass(slots=True)
class EventSpec:
    """Команда EVENT: журнал аварий или список активных аварий."""

    name: str
    target: str
    event_type: str = "ALARMS"
    mode: str = "REWRITE"
    start: str = "IMMEDIATE"
    stop: str = "NEVER"

    def render(self) -> str:
        head = f'EVENT {self.name} {self.event_type} {self.mode} "{self.target}"'
        return f"{head}\n  START {self.start}\n  STOP {self.stop};"


@dataclass(slots=True)
class GetIdSpec:
    """Команда GETID: выгрузка списка поддерживаемых машиной параметров."""

    target: str

    def render(self) -> str:
        return f'GETID "{self.target}";'


@dataclass(slots=True)
class SetSpec:
    """Команда SET: запись значения в машину."""

    token: str
    value: str | int | float

    def render(self) -> str:
        value = f'"{self.value}"' if isinstance(self.value, str) else self.value
        return f"SET {self.token} {value};"


JobCommand = ReportSpec | EventSpec | GetIdSpec | SetSpec


@dataclass(slots=True)
class JobFile:
    """JOB-файл представительского уровня."""

    name: str
    response_path: str
    commands: list[JobCommand] = field(default_factory=list)

    def render(self) -> str:
        parts = [f'JOB {self.name} RESPONSE "{self.response_path}";', ""]
        parts.extend(command.render() for command in self.commands)
        return "\n\n".join(parts) + "\n"


def _split_statements(text: str) -> list[str]:
    return [part.strip() for part in strip_comments(text).split(";") if part.strip()]


def _unquote(value: str) -> str:
    return value.strip().strip('"')


def parse_job_file(text: str) -> JobFile:
    """Разобрать JOB-файл (используется симулятором машины).

    Поддерживается подмножество команд, необходимое для мониторинга:
    JOB, REPORT, EVENT, GETID, SET.
    """
    job = JobFile(name="", response_path="")

    for statement in _split_statements(text):
        keyword = statement.split(None, 1)[0].upper()

        if keyword == "JOB":
            match = re.match(
                r'JOB\s+(?P<name>\S+)\s+RESPONSE\s*=?\s*"(?P<path>[^"]*)"',
                statement,
                re.IGNORECASE,
            )
            if match:
                job.name = match.group("name")
                job.response_path = match.group("path")

        elif keyword == "REPORT":
            job.commands.append(_parse_report(statement))

        elif keyword == "EVENT":
            job.commands.append(_parse_event(statement))

        elif keyword == "GETID":
            job.commands.append(GetIdSpec(target=_unquote(statement[len("GETID"):])))

        elif keyword == "SET":
            parts = statement.split(None, 2)
            if len(parts) == 3:
                job.commands.append(SetSpec(token=parts[1], value=_unquote(parts[2])))

    return job


def _parse_report(statement: str) -> ReportSpec:
    match = re.match(
        r'REPORT\s+(?P<name>\S+)\s+(?P<mode>APPEND|REWRITE)\s+"(?P<target>[^"]*)"',
        statement,
        re.IGNORECASE,
    )
    if not match:
        raise ValueError(f"не разобрана команда REPORT: {statement!r}")

    tail = statement[match.end():]
    parameters: list[str] = []
    params_match = re.search(r"PARAMETERS\s+(?P<params>.+)$", tail, re.IGNORECASE | re.DOTALL)
    if params_match:
        parameters = [
            token.strip()
            for token in params_match.group("params").split(",")
            if token.strip()
        ]
        tail = tail[: params_match.start()]

    return ReportSpec(
        name=match.group("name"),
        target=match.group("target"),
        parameters=parameters,
        mode=match.group("mode").upper(),
        start=_clause(tail, "START") or "IMMEDIATE",
        stop=_clause(tail, "STOP") or "NEVER",
        cyclic=_clause(tail, "CYCLIC") or "SHOT 1",
        session=_int_clause(tail, "SESSION"),
    )


def _parse_event(statement: str) -> EventSpec:
    match = re.match(
        r"EVENT\s+(?P<name>\S+)\s+(?P<type>\S+)\s+(?P<mode>APPEND|REWRITE)\s+"
        r'"(?P<target>[^"]*)"',
        statement,
        re.IGNORECASE,
    )
    if not match:
        raise ValueError(f"не разобрана команда EVENT: {statement!r}")

    tail = statement[match.end():]
    return EventSpec(
        name=match.group("name"),
        target=match.group("target"),
        event_type=match.group("type").upper(),
        mode=match.group("mode").upper(),
        start=_clause(tail, "START") or "IMMEDIATE",
        stop=_clause(tail, "STOP") or "NEVER",
    )


_CLAUSE_KEYWORDS = ("START", "STOP", "CYCLIC", "SESSION", "PARAMETERS")


def _clause(text: str, keyword: str) -> str | None:
    others = "|".join(word for word in _CLAUSE_KEYWORDS if word != keyword)
    match = re.search(
        rf"\b{keyword}\b\s+(?P<value>.+?)(?=\s*\b(?:{others})\b|$)",
        text,
        re.IGNORECASE | re.DOTALL,
    )
    return match.group("value").strip() if match else None


def _int_clause(text: str, keyword: str) -> int | None:
    value = _clause(text, keyword)
    if value is None:
        return None
    try:
        return int(value.split()[0])
    except (ValueError, IndexError):
        return None


def build_job_response(results: Iterable[JobCommandResult]) -> str:
    lines = []
    for result in results:
        stamp = result.timestamp or datetime.now()
        suffix = stamp.strftime("%Y%m%d %H:%M:%S")
        if result.processed:
            lines.append(f'COMMAND {result.index} PROCESSED "{result.info}" {suffix}')
        else:
            lines.append(
                f"COMMAND {result.index} ERROR {result.error_class} "
                f'{result.error_code} "{result.info}" {suffix}'
            )
    return "\n".join(lines) + "\n"


def parse_job_response(text: str) -> list[JobCommandResult]:
    """Разобрать файл-ответ представительского уровня (.RSP / .LOG)."""
    results: list[JobCommandResult] = []
    for match in _JOB_RESULT_RE.finditer(text):
        timestamp = None
        if match.group("date") and match.group("time"):
            try:
                timestamp = datetime.strptime(
                    f"{match.group('date')} {match.group('time')}", "%Y%m%d %H:%M:%S"
                )
            except ValueError:
                timestamp = None

        processed = match.group("info") is not None
        results.append(
            JobCommandResult(
                index=int(match.group("index")),
                processed=processed,
                info=match.group("info") if processed else (match.group("desc") or ""),
                error_class=match.group("cls") or "",
                error_code=match.group("code") or "",
                timestamp=timestamp,
            )
        )
    return results
