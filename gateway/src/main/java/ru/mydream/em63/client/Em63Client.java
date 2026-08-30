package ru.mydream.em63.client;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import ru.mydream.em63.model.Em63Exception;
import ru.mydream.em63.model.JobCommandResult;
import ru.mydream.em63.model.NoFreeSessionException;
import ru.mydream.em63.model.ParameterInfo;
import ru.mydream.em63.model.SessionResponse;
import ru.mydream.em63.model.SessionTimeoutException;
import ru.mydream.em63.parser.DatParser;
import ru.mydream.em63.protocol.EventSpec;
import ru.mydream.em63.protocol.GetIdSpec;
import ru.mydream.em63.protocol.JobCommand;
import ru.mydream.em63.protocol.JobFile;
import ru.mydream.em63.protocol.JobProtocol;
import ru.mydream.em63.protocol.ReportSpec;
import ru.mydream.em63.protocol.SessionCommand;
import ru.mydream.em63.protocol.SessionProtocol;
import ru.mydream.em63.protocol.SetSpec;

/** Клиент файлового обмена EUROMAP 63 с одной машиной. */
public final class Em63Client {

    private static final Logger LOG = Logger.getLogger(Em63Client.class.getName());

    private final Path sessionDir;
    private final Path workDir;
    private final int maxSessions;
    private final long responseTimeoutMillis;
    private final long pollIntervalMillis;
    private final boolean allowWrites;
    private int jobCounter;

    private Em63Client(Builder builder) {
        this.sessionDir = builder.sessionDir;
        this.workDir = builder.workDir;
        this.maxSessions = builder.maxSessions;
        this.responseTimeoutMillis = builder.responseTimeoutMillis;
        this.pollIntervalMillis = builder.pollIntervalMillis;
        this.allowWrites = builder.allowWrites;
        try {
            Files.createDirectories(workDir);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось создать рабочий каталог " + workDir, error);
        }
    }

    public static Builder builder(Path sessionDir, Path workDir) {
        return new Builder(sessionDir, workDir);
    }

    public Path getSessionDir() {
        return sessionDir;
    }

    public Path getWorkDir() {
        return workDir;
    }

    public int getMaxSessions() {
        return maxSessions;
    }

    public boolean isAllowWrites() {
        return allowWrites;
    }

    // --- сессионный уровень -------------------------------------------------

    /** Найти свободный номер сессии в пуле 0…MaxSessions-1. */
    public int acquireSessionNumber() {
        for (int number = 0; number < maxSessions; number++) {
            Path request = sessionDir.resolve(SessionProtocol.sessionFilename(number, "REQ"));
            Path response = sessionDir.resolve(SessionProtocol.sessionFilename(number, "RSP"));
            if (!Files.exists(request) && !Files.exists(response)) {
                return number;
            }
        }
        throw new NoFreeSessionException(
                "все " + maxSessions + " сессий заняты в каталоге " + sessionDir);
    }

    /**
     * Провести одну сессию: записать .REQ, дождаться .RSP, прибрать за собой.
     *
     * <p>Машина, обработав запрос, удаляет файл .REQ и закрывает .RSP; после чтения
     * ответа файл .RSP удаляет клиент — только тогда номер сессии снова свободен.
     */
    public List<SessionResponse> runSession(List<SessionCommand> commands) {
        int number = acquireSessionNumber();
        Path requestPath = sessionDir.resolve(SessionProtocol.sessionFilename(number, "REQ"));
        Path responsePath = sessionDir.resolve(SessionProtocol.sessionFilename(number, "RSP"));

        writeAtomic(requestPath, SessionProtocol.buildRequest(commands));

        List<SessionResponse> responses;
        try {
            awaitCompletion(requestPath, responsePath);
            responses = SessionProtocol.parseResponse(readText(responsePath));
        } finally {
            deleteQuietly(responsePath);
            deleteQuietly(requestPath);
        }

        for (SessionResponse response : responses) {
            if (response.isFailed()) {
                LOG.warning("сессия " + response.getIdentifier() + ": ошибка "
                        + response.getErrorClass() + "/" + response.getErrorCode()
                        + " — " + response.getDescription());
            }
        }
        return responses;
    }

    /** Проверить связь с машиной командой CONNECT. */
    public boolean connect() {
        List<SessionResponse> responses =
                runSession(Collections.singletonList(SessionCommand.connect(0)));
        if (responses.isEmpty()) {
            return false;
        }
        for (SessionResponse response : responses) {
            if (response.isFailed()) {
                return false;
            }
        }
        return true;
    }

    // --- представительский уровень -----------------------------------------

    /** Выполнить JOB с набором команд и вернуть результаты по каждой из них. */
    public List<JobCommandResult> execute(List<JobCommand> commands, String jobName) {
        for (JobCommand command : commands) {
            if (command instanceof SetSpec && !allowWrites) {
                throw new Em63Exception("запись в машину запрещена конфигурацией "
                        + "(allowWrites=false): SET " + ((SetSpec) command).getToken());
            }
        }

        jobCounter++;
        String stem = jobName + String.format("%03d", Integer.valueOf(jobCounter));
        Path jobPath = workDir.resolve(stem + ".JOB");
        Path jobResponsePath = workDir.resolve(stem + ".RSP");

        JobFile job = new JobFile(jobName, jobResponsePath.toString());
        for (JobCommand command : commands) {
            job.add(command);
        }
        writeAtomic(jobPath, job.render());

        List<SessionResponse> session = runSession(Arrays.asList(
                SessionCommand.connect(0),
                SessionCommand.execute(jobPath.toString(), 1)));

        for (SessionResponse response : session) {
            if (response.isFailed()) {
                throw new Em63Exception("машина отклонила задание " + jobName
                        + ": " + response.getDescription());
            }
        }

        long deadline = System.nanoTime() + responseTimeoutMillis * 1_000_000L;
        while (!Files.exists(jobResponsePath)) {
            if (System.nanoTime() > deadline) {
                throw new SessionTimeoutException("нет ответа на задание " + jobName);
            }
            sleep(pollIntervalMillis);
        }

        List<JobCommandResult> results = JobProtocol.parseJobResponse(readText(jobResponsePath));
        for (JobCommandResult result : results) {
            if (result.isFailed()) {
                LOG.warning("задание " + jobName + ", команда " + result.getIndex()
                        + ": ошибка " + result.getErrorClass() + "/" + result.getErrorCode()
                        + " — " + result.getInfo());
            }
        }
        return results;
    }

    // --- прикладной уровень -------------------------------------------------

    /** Выгрузить паспорт машины: все поддерживаемые параметры с единицами. */
    public Map<String, ParameterInfo> getId() {
        Path target = workDir.resolve("getid.dat");
        deleteQuietly(target);
        execute(Collections.<JobCommand>singletonList(new GetIdSpec(target.toString())), "getid");

        if (!Files.exists(target)) {
            throw new Em63Exception("машина не создала файл ответа на GETID");
        }
        return DatParser.parseGetId(readText(target));
    }

    /** Запустить поцикловой отчёт: одна строка на каждую отливку. */
    public Path startShotReport(List<String> parameters, Path target, Integer sessionLimit) {
        List<String> withService = new ArrayList<String>();
        withService.add("DATE");
        withService.add("TIME");
        withService.add("COUNT");
        withService.addAll(parameters);

        ReportSpec spec = ReportSpec.builder("shots", target.toString())
                .parameters(withService)
                .mode("APPEND")
                .cyclic("SHOT 1")
                .session(sessionLimit)
                .build();
        execute(Collections.<JobCommand>singletonList(spec), "shotrep");
        return target;
    }

    /** Запустить периодический статусный отчёт с перезаписью файла. */
    public Path startStatusReport(List<String> parameters, Path target, int intervalSeconds) {
        int seconds = Math.max(intervalSeconds, 1);
        String interval = String.format("%02d:%02d:%02d",
                Integer.valueOf(seconds / 3600),
                Integer.valueOf((seconds % 3600) / 60),
                Integer.valueOf(seconds % 60));

        ReportSpec spec = ReportSpec.builder("status", target.toString())
                .parameters(parameters)
                .mode("REWRITE")
                .cyclic("TIME " + interval)
                .build();
        execute(Collections.<JobCommand>singletonList(spec), "statrep");
        return target;
    }

    /** Запустить журнал аварий с дописыванием событий. */
    public Path startAlarmLog(Path target) {
        EventSpec spec = EventSpec.alarms("alarms", target.toString(), "APPEND");
        execute(Collections.<JobCommand>singletonList(spec), "alarmlog");
        return target;
    }

    /** Синхронизировать часы машины (единственная разрешённая запись). */
    public void syncClock(LocalDateTime moment) {
        if (!allowWrites) {
            throw new Em63Exception("синхронизация часов требует allowWrites=true");
        }
        String stamp = SessionProtocol.formatMachineTime(
                moment == null ? LocalDateTime.now() : moment);
        execute(Collections.<JobCommand>singletonList(new SetSpec("SetTimMach", stamp)), "clocksync");
    }

    // --- обслуживание -------------------------------------------------------

    /**
     * Удалить «осиротевшие» файлы сессий.
     *
     * <p>Без этой уборки пул MaxSessions постепенно исчерпывается — например,
     * после перезагрузки машины посреди обмена, и сбор данных встаёт.
     */
    public int cleanupStaleSessions(long maxAgeSeconds) {
        if (!Files.isDirectory(sessionDir)) {
            return 0;
        }
        int removed = 0;
        long now = System.currentTimeMillis();

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(sessionDir, "SESS*")) {
            for (Path path : stream) {
                if (!SessionProtocol.SESSION_FILENAME.matcher(path.getFileName().toString()).matches()) {
                    continue;
                }
                try {
                    FileTime modified = Files.getLastModifiedTime(path);
                    if (now - modified.toMillis() > maxAgeSeconds * 1000L) {
                        Files.deleteIfExists(path);
                        removed++;
                        LOG.warning("удалён устаревший файл сессии " + path.getFileName());
                    }
                } catch (IOException ignored) {
                    // файл мог исчезнуть между обходом и проверкой — это нормально
                }
            }
        } catch (IOException error) {
            LOG.log(Level.WARNING, "не удалось прочитать каталог сессий " + sessionDir, error);
        }
        return removed;
    }

    // --- вспомогательное ----------------------------------------------------

    private void awaitCompletion(Path requestPath, Path responsePath) {
        long deadline = System.nanoTime() + responseTimeoutMillis * 1_000_000L;
        while (true) {
            if (!Files.exists(requestPath) && Files.exists(responsePath)) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new SessionTimeoutException("машина не обработала "
                        + requestPath.getFileName() + " за " + responseTimeoutMillis + " мс");
            }
            sleep(pollIntervalMillis);
        }
    }

    /**
     * Записать файл через временное имя.
     *
     * <p>Машина следит за появлением файла в каталоге и может прочитать его раньше,
     * чем запись завершится, — поэтому имя присваивается только готовому файлу.
     */
    private static void writeAtomic(Path path, String content) {
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            Files.write(temporary, content.getBytes(StandardCharsets.ISO_8859_1));
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось записать " + path, error);
        }
    }

    private static String readText(Path path) {
        try {
            return new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось прочитать " + path, error);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // удаление лучших усилий: файл мог быть уже убран машиной
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Em63Exception("ожидание прервано", interrupted);
        }
    }

    /** Сборщик клиента со значениями по умолчанию. */
    public static final class Builder {
        private final Path sessionDir;
        private final Path workDir;
        private int maxSessions = 4;
        private long responseTimeoutMillis = 30_000L;
        private long pollIntervalMillis = 200L;
        private boolean allowWrites;

        private Builder(Path sessionDir, Path workDir) {
            this.sessionDir = sessionDir;
            this.workDir = workDir;
        }

        public Builder maxSessions(int value) {
            this.maxSessions = value;
            return this;
        }

        public Builder responseTimeoutMillis(long value) {
            this.responseTimeoutMillis = value;
            return this;
        }

        public Builder pollIntervalMillis(long value) {
            this.pollIntervalMillis = value;
            return this;
        }

        public Builder allowWrites(boolean value) {
            this.allowWrites = value;
            return this;
        }

        public Em63Client build() {
            return new Em63Client(this);
        }
    }
}
