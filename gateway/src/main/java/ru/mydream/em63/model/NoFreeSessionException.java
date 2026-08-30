package ru.mydream.em63.model;

/** Все номера сессий из пула MaxSessions заняты. */
public class NoFreeSessionException extends Em63Exception {

    private static final long serialVersionUID = 1L;

    public NoFreeSessionException(String message) {
        super(message);
    }
}
