package ru.mydream.em63.publish;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import ru.mydream.em63.config.MqttConfig;

/**
 * Публикация в брокер MQTT.
 *
 * <p>QoS 1 и сохраняемая сессия выбраны намеренно: при кратковременном обрыве
 * брокер не теряет подтверждённые сообщения. Last Will сообщает системе
 * мониторинга о пропаже шлюза без ожидания таймаутов.
 */
public final class MqttPublisher implements Publisher {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final MqttConfig config;
    private final String statusTopic;
    private MqttClient client;

    public MqttPublisher(MqttConfig config, String statusTopic) {
        this.config = config;
        this.statusTopic = statusTopic;
    }

    public boolean isConnected() {
        return client != null && client.isConnected();
    }

    private void ensureConnected() {
        if (isConnected()) {
            return;
        }
        try {
            String scheme = config.isTls() ? "ssl://" : "tcp://";
            String uri = scheme + config.getHost() + ":" + config.getPort();

            if (client == null) {
                client = new MqttClient(uri, config.getClientId(), new MemoryPersistence());
            }

            MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(false);
            options.setAutomaticReconnect(true);
            options.setKeepAliveInterval(config.getKeepAliveSeconds());
            if (config.getUsername() != null) {
                options.setUserName(config.getUsername());
                if (config.getPassword() != null) {
                    options.setPassword(config.getPassword().toCharArray());
                }
            }
            options.setWill(statusTopic, offlinePayload(), 1, true);

            client.connect(options);
            client.publish(statusTopic, onlinePayload(), 1, true);
        } catch (MqttException error) {
            throw new PublishException("не удалось подключиться к брокеру MQTT", error);
        }
    }

    @Override
    public void publish(String topic, Map<String, Object> payload) {
        ensureConnected();
        try {
            byte[] body = MAPPER.writeValueAsBytes(payload);
            client.publish(topic, body, config.getQos(), false);
        } catch (JsonProcessingException error) {
            throw new PublishException("не удалось сериализовать сообщение для " + topic, error);
        } catch (MqttException error) {
            throw new PublishException("не удалось опубликовать в " + topic, error);
        }
    }

    @Override
    public void close() {
        if (client == null) {
            return;
        }
        try {
            if (client.isConnected()) {
                client.publish(statusTopic, offlinePayload(), 1, true);
                client.disconnect();
            }
            client.close();
        } catch (MqttException ignored) {
            // при закрытии ошибки брокера уже не влияют на работу шлюза
        } finally {
            client = null;
        }
    }

    private static byte[] onlinePayload() {
        return "{\"online\":true}".getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] offlinePayload() {
        return "{\"online\":false}".getBytes(StandardCharsets.UTF_8);
    }
}
