package ru.mydream.em63.publish;

import java.io.Closeable;
import java.util.Map;

/** Приёмник сообщений системы мониторинга. */
public interface Publisher extends Closeable {

    /**
     * Опубликовать одно сообщение.
     *
     * @throws PublishException если приёмник временно недоступен; вызывающий код
     *                          вправе повторить отправку позже
     */
    void publish(String topic, Map<String, Object> payload);

    @Override
    void close();
}
