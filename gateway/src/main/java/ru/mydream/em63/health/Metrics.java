package ru.mydream.em63.health;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Метрики здоровья самого шлюза.
 *
 * <p>Без этих метрик остановленную машину невозможно отличить от сломанного сбора
 * данных — это отдельно оговорено в документе 04 («Здоровье сбора данных»).
 */
public final class Metrics {

    public static final String SESSION_SUCCESS = "em63_session_success_total";
    public static final String SESSION_ERRORS = "em63_session_errors_total";
    public static final String LAST_SUCCESS = "em63_last_success_timestamp";
    public static final String STALE_FILES_REMOVED = "em63_stale_files_removed_total";
    public static final String SHOTS = "em63_shots_total";
    public static final String ALARMS = "em63_alarms_total";
    public static final String SHOT_GAPS = "shot_gap_detected_total";
    public static final String QUEUE_DEPTH = "gateway_queue_depth";
    public static final String CLOCK_OFFSET = "gateway_clock_offset_seconds";
    public static final String PUBLISH_ERRORS = "gateway_publish_errors_total";
    public static final String MQTT_CONNECTED = "mqtt_connected";

    private static final Map<String, String> HELP;

    static {
        Map<String, String> help = new HashMap<String, String>();
        help.put(SESSION_SUCCESS, "Успешно завершённые сессии EUROMAP 63");
        help.put(SESSION_ERRORS, "Сессии EUROMAP 63, завершившиеся ошибкой");
        help.put(LAST_SUCCESS, "Unix-время последнего успешного чтения данных");
        help.put(STALE_FILES_REMOVED, "Удалённые осиротевшие файлы каталога сессий");
        help.put(SHOTS, "Прочитанные записи отливок");
        help.put(ALARMS, "Прочитанные события журнала аварий");
        help.put(SHOT_GAPS, "Пропущенные отливки по счётчику ActCntCyc");
        help.put(QUEUE_DEPTH, "Глубина буфера неотправленных сообщений");
        help.put(CLOCK_OFFSET, "Расхождение часов машины и шлюза");
        help.put(PUBLISH_ERRORS, "Ошибки публикации в систему мониторинга");
        help.put(MQTT_CONNECTED, "Состояние подключения к брокеру MQTT (1/0)");
        HELP = Collections.unmodifiableMap(help);
    }

    private final String machineId;
    private final Map<String, Double> counters = new ConcurrentHashMap<String, Double>();
    private final Map<String, Double> gauges = new ConcurrentHashMap<String, Double>();

    public Metrics(String machineId) {
        this.machineId = machineId;
    }

    public String getMachineId() {
        return machineId;
    }

    public void increment(String name) {
        increment(name, 1.0d);
    }

    public synchronized void increment(String name, double amount) {
        Double current = counters.get(name);
        counters.put(name, Double.valueOf((current == null ? 0.0d : current.doubleValue()) + amount));
    }

    public void set(String name, double value) {
        gauges.put(name, Double.valueOf(value));
    }

    public void markSuccess() {
        increment(SESSION_SUCCESS);
        set(LAST_SUCCESS, System.currentTimeMillis() / 1000.0d);
    }

    public void markError() {
        increment(SESSION_ERRORS);
    }

    public double get(String name) {
        Double value = counters.get(name);
        if (value == null) {
            value = gauges.get(name);
        }
        return value == null ? 0.0d : value.doubleValue();
    }

    public Map<String, Double> snapshot() {
        Map<String, Double> combined = new LinkedHashMap<String, Double>();
        combined.putAll(counters);
        combined.putAll(gauges);
        return combined;
    }

    /** Отрисовать метрики в Prometheus text exposition format. */
    public String renderPrometheus() {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, Double> entry : new TreeMap<String, Double>(snapshot()).entrySet()) {
            String name = entry.getKey();
            String help = HELP.get(name);
            if (help != null) {
                builder.append("# HELP ").append(name).append(' ').append(help).append('\n');
                builder.append("# TYPE ").append(name).append(' ')
                        .append(name.endsWith("_total") ? "counter" : "gauge").append('\n');
            }
            builder.append(name).append("{machine=\"").append(machineId).append("\"} ")
                    .append(format(entry.getValue().doubleValue())).append('\n');
        }
        return builder.toString();
    }

    private static String format(double value) {
        if (value == Math.rint(value) && !Double.isInfinite(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }
}
