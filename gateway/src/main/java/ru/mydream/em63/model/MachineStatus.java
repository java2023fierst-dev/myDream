package ru.mydream.em63.model;

/** Расшифровка пятисимвольного поля ActStsMach. */
public final class MachineStatus {

    /** Режим работы машины (позиция 2 поля ActStsMach). */
    public enum Mode {
        AUTOMATIC,
        SEMI_AUTOMATIC,
        MANUAL,
        SETUP,
        HOLD_TO_RUN,
        COMMISSIONING,
        IDLE,
        UNKNOWN
    }

    private final String raw;
    private final boolean powered;
    private final Mode mode;
    private final boolean assistanceRequired;
    private final boolean lastCycleBad;
    private final boolean alarmActive;

    public MachineStatus(String raw,
                         boolean powered,
                         Mode mode,
                         boolean assistanceRequired,
                         boolean lastCycleBad,
                         boolean alarmActive) {
        this.raw = raw;
        this.powered = powered;
        this.mode = mode;
        this.assistanceRequired = assistanceRequired;
        this.lastCycleBad = lastCycleBad;
        this.alarmActive = alarmActive;
    }

    public String getRaw() {
        return raw;
    }

    public boolean isPowered() {
        return powered;
    }

    public Mode getMode() {
        return mode;
    }

    public boolean isAssistanceRequired() {
        return assistanceRequired;
    }

    public boolean isLastCycleBad() {
        return lastCycleBad;
    }

    public boolean isAlarmActive() {
        return alarmActive;
    }

    /** Машина считается выпускающей продукцию в автоматическом и полуавтоматическом режимах. */
    public boolean isProducing() {
        return powered && (mode == Mode.AUTOMATIC || mode == Mode.SEMI_AUTOMATIC);
    }

    @Override
    public String toString() {
        return raw + " (" + mode + (alarmActive ? ", авария" : "") + ")";
    }
}
