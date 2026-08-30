package ru.mydream.em63.publish;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Обёртка store-and-forward поверх любого приёмника.
 *
 * <p>При недоступности приёмника сообщения копятся в очереди и досылаются при
 * следующей успешной публикации. Переполнение очереди отбрасывает самые старые
 * сообщения, чтобы шлюз не исчерпал память.
 */
public final class BufferedPublisher implements Publisher {

    private static final Logger LOG = Logger.getLogger(BufferedPublisher.class.getName());

    private final Publisher target;
    private final int maxQueue;
    private final Deque<Message> queue = new ArrayDeque<Message>();

    public BufferedPublisher(Publisher target) {
        this(target, 50_000);
    }

    public BufferedPublisher(Publisher target, int maxQueue) {
        this.target = target;
        this.maxQueue = maxQueue;
    }

    public int getQueueDepth() {
        synchronized (queue) {
            return queue.size();
        }
    }

    @Override
    public void publish(String topic, Map<String, Object> payload) {
        synchronized (queue) {
            queue.addLast(new Message(topic, payload));
            while (queue.size() > maxQueue) {
                queue.removeFirst();
            }
        }
        flush();
    }

    /** Попытаться отправить накопленное. Возвращает число отправленных сообщений. */
    public int flush() {
        int sent = 0;
        while (true) {
            Message message;
            synchronized (queue) {
                message = queue.peekFirst();
            }
            if (message == null) {
                return sent;
            }
            try {
                target.publish(message.topic, message.payload);
            } catch (RuntimeException error) {
                LOG.warning("публикация отложена (" + error.getMessage()
                        + "), в очереди " + getQueueDepth());
                return sent;
            }
            synchronized (queue) {
                if (!queue.isEmpty()) {
                    queue.removeFirst();
                }
            }
            sent++;
        }
    }

    @Override
    public void close() {
        flush();
        target.close();
    }

    private static final class Message {
        private final String topic;
        private final Map<String, Object> payload;

        private Message(String topic, Map<String, Object> payload) {
            this.topic = topic;
            this.payload = payload;
        }
    }
}
