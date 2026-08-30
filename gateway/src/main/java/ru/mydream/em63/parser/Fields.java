package ru.mydream.em63.parser;

import java.util.ArrayList;
import java.util.List;

/** Разбиение строк файлов данных на поля. */
public final class Fields {

    private Fields() {
    }

    /**
     * Разбить строку по запятым с учётом кавычек и квадратных скобок.
     *
     * <p>Обычный CSV-разбор здесь не подходит: имена массивных параметров содержат
     * запятую внутри индекса ({@code ActTmpBrlZn[1,1]}, {@code SetDescMat[2,1]}), и такие
     * имена машины пишут в заголовок отчёта и в ответ GETID без кавычек.
     */
    public static List<String> split(String line) {
        List<String> fields = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        boolean quoted = false;

        for (int i = 0; i < line.length(); i++) {
            char symbol = line.charAt(i);
            if (symbol == '"') {
                quoted = !quoted;
            } else if (!quoted && symbol == '[') {
                depth++;
            } else if (!quoted && symbol == ']') {
                depth = Math.max(0, depth - 1);
            } else if (!quoted && depth == 0 && symbol == ',') {
                fields.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(symbol);
        }

        fields.add(current.toString());
        return fields;
    }

    /** Разбить строку на поля и обрезать пробелы вокруг каждого. */
    public static List<String> splitTrimmed(String line) {
        List<String> fields = split(line);
        List<String> trimmed = new ArrayList<String>(fields.size());
        for (String field : fields) {
            trimmed.add(field.trim());
        }
        return trimmed;
    }

    /** Снять окружающие кавычки, если они есть. */
    public static String unquote(String value) {
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }
}
