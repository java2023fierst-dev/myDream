package ru.mydream.em63.model;

/** Машина не ответила на файл-запрос сессии за отведённое время. */
public class SessionTimeoutException extends Em63Exception {

    private static final long serialVersionUID = 1L;

    public SessionTimeoutException(String message) {
        super(message);
    }
}
