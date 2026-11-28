package ru.fedukhin.edt.mcp.tools.debug.internal;

/**
 * Итог {@code set_breakpoint}: точка и признак, создана ли она заново ({@code created}) или уже стояла на
 * этой строке и обновлена ({@code updated}). Две точки на одной строке модуль не даёт: останов дублировался бы.
 */
public record BreakpointSetResult(BreakpointInfo info, boolean created) {

    /** Значение поля {@code result} ответа инструмента. */
    public String status() {
        return created ? "created" : "updated";
    }
}
