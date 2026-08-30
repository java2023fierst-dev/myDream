package ru.mydream.em63.protocol;

/** Команда GETID — выгрузка списка поддерживаемых машиной параметров. */
public final class GetIdSpec implements JobCommand {

    private final String target;

    public GetIdSpec(String target) {
        this.target = target;
    }

    public String getTarget() {
        return target;
    }

    @Override
    public String render() {
        return "GETID \"" + target + "\";";
    }
}
