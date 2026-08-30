package ru.mydream.em63.config;

import java.util.Map;

/** Параметры подключения к брокеру MQTT. */
public final class MqttConfig {

    private boolean enabled;
    private String host = "localhost";
    private int port = 1883;
    private String clientId = "em63-gateway";
    private String username;
    private String password;
    private boolean tls;
    private int qos = 1;
    private int keepAliveSeconds = 30;

    public static MqttConfig fromMap(Map<String, Object> data) {
        MqttConfig config = new MqttConfig();
        if (data == null) {
            return config;
        }
        config.enabled = Yaml.bool(data, "enabled", false);
        config.host = Yaml.string(data, "host", config.host);
        config.port = Yaml.integer(data, "port", config.port);
        config.clientId = Yaml.string(data, "client_id", config.clientId);
        config.username = Yaml.string(data, "username", null);
        config.password = Yaml.string(data, "password", null);
        config.tls = Yaml.bool(data, "tls", false);
        config.qos = Yaml.integer(data, "qos", config.qos);
        config.keepAliveSeconds = Yaml.integer(data, "keepalive", config.keepAliveSeconds);
        return config;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public String getClientId() {
        return clientId;
    }

    public String getUsername() {
        return username;
    }

    public String getPassword() {
        return password;
    }

    public boolean isTls() {
        return tls;
    }

    public int getQos() {
        return qos;
    }

    public int getKeepAliveSeconds() {
        return keepAliveSeconds;
    }
}
