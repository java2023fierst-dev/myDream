package ru.mydream.em63;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.mydream.em63.config.MachineConfig;
import ru.mydream.em63.health.Metrics;
import ru.mydream.em63.publish.BufferedPublisher;
import ru.mydream.em63.publish.JsonlPublisher;
import ru.mydream.em63.publish.PublishException;
import ru.mydream.em63.publish.Publisher;
import ru.mydream.em63.runner.MachineCollector;
import ru.mydream.em63.simulator.MachineSimulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Сквозной тест: симулятор машины → шлюз → публикация. */
class EndToEndTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private MachineSimulator simulator;
    private MachineConfig config;
    private Path output;

    @BeforeEach
    void setUp() {
        simulator = new MachineSimulator(
                tempDir.resolve("session"), "IMM-E2E", 4, 8.0d, 0.02d, 1L);
        config = new MachineConfig("imm-e2e", simulator.getSessionDir(), tempDir.resolve("work"))
                .setPollIntervalMillis(50L)
                .setStatusIntervalSeconds(1)
                .setResponseTimeoutMillis(3_000L);
        output = tempDir.resolve("out.jsonl");
    }

    private MachineCollector collector() {
        return new MachineCollector(config, new JsonlPublisher(output), "plant/test/line-a");
    }

    @Test
    @DisplayName("вся цепочка публикует отливки, статус и аварии")
    void fullChainPublishesShotsStatusAndAlarms() throws IOException {
        MachineCollector collector = collector();
        SimulatorDriver.drive(simulator, collector::setup);

        assertTrue(collector.getParameters().containsKey("ActCntCyc"));

        for (int i = 0; i < 5; i++) {
            simulator.runCycle();
        }
        simulator.raiseAlarm("0010", "Clamping force too high", true);
        simulator.tickTimeReports();

        collector.pollOnce();

        List<Map<String, Object>> messages = readMessages();
        List<Map<String, Object>> shots = byTopicSuffix(messages, "/shot");
        List<Map<String, Object>> alarms = byTopicSuffix(messages, "/alarm");
        List<Map<String, Object>> statuses = byTopicSuffix(messages, "/status");

        assertEquals(5, shots.size());
        assertEquals(1, alarms.size());
        assertFalse(statuses.isEmpty(), "статусный отчёт не опубликован");
        for (Map<String, Object> message : messages) {
            assertTrue(String.valueOf(message.get("topic"))
                    .startsWith("plant/test/line-a/imm-e2e/"));
        }

        Map<String, Object> firstShot = payloadOf(shots.get(0));
        Map<String, Object> values = valuesOf(firstShot);
        assertEquals(1, ((Number) values.get("ActCntCyc")).intValue());
        assertTrue(((Number) values.get("ActTimCyc")).doubleValue() > 0.0d);
        assertTrue(values.containsKey("ActStrCsh[1]"));
        assertNotNull(firstShot.get("machine_time"));
        assertEquals(1, ((Number) firstShot.get("sequence")).intValue());

        Map<String, Object> alarm = payloadOf(alarms.get(0));
        assertEquals("0010", alarm.get("code"));
        assertEquals(Boolean.TRUE, alarm.get("active"));
        assertEquals("Clamping force too high", alarm.get("text"));

        Map<String, Object> state = mapOf(
                payloadOf(statuses.get(statuses.size() - 1)), "state");
        assertEquals("AUTOMATIC", state.get("mode"));
        assertEquals(Boolean.TRUE, state.get("alarm_active"));
        assertEquals(Boolean.TRUE, state.get("producing"));
    }

    @Test
    @DisplayName("неподдерживаемые параметры исключаются из отчёта")
    void unsupportedParametersAreDroppedFromReport() throws IOException {
        config.setShotParameters(java.util.Arrays.asList(
                "ActCntCyc", "ActTimCyc", "@NoSuchParameter"));
        MachineCollector collector = collector();

        SimulatorDriver.drive(simulator, collector::setup);
        simulator.runCycle();
        collector.pollOnce();

        Map<String, Object> values = valuesOf(
                payloadOf(byTopicSuffix(readMessages(), "/shot").get(0)));

        assertFalse(values.containsKey("@NoSuchParameter"));
        assertEquals(1, ((Number) values.get("ActCntCyc")).intValue());
    }

    @Test
    @DisplayName("пропуск отливок обнаруживается по счётчику циклов")
    void shotGapIsDetectedAndCounted() {
        MachineCollector collector = collector();
        SimulatorDriver.drive(simulator, collector::setup);

        simulator.runCycle();
        collector.pollOnce();

        simulator.setCycleCount(simulator.getCycleCount() + 3);
        simulator.runCycle();
        collector.pollOnce();

        assertEquals(3.0d, collector.getMetrics().get(Metrics.SHOT_GAPS), 0.0001d);
    }

    @Test
    @DisplayName("повторное состояние аварии не публикуется дважды")
    void duplicateAlarmStatesAreNotRepublished() {
        MachineCollector collector = collector();
        SimulatorDriver.drive(simulator, collector::setup);

        simulator.raiseAlarm("0003", "Value out of range", true);
        collector.pollOnce();
        simulator.raiseAlarm("0003", "Value out of range", true);
        collector.pollOnce();
        simulator.raiseAlarm("0003", "Value out of range", false);
        collector.pollOnce();

        assertEquals(2.0d, collector.getMetrics().get(Metrics.ALARMS), 0.0001d);
    }

    @Test
    @DisplayName("буфер досылает сообщения после восстановления связи")
    void bufferedPublisherResendsAfterOutage() {
        FlakyPublisher flaky = new FlakyPublisher(3);
        BufferedPublisher buffered = new BufferedPublisher(flaky);

        for (int i = 0; i < 3; i++) {
            buffered.publish("topic", payload(i));
        }
        assertTrue(flaky.messages.isEmpty());
        assertEquals(3, buffered.getQueueDepth());

        buffered.publish("topic", payload(3));

        assertEquals(4, flaky.messages.size());
        for (int i = 0; i < 4; i++) {
            assertEquals(Integer.valueOf(i), flaky.messages.get(i).get("n"));
        }
        assertEquals(0, buffered.getQueueDepth());
    }

    @Test
    @DisplayName("переполненный буфер отбрасывает самые старые сообщения")
    void bufferedPublisherDropsOldestWhenQueueIsFull() {
        BufferedPublisher buffered = new BufferedPublisher(new FlakyPublisher(1_000), 10);

        for (int i = 0; i < 25; i++) {
            buffered.publish("topic", payload(i));
        }

        assertEquals(10, buffered.getQueueDepth());
    }

    @Test
    @DisplayName("метрики отдаются в формате Prometheus")
    void metricsRenderInPrometheusFormat() {
        MachineCollector collector = collector();
        SimulatorDriver.drive(simulator, collector::setup);
        simulator.runCycle();
        collector.pollOnce();

        String rendered = collector.getMetrics().renderPrometheus();

        assertTrue(rendered.contains("em63_shots_total{machine=\"imm-e2e\"}"));
        assertTrue(rendered.contains("# TYPE em63_shots_total counter"));
        assertTrue(rendered.contains("em63_last_success_timestamp"));
    }

    @Test
    @DisplayName("сбор не падает, когда файлы данных исчезли")
    void collectorSurvivesUnavailableMachine() throws IOException {
        MachineCollector collector = collector();
        SimulatorDriver.drive(simulator, collector::setup);

        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(config.getWorkDir(), "*.dat")) {
            for (Path path : stream) {
                Files.deleteIfExists(path);
            }
        }

        assertEquals(0, collector.pollOnce());
        assertTrue(collector.getMetrics().get(Metrics.SESSION_SUCCESS) >= 1.0d);
    }

    // --- вспомогательное ----------------------------------------------------

    private static Map<String, Object> payload(int index) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("n", Integer.valueOf(index));
        return payload;
    }

    private List<Map<String, Object>> readMessages() throws IOException {
        List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
        if (!Files.exists(output)) {
            return messages;
        }
        for (String line : new String(Files.readAllBytes(output), StandardCharsets.UTF_8)
                .split("\\R")) {
            if (!line.trim().isEmpty()) {
                messages.add(MAPPER.readValue(line, new TypeReference<Map<String, Object>>() {
                }));
            }
        }
        return messages;
    }

    private static List<Map<String, Object>> byTopicSuffix(List<Map<String, Object>> messages,
                                                           String suffix) {
        List<Map<String, Object>> filtered = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> message : messages) {
            if (String.valueOf(message.get("topic")).endsWith(suffix)) {
                filtered.add(message);
            }
        }
        return filtered;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> payloadOf(Map<String, Object> message) {
        return (Map<String, Object>) message.get("payload");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Map<String, Object> parent, String key) {
        return (Map<String, Object>) parent.get(key);
    }

    private static Map<String, Object> valuesOf(Map<String, Object> payload) {
        return mapOf(payload, "values");
    }

    /** Приёмник, который «падает» первые N раз — проверка store-and-forward. */
    private static final class FlakyPublisher implements Publisher {
        private final List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
        private final Map<String, Integer> state = new HashMap<String, Integer>();

        private FlakyPublisher(int failures) {
            state.put("remaining", Integer.valueOf(failures));
        }

        @Override
        public void publish(String topic, Map<String, Object> payload) {
            int remaining = state.get("remaining").intValue();
            if (remaining > 0) {
                state.put("remaining", Integer.valueOf(remaining - 1));
                throw new PublishException("брокер недоступен");
            }
            messages.add(payload);
        }

        @Override
        public void close() {
            // ничего не удерживает ресурсы
        }
    }
}
