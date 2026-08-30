package ru.mydream.em63.protocol;

/** Команда сессионного уровня: `{идентификатор} {команда} [параметр];`. */
public final class SessionCommand {

    private final String identifier;
    private final String command;
    private final String argument;

    public SessionCommand(String identifier, String command, String argument) {
        this.identifier = identifier;
        this.command = command;
        this.argument = argument;
    }

    public static SessionCommand connect(int index) {
        return new SessionCommand(String.format("%08d", Integer.valueOf(index)), "CONNECT", null);
    }

    public static SessionCommand execute(String jobPath, int index) {
        return new SessionCommand(String.format("%08d", Integer.valueOf(index)), "EXECUTE", jobPath);
    }

    public String getIdentifier() {
        return identifier;
    }

    public String getCommand() {
        return command;
    }

    public String getArgument() {
        return argument;
    }

    public String render() {
        if (argument == null) {
            return identifier + " " + command + ";";
        }
        return identifier + " " + command + " \"" + argument + "\";";
    }

    @Override
    public String toString() {
        return render();
    }
}
