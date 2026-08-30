package ru.mydream.em63.model;

/** Ошибка обмена по EUROMAP 63. */
public class Em63Exception extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public Em63Exception(String message) {
        super(message);
    }

    public Em63Exception(String message, Throwable cause) {
        super(message, cause);
    }
}
