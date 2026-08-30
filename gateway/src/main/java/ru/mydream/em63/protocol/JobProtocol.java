package ru.mydream.em63.protocol;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.mydream.em63.model.JobCommandResult;

/** Представительский уровень EUROMAP 63: сборка и разбор JOB-файлов и ответов на них. */
public final class JobProtocol {

    private static final Pattern JOB_HEADER = Pattern.compile(
            "JOB\\s+(?<name>\\S+)\\s+RESPONSE\\s*=?\\s*\"(?<path>[^\"]*)\"",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern REPORT_HEADER = Pattern.compile(
            "REPORT\\s+(?<name>\\S+)\\s+(?<mode>APPEND|REWRITE)\\s+\"(?<target>[^\"]*)\"",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern EVENT_HEADER = Pattern.compile(
            "EVENT\\s+(?<name>\\S+)\\s+(?<type>\\S+)\\s+(?<mode>APPEND|REWRITE)\\s+\"(?<target>[^\"]*)\"",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PARAMETERS = Pattern.compile(
            "PARAMETERS\\s+(?<params>.+)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern JOB_RESULT = Pattern.compile(
            "COMMAND\\s+(?<index>\\d+)\\s+"
                    + "(?:PROCESSED\\s+\"(?<info>[^\"]*)\""
                    + "|ERROR\\s+(?<cls>\\d{2})\\s+(?<code>\\d{8})\\s+\"(?<desc>[^\"]*)\")"
                    + "(?:\\s+(?<date>\\d{8})\\s+(?<time>\\d{2}:\\d{2}:\\d{2}))?",
            Pattern.CASE_INSENSITIVE);

    private static final DateTimeFormatter RESPONSE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss");

    private static final String[] CLAUSE_KEYWORDS =
            {"START", "STOP", "CYCLIC", "SESSION", "PARAMETERS"};

    private JobProtocol() {
    }

    /**
     * Разбор JOB-файла (нужен симулятору машины).
     *
     * <p>Поддерживается подмножество команд, необходимое для мониторинга:
     * JOB, REPORT, EVENT, GETID, SET.
     */
    public static JobFile parseJobFile(String text) {
        JobFile job = new JobFile();

        for (String statement : splitStatements(text)) {
            String keyword = statement.split("\\s+", 2)[0].toUpperCase();

            if ("JOB".equals(keyword)) {
                Matcher matcher = JOB_HEADER.matcher(statement);
                if (matcher.find()) {
                    job.setName(matcher.group("name"));
                    job.setResponsePath(matcher.group("path"));
                }
            } else if ("REPORT".equals(keyword)) {
                job.add(parseReport(statement));
            } else if ("EVENT".equals(keyword)) {
                job.add(parseEvent(statement));
            } else if ("GETID".equals(keyword)) {
                job.add(new GetIdSpec(SessionProtocol.unquote(statement.substring("GETID".length()))));
            } else if ("SET".equals(keyword)) {
                String[] parts = statement.split("\\s+", 3);
                if (parts.length == 3) {
                    job.add(new SetSpec(parts[1], SessionProtocol.unquote(parts[2])));
                }
            }
        }
        return job;
    }

    private static ReportSpec parseReport(String statement) {
        Matcher matcher = REPORT_HEADER.matcher(statement);
        if (!matcher.find()) {
            throw new IllegalArgumentException("не разобрана команда REPORT: " + statement);
        }

        String tail = statement.substring(matcher.end());
        List<String> parameters = new ArrayList<String>();

        Matcher params = PARAMETERS.matcher(tail);
        if (params.find()) {
            for (String token : params.group("params").split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) {
                    parameters.add(trimmed);
                }
            }
            tail = tail.substring(0, params.start());
        }

        return ReportSpec.builder(matcher.group("name"), matcher.group("target"))
                .mode(matcher.group("mode"))
                .parameters(parameters)
                .start(clauseOrDefault(tail, "START", "IMMEDIATE"))
                .stop(clauseOrDefault(tail, "STOP", "NEVER"))
                .cyclic(clauseOrDefault(tail, "CYCLIC", "SHOT 1"))
                .session(intClause(tail, "SESSION"))
                .build();
    }

    private static EventSpec parseEvent(String statement) {
        Matcher matcher = EVENT_HEADER.matcher(statement);
        if (!matcher.find()) {
            throw new IllegalArgumentException("не разобрана команда EVENT: " + statement);
        }
        String tail = statement.substring(matcher.end());
        return new EventSpec(
                matcher.group("name"),
                matcher.group("target"),
                matcher.group("type"),
                matcher.group("mode"),
                clauseOrDefault(tail, "START", "IMMEDIATE"),
                clauseOrDefault(tail, "STOP", "NEVER"));
    }

    public static String buildJobResponse(List<JobCommandResult> results) {
        StringBuilder builder = new StringBuilder();
        for (JobCommandResult result : results) {
            LocalDateTime moment = result.getTimestamp() == null
                    ? LocalDateTime.now()
                    : result.getTimestamp();
            String suffix = moment.format(RESPONSE_TIME);
            if (result.isProcessed()) {
                builder.append("COMMAND ").append(result.getIndex())
                        .append(" PROCESSED \"").append(result.getInfo()).append("\" ")
                        .append(suffix).append('\n');
            } else {
                builder.append("COMMAND ").append(result.getIndex())
                        .append(" ERROR ").append(result.getErrorClass())
                        .append(' ').append(result.getErrorCode())
                        .append(" \"").append(result.getInfo()).append("\" ")
                        .append(suffix).append('\n');
            }
        }
        return builder.toString();
    }

    public static List<JobCommandResult> parseJobResponse(String text) {
        List<JobCommandResult> results = new ArrayList<JobCommandResult>();
        Matcher matcher = JOB_RESULT.matcher(text);

        while (matcher.find()) {
            LocalDateTime timestamp = null;
            if (matcher.group("date") != null && matcher.group("time") != null) {
                try {
                    timestamp = LocalDateTime.parse(
                            matcher.group("date") + " " + matcher.group("time"), RESPONSE_TIME);
                } catch (DateTimeParseException ignored) {
                    timestamp = null;
                }
            }

            int index = Integer.parseInt(matcher.group("index"));
            if (matcher.group("info") != null) {
                results.add(JobCommandResult.processed(index, matcher.group("info"), timestamp));
            } else {
                String description = matcher.group("desc") == null ? "" : matcher.group("desc");
                results.add(JobCommandResult.error(
                        index, description, matcher.group("cls"), matcher.group("code"), timestamp));
            }
        }
        return results;
    }

    private static List<String> splitStatements(String text) {
        List<String> statements = new ArrayList<String>();
        for (String part : SessionProtocol.stripComments(text).split(";")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                statements.add(trimmed);
            }
        }
        return statements;
    }

    private static String clauseOrDefault(String text, String keyword, String fallback) {
        String value = clause(text, keyword);
        return value == null ? fallback : value;
    }

    private static String clause(String text, String keyword) {
        StringBuilder others = new StringBuilder();
        for (String word : CLAUSE_KEYWORDS) {
            if (!word.equals(keyword)) {
                if (others.length() > 0) {
                    others.append('|');
                }
                others.append(word);
            }
        }
        Pattern pattern = Pattern.compile(
                "\\b" + keyword + "\\b\\s+(?<value>.+?)(?=\\s*\\b(?:" + others + ")\\b|$)",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group("value").trim() : null;
    }

    private static Integer intClause(String text, String keyword) {
        String value = clause(text, keyword);
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value.split("\\s+")[0]);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
