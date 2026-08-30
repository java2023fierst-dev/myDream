package ru.mydream.em63.publish;

/** Сообщение не удалось доставить; отправку имеет смысл повторить. */
public class PublishException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PublishException(String message) {
        super(message);
    }

    public PublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
