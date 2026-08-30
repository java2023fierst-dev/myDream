package ru.mydream.em63.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Команда REPORT — циклический отчёт технологических параметров.
 *
 * <p>{@code CYCLIC SHOT 1} даёт строку на каждую отливку, {@code CYCLIC TIME hh:mm:ss} —
 * периодический снимок. Режим APPEND дописывает файл, REWRITE перезаписывает его целиком.
 */
public final class ReportSpec implements JobCommand {

    private final String name;
    private final String target;
    private final List<String> parameters;
    private final String mode;
    private final String start;
    private final String stop;
    private final String cyclic;
    private final Integer session;

    private ReportSpec(Builder builder) {
        this.name = builder.name;
        this.target = builder.target;
        this.parameters = Collections.unmodifiableList(new ArrayList<String>(builder.parameters));
        this.mode = builder.mode;
        this.start = builder.start;
        this.stop = builder.stop;
        this.cyclic = builder.cyclic;
        this.session = builder.session;
    }

    public static Builder builder(String name, String target) {
        return new Builder(name, target);
    }

    public String getName() {
        return name;
    }

    public String getTarget() {
        return target;
    }

    public List<String> getParameters() {
        return parameters;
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

    public String getCyclic() {
        return cyclic;
    }

    public Integer getSession() {
        return session;
    }

    public boolean isRewrite() {
        return "REWRITE".equalsIgnoreCase(mode);
    }

    @Override
    public String render() {
        StringBuilder builder = new StringBuilder();
        builder.append("REPORT ").append(name).append(' ').append(mode)
                .append(" \"").append(target).append("\"\n");
        builder.append("  START ").append(start).append('\n');
        builder.append("  STOP ").append(stop).append('\n');
        builder.append("  CYCLIC ").append(cyclic).append('\n');
        if (session != null) {
            builder.append("  SESSION ").append(session).append('\n');
        }
        builder.append("  PARAMETERS\n    ");
        builder.append(String.join(",\n    ", parameters)).append(';');
        return builder.toString();
    }

    /** Сборщик команды REPORT со значениями по умолчанию из стандарта. */
    public static final class Builder {
        private final String name;
        private final String target;
        private List<String> parameters = new ArrayList<String>();
        private String mode = "APPEND";
        private String start = "IMMEDIATE";
        private String stop = "NEVER";
        private String cyclic = "SHOT 1";
        private Integer session;

        private Builder(String name, String target) {
            this.name = name;
            this.target = target;
        }

        public Builder parameters(List<String> value) {
            this.parameters = new ArrayList<String>(value);
            return this;
        }

        public Builder mode(String value) {
            this.mode = value.toUpperCase();
            return this;
        }

        public Builder start(String value) {
            this.start = value;
            return this;
        }

        public Builder stop(String value) {
            this.stop = value;
            return this;
        }

        public Builder cyclic(String value) {
            this.cyclic = value;
            return this;
        }

        public Builder session(Integer value) {
            this.session = value;
            return this;
        }

        public ReportSpec build() {
            return new ReportSpec(this);
        }
    }
}
