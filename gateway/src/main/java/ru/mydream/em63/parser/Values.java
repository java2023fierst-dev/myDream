package ru.mydream.em63.parser;

import java.util.regex.Pattern;

/** Приведение текстовых полей файлов данных к типам Java. */
public final class Values {

    private static final Pattern NUMERIC =
            Pattern.compile("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$");

    private Values() {
    }

    /**
     * Привести текстовое поле файла .DAT к числу, строке или {@code null}.
     *
     * <p>Целые значения возвращаются как {@link Long}, дробные — как {@link Double}:
     * счётчик отливок не должен превращаться в число с плавающей точкой, иначе
     * при больших значениях теряется точность сравнения.
     */
    public static Object coerce(String raw) {
        if (raw == null) {
            return null;
        }
        String text = Fields.unquote(raw);
        if (text.isEmpty()) {
            return null;
        }
        if (NUMERIC.matcher(text).matches()) {
            if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) {
                try {
                    return Long.valueOf(text);
                } catch (NumberFormatException ignored) {
                    return Double.valueOf(text);
                }
            }
            return Double.valueOf(text);
        }
        return text;
    }

    /** Прочитать целое значение поля, вернув 0 при нечисловом содержимом. */
    public static int asInt(String raw) {
        try {
            return (int) Double.parseDouble(Fields.unquote(raw));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /** Привести значение к {@link Integer}, если это число. */
    public static Integer asInteger(Object value) {
        return value instanceof Number ? Integer.valueOf(((Number) value).intValue()) : null;
    }
}
