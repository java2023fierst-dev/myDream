package ru.mydream.em63.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Извлечение типизированных значений из разобранного YAML. */
final class Yaml {

    private Yaml() {
    }

    static String string(Map<String, Object> data, String key, String fallback) {
        Object value = data.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    static int integer(Map<String, Object> data, String key, int fallback) {
        Object value = data.get(key);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static long longValue(Map<String, Object> data, String key, long fallback) {
        Object value = data.get(key);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return (long) Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static double decimal(Map<String, Object> data, String key, double fallback) {
        Object value = data.get(key);
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static boolean bool(Map<String, Object> data, String key, boolean fallback) {
        Object value = data.get(key);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value).trim());
    }

    static List<String> strings(Map<String, Object> data, String key, List<String> fallback) {
        Object value = data.get(key);
        if (!(value instanceof List)) {
            return new ArrayList<String>(fallback);
        }
        List<String> result = new ArrayList<String>();
        for (Object item : (List<?>) value) {
            if (item != null) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> data, String key) {
        Object value = data.get(key);
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> maps(Map<String, Object> data, String key) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        Object value = data.get(key);
        if (!(value instanceof List)) {
            return result;
        }
        for (Object item : (List<?>) value) {
            if (item instanceof Map) {
                result.add((Map<String, Object>) item);
            }
        }
        return result;
    }
}
