package ru.fedukhin.edt.mcp.core.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** Добавляет описание параметра, сохраняя ограничения схемы и общие заготовки. */
public final class ToolProperty {
    private ToolProperty() { }

    public static Map<String, Object> described(Map<String, ?> definition, String description) {
        var copy = new LinkedHashMap<String, Object>(definition);
        copy.put("description", description);
        return copy;
    }
}
