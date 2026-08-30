package ru.mydream.em63.model;

import java.time.LocalDateTime;

/** Ответ представительского уровня на одну команду из JOB-файла. */
public final class JobCommandResult {

    private final int index;
    private final boolean processed;
    private final String info;
    private final String errorClass;
    private final String errorCode;
    private final LocalDateTime timestamp;

    private JobCommandResult(int index,
                             boolean processed,
                             String info,
                             String errorClass,
                             String errorCode,
                             LocalDateTime timestamp) {
        this.index = index;
        this.processed = processed;
        this.info = info;
        this.errorClass = errorClass;
        this.errorCode = errorCode;
        this.timestamp = timestamp;
    }

    public static JobCommandResult processed(int index, String info) {
        return new JobCommandResult(index, true, info == null ? "" : info, "", "", null);
    }

    public static JobCommandResult processed(int index, String info, LocalDateTime timestamp) {
        return new JobCommandResult(index, true, info == null ? "" : info, "", "", timestamp);
    }

    public static JobCommandResult error(int index,
                                         String info,
                                         String errorClass,
                                         String errorCode) {
        return new JobCommandResult(index, false, info, errorClass, errorCode, null);
    }

    public static JobCommandResult error(int index,
                                         String info,
                                         String errorClass,
                                         String errorCode,
                                         LocalDateTime timestamp) {
        return new JobCommandResult(index, false, info, errorClass, errorCode, timestamp);
    }

    public int getIndex() {
        return index;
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

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    @Override
    public String toString() {
        return "COMMAND " + index + (processed ? " PROCESSED " : " ERROR ") + info;
    }
}
