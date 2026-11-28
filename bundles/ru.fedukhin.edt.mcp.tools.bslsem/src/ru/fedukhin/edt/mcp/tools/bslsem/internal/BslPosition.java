package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Координаты EDT отсчитываются с единицы, столбцы измеряются в UTF-16. */
public final class BslPosition {
    private BslPosition() { }

    public static int offset(String text, int line, int column) throws ToolException {
        if (line < 1 || column < 1) throw new ToolException("Строка и столбец должны быть положительными");
        int start = 0;
        for (int current = 1; current < line; current++) {
            while (start < text.length() && !isNewline(text.charAt(start))) start++;
            if (start == text.length()) throw new ToolException("Строка за пределами модуля");
            if (text.charAt(start++) == '\r' && start < text.length() && text.charAt(start) == '\n') start++;
        }
        int end = start;
        while (end < text.length() && !isNewline(text.charAt(end))) end++;
        if (column - 1 > end - start) throw new ToolException("Столбец за пределами строки");
        return start + column - 1;
    }

    private static boolean isNewline(char ch) { return ch == '\r' || ch == '\n'; }
}
