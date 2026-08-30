package ru.mydream.em63.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Корневая конфигурация шлюза. */
public final class GatewayConfig {

    private String topicPrefix = "plant/site/area/line";
    private List<MachineConfig> machines = new ArrayList<MachineConfig>();
    private MqttConfig mqtt = new MqttConfig();
    private Path jsonlPath;
    private Path metricsPath;

    public static GatewayConfig fromMap(Map<String, Object> data) {
        GatewayConfig config = new GatewayConfig();
        if (data == null) {
            return config;
        }

        String prefix = Yaml.string(data, "topic_prefix", config.topicPrefix);
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        config.topicPrefix = prefix;

        for (Map<String, Object> machine : Yaml.maps(data, "machines")) {
            config.machines.add(MachineConfig.fromMap(machine));
        }

        config.mqtt = MqttConfig.fromMap(Yaml.map(data, "mqtt"));

        String jsonl = Yaml.string(data, "jsonl_path", null);
        config.jsonlPath = jsonl == null ? null : Paths.get(jsonl);

        String metrics = Yaml.string(data, "metrics_path", null);
        config.metricsPath = metrics == null ? null : Paths.get(metrics);

        return config;
    }

    /** Загрузить конфигурацию из YAML-файла. */
    @SuppressWarnings("unchecked")
    public static GatewayConfig load(Path path) {
        try {
            String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            Object parsed = new org.yaml.snakeyaml.Yaml().load(text);
            Map<String, Object> data = parsed instanceof Map
                    ? (Map<String, Object>) parsed
                    : new LinkedHashMap<String, Object>();
            return fromMap(data);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось прочитать конфигурацию " + path, error);
        }
    }

    public String getTopicPrefix() {
        return topicPrefix;
    }

    public List<MachineConfig> getMachines() {
        return Collections.unmodifiableList(machines);
    }

    public MqttConfig getMqtt() {
        return mqtt;
    }

    public Path getJsonlPath() {
        return jsonlPath;
    }

    public Path getMetricsPath() {
        return metricsPath;
    }
}
