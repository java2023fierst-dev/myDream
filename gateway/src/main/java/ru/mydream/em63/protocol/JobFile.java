package ru.mydream.em63.protocol;

import java.util.ArrayList;
import java.util.List;

/** JOB-файл представительского уровня: заголовок JOB и набор команд. */
public final class JobFile {

    private String name;
    private String responsePath;
    private final List<JobCommand> commands = new ArrayList<JobCommand>();

    public JobFile() {
        this("", "");
    }

    public JobFile(String name, String responsePath) {
        this.name = name;
        this.responsePath = responsePath;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getResponsePath() {
        return responsePath;
    }

    public void setResponsePath(String responsePath) {
        this.responsePath = responsePath;
    }

    public List<JobCommand> getCommands() {
        return commands;
    }

    public JobFile add(JobCommand command) {
        commands.add(command);
        return this;
    }

    public String render() {
        StringBuilder builder = new StringBuilder();
        builder.append("JOB ").append(name).append(" RESPONSE \"").append(responsePath).append("\";\n\n");
        for (JobCommand command : commands) {
            builder.append(command.render()).append("\n\n");
        }
        return builder.toString();
    }
}
