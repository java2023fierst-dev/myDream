package ru.mydream.em63.model;

/** Ответ сессионного уровня на одну команду из файла SESSnnnn.REQ. */
public final class SessionResponse {

    private final String identifier;
    private final boolean processed;
    private final String info;
    private final String errorClass;
    private final String errorCode;
    private final String description;

    private SessionResponse(String identifier,
                            boolean processed,
                            String info,
                            String errorClass,
                            String errorCode,
                            String description) {
        this.identifier = identifier;
        this.processed = processed;
        this.info = info;
        this.errorClass = errorClass;
        this.errorCode = errorCode;
        this.description = description;
    }

    public static SessionResponse processed(String identifier, String info) {
        return new SessionResponse(identifier, true, info == null ? "" : info, "", "", "");
    }

    public static SessionResponse error(String identifier,
                                        String errorClass,
                                        String errorCode,
                                        String description) {
        return new SessionResponse(identifier, false, "", errorClass, errorCode, description);
    }

    public String getIdentifier() {
        return identifier;
    }

    public boolean isProcessed() {
        return processed;
    }

    public boolean isFailed() {
        return !processed;
    }

    public String getInfo() {
        return info;
    }

    public String getErrorClass() {
        return errorClass;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getDescription() {
        return description;
    }

    @Override
    public String toString() {
        return processed
                ? identifier + " PROCESSED " + info
                : identifier + " ERROR " + errorClass + "/" + errorCode + " " + description;
    }
}
