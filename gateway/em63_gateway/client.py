"""Клиент EUROMAP 63: работа с каталогом сессий машины."""

from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Sequence

from .models import (
    Em63Error,
    JobCommandResult,
    NoFreeSession,
    ParameterInfo,
    SessionResponse,
    SessionTimeout,
)
from .parser import parse_getid_dat
from .protocol import (
    SESSION_FILENAME_RE,
    EventSpec,
    GetIdSpec,
    JobCommand,
    JobFile,
    ReportSpec,
    SessionCommand,
    SetSpec,
    build_session_request,
    connect_command,
    execute_command,
    format_machine_time,
    parse_job_response,
    parse_session_response,
    session_filename,
)

log = logging.getLogger(__name__)


@dataclass(slots=True)
class Em63Client:
    """Клиент файлового обмена с одной машиной.

    :param session_dir: каталог сессий машины (сетевая шара)
    :param work_dir: рабочий каталог шлюза для JOB-файлов и данных
    :param max_sessions: значение MaxSessions машины, задаёт пул номеров сессий
    :param allow_writes: разрешить команды SET (по умолчанию обмен только на чтение)
    """

    session_dir: Path
    work_dir: Path
    max_sessions: int = 4
    response_timeout: float = 30.0
    poll_interval: float = 0.2
    allow_writes: bool = False
    _job_counter: int = field(default=0, init=False)

    def __post_init__(self) -> None:
        self.session_dir = Path(self.session_dir)
        self.work_dir = Path(self.work_dir)
        self.work_dir.mkdir(parents=True, exist_ok=True)

    # --- сессионный уровень -------------------------------------------------

    def acquire_session_number(self) -> int:
        """Найти свободный номер сессии в пуле 0…MaxSessions-1."""
        for number in range(self.max_sessions):
            request = self.session_dir / session_filename(number, "REQ")
            response = self.session_dir / session_filename(number, "RSP")
            if not request.exists() and not response.exists():
                return number
        raise NoFreeSession(
            f"все {self.max_sessions} сессий заняты в каталоге {self.session_dir}"
        )

    def run_session(self, commands: Sequence[SessionCommand]) -> list[SessionResponse]:
        """Провести одну сессию: записать .REQ, дождаться .RSP, прибрать за собой.

        Машина, обработав запрос, удаляет файл .REQ и закрывает .RSP; после
        чтения ответа файл .RSP удаляет клиент — только тогда номер сессии
        снова свободен.
        """
        number = self.acquire_session_number()
        request_path = self.session_dir / session_filename(number, "REQ")
        response_path = self.session_dir / session_filename(number, "RSP")

        self._write_atomic(request_path, build_session_request(commands))

        try:
            self._wait_for_completion(request_path, response_path)
            responses = parse_session_response(
                response_path.read_text(encoding="latin-1", errors="replace")
            )
        finally:
            response_path.unlink(missing_ok=True)
            request_path.unlink(missing_ok=True)

        for response in responses:
            if response.failed:
                log.warning(
                    "сессия %s: ошибка %s/%s — %s",
                    response.identifier,
                    response.error_class,
                    response.error_code,
                    response.description,
                )
        return responses

    def connect(self) -> bool:
        """Проверить связь с машиной командой CONNECT."""
        responses = self.run_session([connect_command()])
        return bool(responses) and all(r.processed for r in responses)

    # --- представительский уровень -----------------------------------------

    def execute(self, commands: Sequence[JobCommand], job_name: str) -> list[JobCommandResult]:
        """Выполнить JOB с набором команд и вернуть результаты по каждой из них."""
        for command in commands:
            if isinstance(command, SetSpec) and not self.allow_writes:
                raise Em63Error(
                    "запись в машину запрещена конфигурацией (allow_writes=false): "
                    f"SET {command.token}"
                )

        self._job_counter += 1
        stem = f"{job_name}{self._job_counter:03d}"
        job_path = self.work_dir / f"{stem}.JOB"
        job_response_path = self.work_dir / f"{stem}.RSP"

        job = JobFile(
            name=job_name,
            response_path=str(job_response_path),
            commands=list(commands),
        )
        self._write_atomic(job_path, job.render())

        session = self.run_session(
            [connect_command(0), execute_command(str(job_path), 1)]
        )
        if any(response.failed for response in session):
            raise Em63Error(f"машина отклонила задание {job_name}")

        deadline = time.monotonic() + self.response_timeout
        while not job_response_path.exists():
            if time.monotonic() > deadline:
                raise SessionTimeout(f"нет ответа на задание {job_name}")
            time.sleep(self.poll_interval)

        results = parse_job_response(
            job_response_path.read_text(encoding="latin-1", errors="replace")
        )
        for result in results:
            if result.failed:
                log.warning(
                    "задание %s, команда %s: ошибка %s/%s — %s",
                    job_name,
                    result.index,
                    result.error_class,
                    result.error_code,
                    result.info,
                )
        return results

    # --- прикладной уровень -------------------------------------------------

    def getid(self) -> dict[str, ParameterInfo]:
        """Выгрузить паспорт машины: все поддерживаемые параметры с единицами."""
        target = self.work_dir / "getid.dat"
        target.unlink(missing_ok=True)
        self.execute([GetIdSpec(target=str(target))], "getid")

        if not target.exists():
            raise Em63Error("машина не создала файл ответа на GETID")
        return parse_getid_dat(target.read_text(encoding="latin-1", errors="replace"))

    def start_shot_report(
        self,
        parameters: Sequence[str],
        target: Path,
        name: str = "shots",
        session_limit: int | None = None,
    ) -> Path:
        """Запустить поцикловой отчёт: одна строка на каждую отливку."""
        spec = ReportSpec(
            name=name,
            target=str(target),
            parameters=["DATE", "TIME", "COUNT", *parameters],
            mode="APPEND",
            cyclic="SHOT 1",
            session=session_limit,
        )
        self.execute([spec], "shotrep")
        return target

    def start_status_report(
        self,
        parameters: Sequence[str],
        target: Path,
        interval_seconds: int = 10,
        name: str = "status",
    ) -> Path:
        """Запустить периодический статусный отчёт с перезаписью файла."""
        hours, remainder = divmod(max(interval_seconds, 1), 3600)
        minutes, seconds = divmod(remainder, 60)
        spec = ReportSpec(
            name=name,
            target=str(target),
            parameters=list(parameters),
            mode="REWRITE",
            cyclic=f"TIME {hours:02d}:{minutes:02d}:{seconds:02d}",
        )
        self.execute([spec], "statrep")
        return target

    def start_alarm_log(self, target: Path, name: str = "alarms") -> Path:
        """Запустить журнал аварий с дописыванием событий."""
        spec = EventSpec(
            name=name,
            target=str(target),
            event_type="ALARMS",
            mode="APPEND",
        )
        self.execute([spec], "alarmlog")
        return target

    def sync_clock(self, moment: datetime | None = None) -> None:
        """Синхронизировать часы машины (единственная разрешённая запись)."""
        if not self.allow_writes:
            raise Em63Error("синхронизация часов требует allow_writes=true")
        stamp = format_machine_time(moment or datetime.now())
        self.execute([SetSpec(token="SetTimMach", value=stamp)], "clocksync")

    # --- обслуживание -------------------------------------------------------

    def cleanup_stale_sessions(self, max_age_seconds: float = 300.0) -> int:
        """Удалить «осиротевшие» файлы сессий.

        Без этой уборки пул MaxSessions постепенно исчерпывается — например,
        после перезагрузки машины посреди обмена, и сбор данных встаёт.
        """
        removed = 0
        now = time.time()
        for path in self.session_dir.glob("SESS*"):
            if not SESSION_FILENAME_RE.match(path.name):
                continue
            try:
                if now - path.stat().st_mtime > max_age_seconds:
                    path.unlink(missing_ok=True)
                    removed += 1
                    log.warning("удалён устаревший файл сессии %s", path.name)
            except OSError:
                continue
        return removed

    # --- вспомогательное ----------------------------------------------------

    def _wait_for_completion(self, request_path: Path, response_path: Path) -> None:
        deadline = time.monotonic() + self.response_timeout
        while True:
            if not request_path.exists() and response_path.exists():
                return
            if time.monotonic() > deadline:
                raise SessionTimeout(
                    f"машина не обработала {request_path.name} за "
                    f"{self.response_timeout} с"
                )
            time.sleep(self.poll_interval)

    @staticmethod
    def _write_atomic(path: Path, content: str) -> None:
        """Записать файл через временное имя.

        Машина следит за появлением файла в каталоге и может прочитать его
        раньше, чем запись завершится, — поэтому имя присваивается только
        готовому файлу.
        """
        temporary = path.with_suffix(path.suffix + ".tmp")
        temporary.write_text(content, encoding="latin-1", errors="replace")
        temporary.replace(path)


@dataclass(slots=True)
class DatTailer:
    """Чтение файла данных .DAT.

    Режим задаётся явно, потому что по содержимому файла его не определить:
    отчёт REWRITE машина перезаписывает целиком и он может остаться той же
    длины (например, статус `ActStsMach 0A000` → `ActStsMach 0S001`), а
    гранулярность времени модификации на сетевых файловых системах слишком
    груба, чтобы на неё опираться.

    * APPEND — инкрементальное чтение, возвращаются только полные строки;
    * REWRITE — чтение снимка целиком, повторно тот же снимок не отдаётся.
    """

    path: Path
    mode: str = "APPEND"
    offset: int = 0
    header: str = ""
    _last_snapshot: str = ""

    @property
    def rewrite(self) -> bool:
        return self.mode.upper() == "REWRITE"

    def read_new(self) -> str:
        """Вернуть данные, появившиеся с прошлого чтения (вместе с заголовком)."""
        if not self.path.exists():
            return ""
        return self._read_snapshot() if self.rewrite else self._read_appended()

    def _read_snapshot(self) -> str:
        content = self.path.read_bytes().decode("latin-1", errors="replace")
        if content == self._last_snapshot:
            return ""
        self._last_snapshot = content
        return content

    def _read_appended(self) -> str:
        if self.path.stat().st_size < self.offset:
            self.offset = 0

        with self.path.open("rb") as handle:
            handle.seek(self.offset)
            raw = handle.read()

        complete, separator, _ = raw.rpartition(b"\n")
        if not separator:
            return ""

        chunk = (complete + separator).decode("latin-1", errors="replace")
        first_read = self.offset == 0
        self.offset += len(complete) + len(separator)

        if first_read:
            self.header = chunk.partition("\n")[0]
            return chunk
        return f"{self.header}\n{chunk}" if self.header else chunk

    def truncate_source(self) -> None:
        """Обнулить файл данных, чтобы он не рос бесконечно в режиме APPEND.

        Без ротации файл отчёта растёт непрерывно, и рано или поздно
        заканчивается место на носителе машины или шлюза.
        """
        if self.rewrite or not self.path.exists():
            return
        self.path.write_text(f"{self.header}\n" if self.header else "", encoding="latin-1")
        self.offset = self.path.stat().st_size


def utcnow() -> datetime:
    return datetime.now(timezone.utc)
