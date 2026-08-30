package ru.mydream.em63.config;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Одна машина: каталог сессий и состав снимаемых данных. */
public final class MachineConfig {

    /**
     * Поцикловые параметры по умолчанию.
     *
     * <p>Набор соответствует приоритету 1 и 2 из документа 04: счётчики и время
     * цикла для OEE плюс ключевые для качества признаки — остаточная подушка,
     * время впрыска и давление в точке переключения.
     */
    public static final List<String> DEFAULT_SHOT_PARAMETERS = Collections.unmodifiableList(
            Arrays.asList(
                    "ActCntCyc",
                    "ActCntPrt",
                    "ActCntCycRej",
                    "ActCntPrtRej",
                    "ActTimCyc",
                    "SetTimCyc",
                    "ActTimFill[1]",
                    "ActTimPlst[1]",
                    "ActStrCsh[1]",
                    "ActPrsXfrHyd[1]",
                    "ActPrsHldHydMax",
                    "ActPrsMachHydMax",
                    "ActSpdPlstAve[1]",
                    "ActFrcClp",
                    "ActTmpMlt",
                    "ActTmpOil"));

    public static final List<String> DEFAULT_STATUS_PARAMETERS = Collections.unmodifiableList(
            Arrays.asList(
                    "ActStsMach",
                    "ActStsCyc",
                    "ActCntCyc",
                    "ActTmpOil",
                    "ActTmpCab",
                    "SetDescJob",
                    "SetDescPrt",
                    "SetDescMld",
                    "SetRecMld",
                    "SetDescOp"));

    private String machineId;
    private Path sessionDir;
    private Path workDir;
    private int maxSessions = 4;
    private boolean allowWrites;
    private boolean syncClock;
    private long pollIntervalMillis = 1_000L;
    private int statusIntervalSeconds = 10;
    private long responseTimeoutMillis = 30_000L;
    private long staleFileAgeSeconds = 300L;
    private List<String> shotParameters = DEFAULT_SHOT_PARAMETERS;
    private List<String> statusParameters = DEFAULT_STATUS_PARAMETERS;

    public MachineConfig(String machineId, Path sessionDir, Path workDir) {
        this.machineId = machineId;
        this.sessionDir = sessionDir;
        this.workDir = workDir;
    }

    public static MachineConfig fromMap(Map<String, Object> data) {
        String machineId = Yaml.string(data, "machine_id", null);
        if (machineId == null) {
            throw new IllegalArgumentException("в описании машины не задан machine_id");
        }
        String sessionDir = Yaml.string(data, "session_dir", null);
        if (sessionDir == null) {
            throw new IllegalArgumentException("машина " + machineId + ": не задан session_dir");
        }
        String workDir = Yaml.string(data, "work_dir", "/var/lib/em63/" + machineId);

        MachineConfig config = new MachineConfig(
                machineId, Paths.get(sessionDir), Paths.get(workDir));
        config.maxSessions = Yaml.integer(data, "max_sessions", config.maxSessions);
        config.allowWrites = Yaml.bool(data, "allow_writes", false);
        config.syncClock = Yaml.bool(data, "sync_clock", false);
        config.pollIntervalMillis = (long) (Yaml.decimal(data, "poll_interval", 1.0d) * 1000.0d);
        config.statusIntervalSeconds = Yaml.integer(data, "status_interval", config.statusIntervalSeconds);
        config.responseTimeoutMillis = (long) (Yaml.decimal(data, "response_timeout", 30.0d) * 1000.0d);
        config.staleFileAgeSeconds = Yaml.longValue(data, "stale_file_age", config.staleFileAgeSeconds);
        config.shotParameters = Yaml.strings(data, "shot_parameters", DEFAULT_SHOT_PARAMETERS);
        config.statusParameters = Yaml.strings(data, "status_parameters", DEFAULT_STATUS_PARAMETERS);
        return config;
    }

    public String getMachineId() {
        return machineId;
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

    public boolean isSyncClock() {
        return syncClock;
    }

    public long getPollIntervalMillis() {
        return pollIntervalMillis;
    }

    public int getStatusIntervalSeconds() {
        return statusIntervalSeconds;
    }

    public long getResponseTimeoutMillis() {
        return responseTimeoutMillis;
    }

    public long getStaleFileAgeSeconds() {
        return staleFileAgeSeconds;
    }

    public List<String> getShotParameters() {
        return shotParameters;
    }

    public List<String> getStatusParameters() {
        return statusParameters;
    }

    public MachineConfig setMaxSessions(int value) {
        this.maxSessions = value;
        return this;
    }

    public MachineConfig setAllowWrites(boolean value) {
        this.allowWrites = value;
        return this;
    }

    public MachineConfig setSyncClock(boolean value) {
        this.syncClock = value;
        return this;
    }

    public MachineConfig setPollIntervalMillis(long value) {
        this.pollIntervalMillis = value;
        return this;
    }

    public MachineConfig setStatusIntervalSeconds(int value) {
        this.statusIntervalSeconds = value;
        return this;
    }

    public MachineConfig setResponseTimeoutMillis(long value) {
        this.responseTimeoutMillis = value;
        return this;
    }

    public MachineConfig setStaleFileAgeSeconds(long value) {
        this.staleFileAgeSeconds = value;
        return this;
    }

    public MachineConfig setShotParameters(List<String> value) {
        this.shotParameters = value;
        return this;
    }

    public MachineConfig setStatusParameters(List<String> value) {
        this.statusParameters = value;
        return this;
    }
}
