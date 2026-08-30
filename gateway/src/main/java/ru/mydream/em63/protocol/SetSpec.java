package ru.mydream.em63.protocol;

/** Команда SET — запись значения в машину. */
public final class SetSpec implements JobCommand {

    private final String token;
    private final Object value;

    public SetSpec(String token, Object value) {
        this.token = token;
        this.value = value;
    }

    public String getToken() {
        return token;
    }

    public Object getValue() {
        return value;
    }

    @Override
    public String render() {
        String rendered = value instanceof Number ? value.toString() : "\"" + value + "\"";
        return "SET " + token + " " + rendered + ";";
    }
}
