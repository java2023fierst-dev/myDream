package ru.mydream.em63.publish;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Запись сообщений в файл JSON Lines — для отладки и приёмочных тестов. */
public final class JsonlPublisher implements Publisher {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path path;

    public JsonlPublisher(Path path) {
        this.path = path;
    }

    public Path getPath() {
        return path;
    }

    @Override
    public synchronized void publish(String topic, Map<String, Object> payload) {
        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put("topic", topic);
        envelope.put("payload", payload);
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            String line = MAPPER.writeValueAsString(envelope) + "\n";
            Files.write(path, line.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            throw new PublishException("не удалось записать " + path, error);
        }
    }

    @Override
    public void close() {
        // файл открывается на время записи, закрывать нечего
    }
}
