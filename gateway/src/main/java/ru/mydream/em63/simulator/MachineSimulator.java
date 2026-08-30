package ru.mydream.em63.simulator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;

import ru.mydream.em63.model.JobCommandResult;
import ru.mydream.em63.model.SessionResponse;
import ru.mydream.em63.protocol.EventSpec;
import ru.mydream.em63.protocol.GetIdSpec;
import ru.mydream.em63.protocol.JobCommand;
import ru.mydream.em63.protocol.JobFile;
import ru.mydream.em63.protocol.JobProtocol;
import ru.mydream.em63.protocol.ReportSpec;
import ru.mydream.em63.protocol.SessionCommand;
import ru.mydream.em63.protocol.SessionProtocol;
import ru.mydream.em63.protocol.SetSpec;

/**
 * Симулятор ТПА с интерфейсом EUROMAP 63.
 *
 * <p>Отвечает на файлы-запросы сессий, выполняет JOB-задания и генерирует данные
 * литьевого цикла. Нужен, чтобы проверять шлюз, дашборды и правила оповещений
 * без доступа к реальной машине.
 */
public final class MachineSimulator {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** Паспорт параметров, которые «поддерживает» смоделированная машина. */
    public static final Map<String, String[]> PARAMETER_CATALOG;

    static {
        Map<String, String[]> catalog = new LinkedHashMap<String, String[]>();
        catalog.put("ActStsMach", entry("A", 5, 0, 0, "", "Actual Machine Status"));
        catalog.put("ActStsCyc", entry("A", 64, 0, 0, "", "Actual Cycle Status"));
        catalog.put("ActCntCyc", entry("N", 8, 0, 0, "Cycles", "Actual Cycle Count"));
        catalog.put("ActCntPrt", entry("N", 8, 0, 0, "Count", "Piece Counter"));
        catalog.put("ActCntCycRej", entry("N", 8, 0, 0, "Cycles", "Production Rejects - Process Control"));
        catalog.put("ActCntPrtRej", entry("N", 8, 0, 0, "Parts", "Production Rejects Parts"));
        catalog.put("ActTimCyc", entry("N", 3, 1, 0, "Seconds", "Actual Cycle Time"));
        catalog.put("SetTimCyc", entry("N", 3, 1, 1, "Seconds", "Overall Cycle Time Setpoint"));
        catalog.put("ActTimFill[1]", entry("N", 3, 2, 0, "Seconds", "Actual Fill Time for injection unit 1"));
        catalog.put("ActTimPlst[1]", entry("N", 3, 2, 0, "Seconds", "Actual Plasticization Time"));
        catalog.put("ActStrCsh[1]", entry("N", 3, 2, 0, "mm", "Actual Stroke Position at Cushion"));
        catalog.put("ActPrsXfrHyd[1]", entry("N", 4, 1, 0, "bar", "Hydraulic Pressure at Transfer"));
        catalog.put("ActPrsHldHydMax", entry("N", 4, 1, 0, "bar", "Hold Hydraulic Pressure Actual Maximum"));
        catalog.put("ActPrsMachHydMax", entry("N", 4, 1, 0, "bar", "Machine Hydraulic Pressure Maximum"));
        catalog.put("ActSpdPlstAve[1]", entry("N", 4, 1, 0, "RPM", "Plasticization Speed Actual Average"));
        catalog.put("ActFrcClp", entry("N", 5, 1, 0, "KN", "Clamp Force Actual"));
        catalog.put("ActTmpMlt", entry("N", 3, 1, 0, "Celsius", "Melt Actual Temperature"));
        catalog.put("ActTmpOil", entry("N", 3, 1, 0, "Celsius", "Oil Actual Temperature"));
        catalog.put("ActTmpCab", entry("N", 3, 1, 0, "Celsius", "Cabinet Actual Temperature"));
        catalog.put("ActTmpBrlZn[1,1]", entry("N", 3, 1, 0, "Celsius", "Barrel Zone 1 Actual Temperature"));
        catalog.put("ActTmpBrlZn[1,2]", entry("N", 3, 1, 0, "Celsius", "Barrel Zone 2 Actual Temperature"));
        catalog.put("ActTmpBrlZn[1,3]", entry("N", 3, 1, 0, "Celsius", "Barrel Zone 3 Actual Temperature"));
        catalog.put("SetTmpBrlZn[1,1]", entry("N", 3, 1, 1, "Celsius", "Barrel Zone 1 Set Temperature"));
        catalog.put("SetDescJob", entry("A", 256, 0, 1, "", "Job Name / Description"));
        catalog.put("SetDescPrt", entry("A", 256, 0, 1, "", "Part Name / Description"));
        catalog.put("SetDescMld", entry("A", 256, 0, 1, "", "Mold Name / Description"));
        catalog.put("SetRecMld", entry("A", 256, 0, 1, "", "Mold Setup (Recipe) File Name"));
        catalog.put("SetDescOp", entry("A", 256, 0, 1, "", "Operator ID"));
        catalog.put("SetTimMach", entry("A", 14, 0, 1, "", "Clock Synchronization"));
        PARAMETER_CATALOG = Collections.unmodifiableMap(catalog);
    }

    private static String[] entry(String type, int integerDigits, int fractionalDigits,
                                  int writable, String unit, String description) {
        return new String[]{
                type,
                Integer.toString(integerDigits),
                Integer.toString(fractionalDigits),
                Integer.toString(writable),
                unit,
                description
        };
    }

    private final Path sessionDir;
    private final String machineId;
    private final int maxSessions;
    private final double cycleTime;
    private final double rejectRate;
    private final Random random;
    private final Map<String, String> settings = new LinkedHashMap<String, String>();
    private final List<ActiveReport> reports = new ArrayList<ActiveReport>();
    private final List<EventSpec> events = new ArrayList<EventSpec>();

    private int cycleCount;
    private int partCount;
    private int rejectCount;
    private int eventIndex;
    private char mode = 'A';
    private boolean alarmActive;

    public MachineSimulator(Path sessionDir, String machineId) {
        this(sessionDir, machineId, 4, 12.0d, 0.02d, 1L);
    }

    public MachineSimulator(Path sessionDir, String machineId, int maxSessions,
                            double cycleTime, double rejectRate, long seed) {
        this.sessionDir = sessionDir;
        this.machineId = machineId;
        this.maxSessions = maxSessions;
        this.cycleTime = cycleTime;
        this.rejectRate = rejectRate;
        this.random = new Random(seed);

        settings.put("SetDescJob", "ORDER-4711");
        settings.put("SetDescPrt", "Cap 28mm");
        settings.put("SetDescMld", "MOLD-1314");
        settings.put("SetRecMld", "cap28_v3");
        settings.put("SetDescOp", "op-17");
        settings.put("SetTimCyc", String.format(java.util.Locale.ROOT, "%.1f", Double.valueOf(cycleTime)));

        try {
            Files.createDirectories(sessionDir);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось создать каталог сессий " + sessionDir, error);
        }
        writeMachineIni();
    }

    public Path getSessionDir() {
        return sessionDir;
    }

    public String getMachineId() {
        return machineId;
    }

    public int getCycleCount() {
        return cycleCount;
    }

    public void setCycleCount(int value) {
        this.cycleCount = value;
    }

    public void setMode(char value) {
        this.mode = value;
    }

    // --- обработка запросов -------------------------------------------------

    /** Обработать все файлы-запросы, лежащие в каталоге сессий. */
    public int processPendingSessions() {
        List<Path> requests = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(sessionDir, "SESS*.REQ")) {
            for (Path path : stream) {
                requests.add(path);
            }
        } catch (IOException error) {
            return 0;
        }
        Collections.sort(requests);

        int handled = 0;
        for (Path path : requests) {
            Matcher matcher = SessionProtocol.SESSION_FILENAME.matcher(path.getFileName().toString());
            if (!matcher.matches()) {
                continue;
            }
            try {
                handleSession(path, Integer.parseInt(matcher.group(1)));
                handled++;
            } catch (IOException | UncheckedIOException ignored) {
                // файл мог быть удалён клиентом по таймауту — это нормально
            }
        }
        return handled;
    }

    private void handleSession(Path requestPath, int number) throws IOException {
        String text = new String(Files.readAllBytes(requestPath), StandardCharsets.ISO_8859_1);
        List<SessionResponse> responses = new ArrayList<SessionResponse>();

        for (SessionCommand command : SessionProtocol.parseRequest(text)) {
            if ("CONNECT".equals(command.getCommand())) {
                responses.add(SessionResponse.processed(command.getIdentifier(), machineId));
            } else if ("EXECUTE".equals(command.getCommand()) && command.getArgument() != null) {
                responses.add(executeJob(command.getIdentifier(), command.getArgument()));
            } else {
                responses.add(SessionResponse.error(command.getIdentifier(),
                        "05", "00000011", "Invalid session command."));
            }
        }

        Path responsePath = sessionDir.resolve(SessionProtocol.sessionFilename(number, "RSP"));
        Files.write(responsePath,
                SessionProtocol.buildResponse(responses).getBytes(StandardCharsets.ISO_8859_1));
        Files.deleteIfExists(requestPath);
    }

    private SessionResponse executeJob(String identifier, String jobPathText) throws IOException {
        Path jobPath = Paths.get(jobPathText);
        if (!Files.exists(jobPath)) {
            return SessionResponse.error(identifier, "05", "00000014", "Job file not found.");
        }

        JobFile job = JobProtocol.parseJobFile(
                new String(Files.readAllBytes(jobPath), StandardCharsets.ISO_8859_1));

        List<JobCommandResult> results = new ArrayList<JobCommandResult>();
        results.add(JobCommandResult.processed(1, "JOB command"));

        int index = 2;
        for (JobCommand command : job.getCommands()) {
            results.add(applyJobCommand(index++, command));
        }

        if (!job.getResponsePath().isEmpty()) {
            Files.write(Paths.get(job.getResponsePath()),
                    JobProtocol.buildJobResponse(results).getBytes(StandardCharsets.ISO_8859_1));
        }
        return SessionResponse.processed(identifier, "");
    }

    private JobCommandResult applyJobCommand(int index, JobCommand command) throws IOException {
        if (command instanceof ReportSpec) {
            ReportSpec spec = (ReportSpec) command;
            removeReport(spec.getName());
            if (spec.isRewrite()) {
                Files.deleteIfExists(Paths.get(spec.getTarget()));
            }
            reports.add(new ActiveReport(spec));
            return JobCommandResult.processed(index, "REPORT command");
        }

        if (command instanceof EventSpec) {
            EventSpec spec = (EventSpec) command;
            removeEvent(spec.getName());
            if (spec.isRewrite()) {
                Files.deleteIfExists(Paths.get(spec.getTarget()));
            }
            events.add(spec);
            return JobCommandResult.processed(index, "EVENT command");
        }

        if (command instanceof GetIdSpec) {
            writeGetId(Paths.get(((GetIdSpec) command).getTarget()));
            return JobCommandResult.processed(index, "GETID command");
        }

        if (command instanceof SetSpec) {
            SetSpec spec = (SetSpec) command;
            String[] catalog = PARAMETER_CATALOG.get(spec.getToken());
            if (catalog == null || !"1".equals(catalog[3])) {
                return JobCommandResult.error(index, "SET value out of range", "06", "00000021");
            }
            settings.put(spec.getToken(), String.valueOf(spec.getValue()));
            return JobCommandResult.processed(index, "SET command");
        }

        return JobCommandResult.error(index, "Unsupported command", "06", "00000015");
    }

    private void removeReport(String name) {
        for (Iterator<ActiveReport> iterator = reports.iterator(); iterator.hasNext(); ) {
            if (iterator.next().spec.getName().equals(name)) {
                iterator.remove();
            }
        }
    }

    private void removeEvent(String name) {
        for (Iterator<EventSpec> iterator = events.iterator(); iterator.hasNext(); ) {
            if (iterator.next().getName().equals(name)) {
                iterator.remove();
            }
        }
    }

    // --- генерация данных ---------------------------------------------------

    /** Отработать один литьевой цикл и записать данные в активные отчёты. */
    public Map<String, String> runCycle() {
        return runCycle(LocalDateTime.now());
    }

    public Map<String, String> runCycle(LocalDateTime moment) {
        cycleCount++;
        partCount += 4;

        boolean rejected = random.nextDouble() < rejectRate;
        if (rejected) {
            rejectCount++;
        }

        Map<String, String> values = sample(moment, rejected);
        for (ActiveReport report : reports) {
            if (report.spec.getCyclic().toUpperCase().startsWith("SHOT")) {
                appendReport(report, values);
            }
        }
        return values;
    }

    /** Обновить отчёты с периодом по времени (CYCLIC TIME hh:mm:ss). */
    public void tickTimeReports() {
        tickTimeReports(LocalDateTime.now());
    }

    public void tickTimeReports(LocalDateTime moment) {
        long now = System.nanoTime();
        for (ActiveReport report : reports) {
            String cyclic = report.spec.getCyclic().toUpperCase();
            if (!cyclic.startsWith("TIME")) {
                continue;
            }
            long intervalNanos = parseInterval(cyclic) * 1_000_000_000L;
            if (report.lastEmitNanos != 0L && now - report.lastEmitNanos < intervalNanos) {
                continue;
            }
            report.lastEmitNanos = now;

            Map<String, String> values = sample(moment, false);
            if (report.spec.isRewrite()) {
                try {
                    Files.deleteIfExists(Paths.get(report.spec.getTarget()));
                } catch (IOException ignored) {
                    // файл мог быть уже удалён — перезапись всё равно создаст новый
                }
            }
            appendReport(report, values);
        }
    }

    /** Записать событие в активные журналы аварий. */
    public void raiseAlarm(String code, String text, boolean active) {
        alarmActive = active;
        eventIndex++;
        LocalDateTime now = LocalDateTime.now();
        String line = eventIndex + "," + now.format(DATE) + "," + now.format(TIME) + ","
                + cycleCount + "," + (active ? 1 : 0) + "," + code + ",\"" + text + "\"\n";

        for (EventSpec event : events) {
            append(Paths.get(event.getTarget()), line);
        }
    }

    private Map<String, String> sample(LocalDateTime now, boolean rejected) {
        double drift = Math.sin(cycleCount / 40.0d);

        Map<String, String> pool = new LinkedHashMap<String, String>();
        pool.put("DATE", now.format(DATE));
        pool.put("TIME", now.format(TIME));
        pool.put("COUNT", Integer.toString(cycleCount));
        pool.put("ActStsMach", statusField());
        pool.put("ActStsCyc", mode == 'A' ? "" : "Machine not in automatic mode");
        pool.put("ActCntCyc", Integer.toString(cycleCount));
        pool.put("ActCntPrt", Integer.toString(partCount));
        pool.put("ActCntCycRej", Integer.toString(rejectCount));
        pool.put("ActCntPrtRej", Integer.toString(rejectCount * 4));
        pool.put("ActTimCyc", number(cycleTime + gauss(0.15d), 2));
        pool.put("SetTimCyc", settings.get("SetTimCyc"));
        pool.put("ActTimFill[1]", number(0.62d + gauss(0.02d), 3));
        pool.put("ActTimPlst[1]", number(4.10d + gauss(0.08d), 3));
        pool.put("ActStrCsh[1]", number(5.4d + drift * 0.2d + gauss(0.06d), 3));
        pool.put("ActPrsXfrHyd[1]", number(132.0d + gauss(1.5d), 1));
        pool.put("ActPrsHldHydMax", number(96.0d + gauss(1.0d), 1));
        pool.put("ActPrsMachHydMax", number(148.0d + gauss(2.0d), 1));
        pool.put("ActSpdPlstAve[1]", number(118.0d + gauss(3.0d), 1));
        pool.put("ActFrcClp", number(1600.0d + gauss(6.0d), 1));
        pool.put("ActTmpMlt", number(238.0d + gauss(0.8d), 1));
        pool.put("ActTmpOil", number(44.0d + drift + gauss(0.3d), 1));
        pool.put("ActTmpCab", number(38.0d + drift * 2 + gauss(0.4d), 1));
        pool.put("ActTmpBrlZn[1,1]", number(215.0d + gauss(0.5d), 1));
        pool.put("ActTmpBrlZn[1,2]", number(228.0d + gauss(0.5d), 1));
        pool.put("ActTmpBrlZn[1,3]", number(240.0d + gauss(0.5d), 1));
        pool.put("SetTmpBrlZn[1,1]", "215.0");

        for (Map.Entry<String, String> setting : settings.entrySet()) {
            if (PARAMETER_CATALOG.containsKey(setting.getKey())) {
                pool.put(setting.getKey(), setting.getValue());
            }
        }

        if (rejected) {
            pool.put("ActStrCsh[1]", number(2.1d + gauss(0.1d), 3));
        }
        return pool;
    }

    private String statusField() {
        return "0" + mode + "00" + (alarmActive ? "1" : "0");
    }

    private double gauss(double deviation) {
        return random.nextGaussian() * deviation;
    }

    private static String number(double value, int decimals) {
        return String.format(java.util.Locale.ROOT, "%." + decimals + "f", Double.valueOf(value));
    }

    private void appendReport(ActiveReport report, Map<String, String> values) {
        Path target = Paths.get(report.spec.getTarget());
        List<String> parameters = report.spec.getParameters();

        StringBuilder builder = new StringBuilder();
        boolean needsHeader;
        try {
            needsHeader = !Files.exists(target) || Files.size(target) == 0L;
        } catch (IOException error) {
            needsHeader = true;
        }
        if (needsHeader) {
            builder.append(String.join(",", parameters)).append('\n');
        }

        List<String> row = new ArrayList<String>(parameters.size());
        for (String name : parameters) {
            String value = values.get(name);
            row.add(quote(value == null ? "" : value));
        }
        builder.append(String.join(",", row)).append('\n');

        append(target, builder.toString());
    }

    private void writeGetId(Path target) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String[]> parameter : PARAMETER_CATALOG.entrySet()) {
            String[] spec = parameter.getValue();
            builder.append(parameter.getKey()).append(',')
                    .append(spec[0]).append(',')
                    .append(spec[1]).append(',')
                    .append(spec[2]).append(',')
                    .append(spec[3]).append(',')
                    .append('"').append(spec[4]).append("\",")
                    .append('"').append(spec[5]).append("\"\n");
        }
        write(target, builder.toString());
    }

    private void writeMachineIni() {
        String content = "[MACHINES]\n"
                + "1=" + machineId + "\n"
                + "\n"
                + "[" + machineId + "]\n"
                + "SESSIONPATH=" + sessionDir + "\n"
                + "MAXSESSIONS=" + maxSessions + "\n";
        write(sessionDir.resolve("MACHINE.INI"), content);
    }

    private static void append(Path target, String content) {
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.write(target, content.getBytes(StandardCharsets.ISO_8859_1),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось дописать " + target, error);
        }
    }

    private static void write(Path target, String content) {
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.write(target, content.getBytes(StandardCharsets.ISO_8859_1));
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось записать " + target, error);
        }
    }

    private static String quote(String value) {
        return value.indexOf(',') >= 0 || value.indexOf('"') >= 0 ? "\"" + value + "\"" : value;
    }

    /** Разобрать `TIME hh:mm:ss` в секунды. */
    static long parseInterval(String cyclic) {
        String[] parts = cyclic.split("\\s+");
        if (parts.length < 2 || parts[1].indexOf(':') < 0) {
            return 10L;
        }
        String[] pieces = parts[1].split(":");
        try {
            long hours = Long.parseLong(pieces[0]);
            long minutes = Long.parseLong(pieces[1]);
            long seconds = Long.parseLong(pieces[2]);
            return Math.max(hours * 3600L + minutes * 60L + seconds, 1L);
        } catch (RuntimeException ignored) {
            return 10L;
        }
    }

    private static final class ActiveReport {
        private final ReportSpec spec;
        private long lastEmitNanos;

        private ActiveReport(ReportSpec spec) {
            this.spec = spec;
        }
    }
}
