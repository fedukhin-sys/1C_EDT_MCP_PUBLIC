package ru.fedukhin.edt.mcp.core.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Смещение от нуля. Метаданные страницы относятся ко всей отфильтрованной коллекции. */
public record Paging(int offset, int limit) {
    public static Paging of(Map<String, Object> args, int defaultLimit, int maxLimit) throws ToolException {
        int offset = integer(args, "offset", 0, 0);
        int limit = integer(args, "limit", defaultLimit, 1);
        return new Paging(offset, Math.min(limit, maxLimit));
    }

    public static int integer(Map<String, Object> args, String key, int fallback, int minimum) throws ToolException {
        if (!args.containsKey(key)) return fallback;
        Object raw = args.get(key);
        if (raw instanceof Number number) {
            try {
                int value = new java.math.BigDecimal(number.toString()).intValueExact();
                if (value >= minimum) return value;
            } catch (NumberFormatException | ArithmeticException invalid) {
                throw new ToolException(key + " должен быть целым числом в диапазоне int", invalid);
            }
        }
        throw new ToolException(key + " должен быть целым числом от " + minimum);
    }

    public static void addSchema(Map<String, Object> properties) {
        properties.put("offset", Map.of("type", "integer", "minimum", 0, "description", "Zero-based position in the filtered list"));
        properties.put("limit", Map.of("type", "integer", "minimum", 1, "description", "Maximum rows per page (up to 1000)"));
    }

    public Map<String, Object> page(String key, List<?> rows) {
        int start = Math.min(offset, rows.size());
        int end = start + Math.min(limit, rows.size() - start);
        var result = new LinkedHashMap<String, Object>();
        result.put(key, rows.subList(start, end));
        result.put("total", rows.size());
        result.put("nextOffset", end < rows.size() ? end : null);
        return result;
    }
}
