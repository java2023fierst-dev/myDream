package ru.mydream.em63.protocol;

/** Команда EVENT — журнал аварий (ALARMS) или список активных аварий (CURRENT_ALARMS). */
public final class EventSpec implements JobCommand {

    private final String name;
    private final String target;
    private final String eventType;
    private final String mode;
    private final String start;
    private final String stop;

    public EventSpec(String name, String target, String eventType, String mode, String start, String stop) {
        this.name = name;
        this.target = target;
        this.eventType = eventType.toUpperCase();
        this.mode = mode.toUpperCase();
        this.start = start;
        this.stop = stop;
    }

    public static EventSpec alarms(String name, String target, String mode) {
        return new EventSpec(name, target, "ALARMS", mode, "IMMEDIATE", "NEVER");
    }

    public String getName() {
        return name;
    }

    public String getTarget() {
        return target;
    }

    public String getEventType() {
        return eventType;
    }

    public String getMode() {
        return mode;
    }

    public String getStart() {
        return start;
    }

    public String getStop() {
        return stop;
    }

    public boolean isRewrite() {
        return "REWRITE".equals(mode);
    }

    @Override
    public String render() {
        return "EVENT " + name + " " + eventType + " " + mode + " \"" + target + "\"\n"
                + "  START " + start + "\n"
                + "  STOP " + stop + ";";
    }
}
