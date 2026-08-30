package ru.mydream.em63.protocol;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.mydream.em63.model.SessionResponse;

/**
 * Сессионный уровень EUROMAP 63.
 *
 * <p>Обмен идёт файлами SESSnnnn.REQ (запрос) и SESSnnnn.RSP (ответ) в каталоге
 * сессий машины. Номер nnnn выбирается из пула 0000…MaxSessions-1.
 */
public final class SessionProtocol {

    public static final Pattern SESSION_FILENAME =
            Pattern.compile("^SESS(\\d{4})\\.(REQ|RSP)$", Pattern.CASE_INSENSITIVE);

    private static final Pattern COMMENT = Pattern.compile("//[^\\n]*");

    private static final Pattern PROCESSED = Pattern.compile(
            "(?<id>\\S+)\\s+PROCESSED\\s*(?<info>[^;]*);", Pattern.CASE_INSENSITIVE);

    private static final Pattern ERROR = Pattern.compile(
            "(?<id>\\S+)\\s+ERROR\\s+(?<cls>\\d{2})\\s+(?<code>\\d{8})\\s+\"(?<desc>[^\"]*)\"\\s*;",
            Pattern.CASE_INSENSITIVE);

    private static final DateTimeFormatter MACHINE_TIME =
            DateTimeFormatter.ofPattern("HHmmssyyyyMMdd");

    private SessionProtocol() {
    }

    /** Удалить комментарии `//` — они допустимы в файлах обмена. */
    public static String stripComments(String text) {
        return COMMENT.matcher(text).replaceAll("");
    }

    /** Имя файла сессии: SESS0000.REQ … SESS9999.RSP. */
    public static String sessionFilename(int number, String extension) {
        if (number < 0 || number > 9999) {
            throw new IllegalArgumentException("номер сессии вне диапазона 0000..9999: " + number);
        }
        return String.format("SESS%04d.%s", Integer.valueOf(number), extension.toUpperCase());
    }

    public static String sessionFilename(int number) {
        return sessionFilename(number, "REQ");
    }

    /** Значение для `SET SetTimMach` — формат HHMMSSYYYYMMDD. */
    public static String formatMachineTime(LocalDateTime moment) {
        return moment.format(MACHINE_TIME);
    }

    public static String buildRequest(List<SessionCommand> commands) {
        if (commands == null || commands.isEmpty()) {
            throw new IllegalArgumentException("файл-запрос сессии не может быть пустым");
        }
        StringBuilder builder = new StringBuilder();
        for (SessionCommand command : commands) {
            builder.append(command.render()).append('\n');
        }
        return builder.toString();
    }

    /** Разбор файла-запроса (нужен симулятору машины). */
    public static List<SessionCommand> parseRequest(String text) {
        List<SessionCommand> commands = new ArrayList<SessionCommand>();
        for (String statement : stripComments(text).split(";")) {
            String trimmed = statement.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split("\\s+", 3);
            if (parts.length < 2) {
                continue;
            }
            String argument = null;
            if (parts.length > 2) {
                String candidate = unquote(parts[2].trim());
                argument = candidate.isEmpty() ? null : candidate;
            }
            commands.add(new SessionCommand(parts[0], parts[1].toUpperCase(), argument));
        }
        return commands;
    }

    public static String buildResponse(List<SessionResponse> responses) {
        StringBuilder builder = new StringBuilder();
        for (SessionResponse response : responses) {
            if (response.isProcessed()) {
                String info = response.getInfo().isEmpty() ? "" : " " + response.getInfo();
                builder.append(response.getIdentifier()).append(" PROCESSED").append(info).append(" ;\n");
            } else {
                builder.append(response.getIdentifier())
                        .append(" ERROR ").append(response.getErrorClass())
                        .append(' ').append(response.getErrorCode())
                        .append(" \"").append(response.getDescription()).append("\" ;\n");
            }
        }
        return builder.toString();
    }

    /**
     * Разбор файла-ответа сессии.
     *
     * <p>Ответы возвращаются в порядке их следования в файле. Шаблон успешного
     * ответа частично совпадает с шаблоном ошибки, поэтому сначала находятся
     * ошибки, а пересекающиеся с ними совпадения отбрасываются.
     */
    public static List<SessionResponse> parseResponse(String text) {
        String cleaned = stripComments(text);
        List<int[]> errorSpans = new ArrayList<int[]>();
        List<Positioned> found = new ArrayList<Positioned>();

        Matcher errors = ERROR.matcher(cleaned);
        while (errors.find()) {
            errorSpans.add(new int[]{errors.start(), errors.end()});
            found.add(new Positioned(errors.start(), SessionResponse.error(
                    errors.group("id"), errors.group("cls"), errors.group("code"), errors.group("desc"))));
        }

        Matcher processed = PROCESSED.matcher(cleaned);
        while (processed.find()) {
            if (overlaps(errorSpans, processed.start())) {
                continue;
            }
            found.add(new Positioned(processed.start(), SessionResponse.processed(
                    processed.group("id"), processed.group("info").trim())));
        }

        found.sort((left, right) -> Integer.compare(left.position, right.position));

        List<SessionResponse> result = new ArrayList<SessionResponse>(found.size());
        for (Positioned entry : found) {
            result.add(entry.response);
        }
        return result;
    }

    private static boolean overlaps(List<int[]> spans, int position) {
        for (int[] span : spans) {
            if (position >= span[0] && position < span[1]) {
                return true;
            }
        }
        return false;
    }

    static String unquote(String value) {
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static final class Positioned {
        private final int position;
        private final SessionResponse response;

        private Positioned(int position, SessionResponse response) {
            this.position = position;
            this.response = response;
        }
    }
}
