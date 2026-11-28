package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.util.Locale;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Режим {@code deploy_project}: {@code INCREMENTAL} — {@code updateInfobase} (дельта проекта в базу),
 * {@code FULL} — {@code reloadInfobase} (полная загрузка конфигурации/расширения в базу).
 */
public enum DeployMode {
    INCREMENTAL, FULL;

    /** Разбор параметра {@code mode}; пустое значение — {@code INCREMENTAL}. */
    public static DeployMode parse(Object raw) throws ToolException {
        if (raw == null) return INCREMENTAL;
        String s = raw.toString().trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.equals("incremental")) return INCREMENTAL;
        if (s.equals("full")) return FULL;
        throw new ToolException("mode must be 'incremental' or 'full', got '" + raw + "'");
    }

    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }
}
