package ru.mydream.em63.parser;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** Разбор пар полей «дата, время» из файлов EUROMAP 63. */
public final class Timestamps {

    private static final DateTimeFormatter[] FORMATS = {
            DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss.SSS"),
            DateTimeFormatter.ofPattern("yyyyMMdd HHmmss")
    };

    private Timestamps() {
    }

    /**
     * Разобрать дату и время из полей отчёта.
     *
     * <p>Штатный формат даты — YYYYMMDD. В реальных файлах встречаются варианты с
     * разделителями и с лишней цифрой, поэтому разбор сделан устойчивым:
     * непарсируемое значение даёт {@code null}, а не исключение, — иначе одна
     * битая строка отчёта останавливала бы весь сбор данных.
     */
    public static LocalDateTime parse(String dateField, String timeField) {
        if (dateField == null || timeField == null) {
            return null;
        }
        String date = Fields.unquote(dateField).replaceAll("\\D", "");
        String time = Fields.unquote(timeField);

        if (date.length() == 9 && date.startsWith("19")) {
            date = date.substring(0, 4) + date.substring(5);
        }
        if (date.length() != 8) {
            return null;
        }

        for (DateTimeFormatter format : FORMATS) {
            try {
                return LocalDateTime.parse(date + " " + time, format);
            } catch (DateTimeParseException ignored) {
                // пробуем следующий формат
            }
        }
        return null;
    }
}
