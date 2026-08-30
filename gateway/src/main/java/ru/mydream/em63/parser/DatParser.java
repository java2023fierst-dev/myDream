package ru.mydream.em63.parser;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.mydream.em63.model.ParameterInfo;

/** Прикладной уровень EUROMAP 63: разбор файлов данных .DAT и MACHINE.INI. */
public final class DatParser {

    private DatParser() {
    }

    /** Результат разбора отчёта: имена колонок и строки данных. */
    public static final class Report {
        private final List<String> header;
        private final List<Map<String, Object>> records;

        Report(List<String> header, List<Map<String, Object>> records) {
            this.header = Collections.unmodifiableList(header);
            this.records = Collections.unmodifiableList(records);
        }

        public List<String> getHeader() {
            return header;
        }

        public List<Map<String, Object>> getRecords() {
            return records;
        }

        public boolean isEmpty() {
            return records.isEmpty();
        }
    }

    /**
     * Разобрать файл отчёта: строка заголовка с именами токенов и строки данных.
     *
     * <p>Строки, длина которых не совпадает с заголовком, пропускаются — при обрыве
     * записи файла машиной последняя строка может оказаться неполной.
     */
    public static Report parseReport(String text) {
        List<List<String>> rows = rows(text);
        if (rows.isEmpty()) {
            return new Report(new ArrayList<String>(), new ArrayList<Map<String, Object>>());
        }

        List<String> header = new ArrayList<String>();
        for (String field : rows.get(0)) {
            header.add(Fields.unquote(field));
        }

        List<Map<String, Object>> records = new ArrayList<Map<String, Object>>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            if (row.size() != header.size()) {
                continue;
            }
            Map<String, Object> record = new LinkedHashMap<String, Object>();
            for (int column = 0; column < header.size(); column++) {
                record.put(header.get(column), Values.coerce(row.get(column)));
            }
            records.add(record);
        }
        return new Report(header, records);
    }

    /**
     * Разобрать файл статусного отчёта.
     *
     * <p>Поддерживаются оба встречающихся формата: пары «токен значение»
     * (например, {@code ActStsMach 0A001}) и CSV с заголовком — в последнем
     * случае берётся последняя строка как текущее состояние.
     */
    public static Map<String, Object> parseStatus(String text) {
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return values;
        }

        String firstLine = trimmed.split("\\R", 2)[0];
        if (firstLine.indexOf(',') >= 0) {
            Report report = parseReport(text);
            if (!report.isEmpty()) {
                return new LinkedHashMap<String, Object>(
                        report.getRecords().get(report.getRecords().size() - 1));
            }
            for (String name : report.getHeader()) {
                values.put(name, null);
            }
            return values;
        }

        for (String line : trimmed.split("\\R")) {
            String[] parts = line.trim().split("\\s+", 2);
            if (parts.length == 2) {
                values.put(parts[0].trim(), Values.coerce(parts[1]));
            }
        }
        return values;
    }

    /** Одно событие журнала аварий. */
    public static final class Event {
        private final Integer index;
        private final LocalDateTime machineTime;
        private final Integer cycleCount;
        private final boolean active;
        private final String code;
        private final String text;

        Event(Integer index, LocalDateTime machineTime, Integer cycleCount,
              boolean active, String code, String text) {
            this.index = index;
            this.machineTime = machineTime;
            this.cycleCount = cycleCount;
            this.active = active;
            this.code = code;
            this.text = text;
        }

        public Integer getIndex() {
            return index;
        }

        public LocalDateTime getMachineTime() {
            return machineTime;
        }

        public Integer getCycleCount() {
            return cycleCount;
        }

        public boolean isActive() {
            return active;
        }

        public String getCode() {
            return code;
        }

        public String getText() {
            return text;
        }
    }

    /**
     * Разобрать журнал аварий.
     *
     * <p>Формат строки по стандарту:
     * {@code номер, дата, время, счётчик цикла, состояние, код, "текст"},
     * где состояние 1 — авария возникла, 0 — снята.
     */
    public static List<Event> parseEvents(String text) {
        List<Event> events = new ArrayList<Event>();
        for (List<String> row : rows(text)) {
            if (row.size() < 7) {
                continue;
            }
            events.add(new Event(
                    Values.asInteger(Values.coerce(row.get(0))),
                    Timestamps.parse(row.get(1), row.get(2)),
                    Values.asInteger(Values.coerce(row.get(3))),
                    "1".equals(Fields.unquote(row.get(4))),
                    Fields.unquote(row.get(5)),
                    Fields.unquote(row.get(6))));
        }
        return events;
    }

    /**
     * Разобрать ответ на GETID — паспорт доступных параметров машины.
     *
     * <p>Формат записи: {@code имя, тип, целых разрядов, дробных разрядов, запись,
     * "ед.", "описание"}. По стандарту записи разделяются символом {@code ;}, но
     * многие реализации пишут по одной записи на строку — поддерживаются оба варианта.
     */
    public static Map<String, ParameterInfo> parseGetId(String text) {
        String body = text.indexOf(';') >= 0 ? text.replace(';', '\n') : text;
        Map<String, ParameterInfo> parameters = new LinkedHashMap<String, ParameterInfo>();

        for (List<String> row : rows(body)) {
            if (row.size() < 7) {
                continue;
            }
            String name = Fields.unquote(row.get(0));
            if (name.isEmpty()) {
                continue;
            }
            String type = Fields.unquote(row.get(1)).toUpperCase();
            parameters.put(name, new ParameterInfo(
                    name,
                    type.isEmpty() ? "A" : type,
                    Values.asInt(row.get(2)),
                    Values.asInt(row.get(3)),
                    Values.asInt(row.get(4)) == 1,
                    Fields.unquote(row.get(5)),
                    Fields.unquote(row.get(6))));
        }
        return parameters;
    }

    /** Разобрать MACHINE.INI: список машин, их каталоги сессий и MaxSessions. */
    public static Map<String, Map<String, String>> parseMachineIni(String text) {
        Map<String, Map<String, String>> machines = new LinkedHashMap<String, Map<String, String>>();
        String section = null;

        for (String rawLine : text.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1);
                if (!"MACHINES".equalsIgnoreCase(section)) {
                    ensureSection(machines, section);
                }
                continue;
            }

            int separator = line.indexOf('=');
            if (separator < 0 || section == null) {
                continue;
            }
            String key = line.substring(0, separator).trim();
            String value = line.substring(separator + 1).trim();

            if ("MACHINES".equalsIgnoreCase(section)) {
                ensureSection(machines, value);
            } else {
                ensureSection(machines, section).put(key.toUpperCase(), value);
            }
        }
        return machines;
    }

    private static Map<String, String> ensureSection(Map<String, Map<String, String>> machines,
                                                     String name) {
        Map<String, String> entry = machines.get(name);
        if (entry == null) {
            entry = new LinkedHashMap<String, String>();
            machines.put(name, entry);
        }
        return entry;
    }

    private static List<List<String>> rows(String text) {
        List<List<String>> rows = new ArrayList<List<String>>();
        for (String line : text.split("\\R")) {
            if (line.trim().isEmpty()) {
                continue;
            }
            rows.add(Fields.splitTrimmed(line));
        }
        return rows;
    }
}
