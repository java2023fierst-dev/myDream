package ru.mydream.em63.runner;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import ru.mydream.em63.client.DatTailer;
import ru.mydream.em63.client.Em63Client;
import ru.mydream.em63.config.MachineConfig;
import ru.mydream.em63.health.Metrics;
import ru.mydream.em63.model.AlarmEvent;
import ru.mydream.em63.model.Em63Exception;
import ru.mydream.em63.model.MachineStatus;
import ru.mydream.em63.model.ParameterInfo;
import ru.mydream.em63.model.ShotRecord;
import ru.mydream.em63.normalize.Normalizer;
import ru.mydream.em63.parser.DatParser;
import ru.mydream.em63.publish.Publisher;

/** Сборщик данных одной машины: связывает клиент, нормализацию и публикацию. */
public final class MachineCollector {

    private static final Logger LOG = Logger.getLogger(MachineCollector.class.getName());

    private final MachineConfig config;
    private final Publisher publisher;
    private final String topicPrefix;
    private final Em63Client client;
    private final Metrics metrics;

    private Map<String, ParameterInfo> parameters = new LinkedHashMap<String, ParameterInfo>();
    private final Map<String, DatTailer> tailers = new LinkedHashMap<String, DatTailer>();
    private final Map<String, Boolean> activeAlarms = new HashMap<String, Boolean>();
    private Integer lastCycleCount;

    public MachineCollector(MachineConfig config, Publisher publisher, String topicPrefix) {
        this.config = config;
        this.publisher = publisher;
        this.topicPrefix = topicPrefix;
        this.metrics = new Metrics(config.getMachineId());
        this.client = Em63Client.builder(config.getSessionDir(), config.getWorkDir())
                .maxSessions(config.getMaxSessions())
                .responseTimeoutMillis(config.getResponseTimeoutMillis())
                .allowWrites(config.isAllowWrites())
                .build();
    }

    public MachineConfig getConfig() {
        return config;
    }

    public Em63Client getClient() {
        return client;
    }

    public Metrics getMetrics() {
        return metrics;
    }

    public Map<String, ParameterInfo> getParameters() {
        return parameters;
    }

    public String getBaseTopic() {
        return topicPrefix + "/" + config.getMachineId();
    }

    // --- пусконаладка -------------------------------------------------------

    /** Проверить связь, выгрузить паспорт машины и запустить задания. */
    public void setup() {
        metrics.increment(Metrics.STALE_FILES_REMOVED,
                client.cleanupStaleSessions(config.getStaleFileAgeSeconds()));

        if (!client.connect()) {
            throw new Em63Exception("машина " + config.getMachineId() + " не отвечает на CONNECT");
        }

        try {
            parameters = client.getId();
            LOG.info("машина " + config.getMachineId() + ": получен паспорт, "
                    + parameters.size() + " параметров");
        } catch (Em63Exception error) {
            LOG.warning("машина " + config.getMachineId()
                    + ": GETID недоступен (" + error.getMessage() + ")");
        }

        Path shotTarget = config.getWorkDir().resolve("shots.dat");
        Path statusTarget = config.getWorkDir().resolve("status.dat");
        Path alarmTarget = config.getWorkDir().resolve("alarms.dat");

        client.startShotReport(supported(config.getShotParameters()), shotTarget, null);
        client.startStatusReport(supported(config.getStatusParameters()), statusTarget,
                config.getStatusIntervalSeconds());
        client.startAlarmLog(alarmTarget);

        tailers.put("shots", new DatTailer(shotTarget, DatTailer.Mode.APPEND));
        tailers.put("status", new DatTailer(statusTarget, DatTailer.Mode.REWRITE));
        tailers.put("alarms", new DatTailer(alarmTarget, DatTailer.Mode.APPEND));

        if (config.isSyncClock() && config.isAllowWrites()) {
            client.syncClock(LocalDateTime.now());
        }
    }

    /**
     * Отфильтровать параметры, которых нет в паспорте машины.
     *
     * <p>Запрос неподдерживаемого токена приводит к ошибке всего задания, поэтому
     * список сверяется с ответом GETID. Если паспорт недоступен, список передаётся
     * как есть.
     */
    private List<String> supported(List<String> requested) {
        if (parameters.isEmpty()) {
            return requested;
        }
        List<String> available = new ArrayList<String>();
        TreeSet<String> missing = new TreeSet<String>();

        for (String name : requested) {
            if (parameters.containsKey(name)) {
                available.add(name);
            } else {
                missing.add(name);
            }
        }
        if (!missing.isEmpty()) {
            LOG.warning("машина " + config.getMachineId()
                    + ": параметры не поддерживаются и исключены: " + String.join(", ", missing));
        }
        return available;
    }

    // --- цикл сбора ---------------------------------------------------------

    /** Прочитать новые данные и опубликовать их. Возвращает число сообщений. */
    public int pollOnce() {
        int published = 0;
        try {
            published += collectShots();
            published += collectStatus();
            published += collectAlarms();
            metrics.markSuccess();
        } catch (RuntimeException error) {
            metrics.markError();
            LOG.log(Level.WARNING,
                    "машина " + config.getMachineId() + ": ошибка сбора", error);
        }
        publishHealth();
        return published;
    }

    /** Основной цикл до срабатывания сигнала остановки. */
    public void run(CountDownLatch stop) {
        setup();
        while (stop.getCount() > 0) {
            pollOnce();
            try {
                if (stop.await(config.getPollIntervalMillis(), TimeUnit.MILLISECONDS)) {
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // --- отдельные потоки данных -------------------------------------------

    private int collectShots() {
        String chunk = tailers.get("shots").readNew();
        if (chunk.trim().isEmpty()) {
            return 0;
        }

        DatParser.Report report = DatParser.parseReport(chunk);
        Instant now = Instant.now();
        int published = 0;

        for (Map<String, Object> values : report.getRecords()) {
            ShotRecord record = Normalizer.buildShotRecord(config.getMachineId(), values, now);

            int gap = Normalizer.detectShotGap(lastCycleCount, record.getCycleCount());
            if (gap > 0) {
                metrics.increment(Metrics.SHOT_GAPS, gap);
                LOG.warning("машина " + config.getMachineId()
                        + ": пропущено отливок по счётчику ActCntCyc: " + gap);
            }
            if (record.getCycleCount() != null) {
                lastCycleCount = record.getCycleCount();
            }

            trackClockOffset(record.getMachineTime(), now);
            publisher.publish(getBaseTopic() + "/shot", record.toPayload());
            metrics.increment(Metrics.SHOTS);
            published++;
        }
        return published;
    }

    private int collectStatus() {
        String chunk = tailers.get("status").readNew();
        if (chunk.trim().isEmpty()) {
            return 0;
        }

        Map<String, Object> values = DatParser.parseStatus(chunk);
        if (values.isEmpty()) {
            return 0;
        }

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("machine_id", config.getMachineId());
        payload.put("gateway_time", Instant.now().toString());
        payload.put("values", values);

        Object rawStatus = values.get("ActStsMach");
        if (rawStatus != null) {
            MachineStatus status = Normalizer.decodeMachineStatus(String.valueOf(rawStatus));
            Map<String, Object> state = new LinkedHashMap<String, Object>();
            state.put("powered", Boolean.valueOf(status.isPowered()));
            state.put("mode", status.getMode().name());
            state.put("assistance_required", Boolean.valueOf(status.isAssistanceRequired()));
            state.put("last_cycle_bad", Boolean.valueOf(status.isLastCycleBad()));
            state.put("alarm_active", Boolean.valueOf(status.isAlarmActive()));
            state.put("producing", Boolean.valueOf(status.isProducing()));
            payload.put("state", state);
        }

        publisher.publish(getBaseTopic() + "/status", payload);
        return 1;
    }

    private int collectAlarms() {
        String chunk = tailers.get("alarms").readNew();
        if (chunk.trim().isEmpty()) {
            return 0;
        }

        Instant now = Instant.now();
        int published = 0;
        for (DatParser.Event event : DatParser.parseEvents(chunk)) {
            AlarmEvent alarm = Normalizer.buildAlarmEvent(config.getMachineId(), event, now);
            if (isDuplicate(alarm.getCode(), alarm.isActive())) {
                continue;
            }
            publisher.publish(getBaseTopic() + "/alarm", alarm.toPayload());
            metrics.increment(Metrics.ALARMS);
            published++;
        }
        return published;
    }

    /**
     * Отсечь повторную публикацию уже известного состояния аварии.
     *
     * <p>Журнал аварий может перечитываться целиком после перезапуска задания,
     * поэтому состояние каждой аварии отслеживается отдельно.
     */
    private boolean isDuplicate(String code, boolean active) {
        Boolean previous = activeAlarms.get(code);
        if (previous != null && previous.booleanValue() == active) {
            return true;
        }
        activeAlarms.put(code, Boolean.valueOf(active));
        return false;
    }

    /** Расхождение часов машины и шлюза — косвенный признак севшей батареи. */
    private void trackClockOffset(LocalDateTime machineTime, Instant now) {
        if (machineTime == null) {
            return;
        }
        long offset = now.getEpochSecond() - machineTime.toEpochSecond(ZoneOffset.UTC);
        metrics.set(Metrics.CLOCK_OFFSET, offset);
    }

    private void publishHealth() {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("machine_id", config.getMachineId());
        payload.put("gateway_time", Instant.now().toString());
        payload.put("metrics", metrics.snapshot());
        publisher.publish(getBaseTopic() + "/health", payload);
    }

    public void writeMetricsFile(Path path) {
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.write(path, metrics.renderPrometheus().getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось записать метрики в " + path, error);
        }
    }
}
