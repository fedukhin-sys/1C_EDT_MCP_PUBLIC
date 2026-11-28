package ru.fedukhin.edt.mcp.core.api;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Вставка процедуры BSL в область верхнего уровня с сохранением перевода строк модуля. */
public final class BslMethodInsertion {
    private BslMethodInsertion() { }

    // Разбор областей — построчно, по началу строки. Регистр не важен (как в BSL);
    // UNICODE_CASE — иначе (?i) для кириллицы не работает.
    private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern REGION_OPEN = Pattern.compile(
            "^\\s*#(?:Область|Region)(?:\\s+([\\p{L}\\p{N}_]+))?", CI);
    private static final Pattern REGION_CLOSE = Pattern.compile(
            "^\\s*#(?:КонецОбласти|EndRegion)(?![\\p{L}\\p{N}_])", CI);
    private static final Pattern METHOD_OPEN = Pattern.compile(
            "^\\s*(?:(?:Асинх|Async)\\s+)?(?:Процедура|Функция|Procedure|Function)\\s+[\\p{L}\\p{N}_]", CI);
    private static final Pattern METHOD_CLOSE = Pattern.compile(
            "^\\s*(?:КонецПроцедуры|КонецФункции|EndProcedure|EndFunction)(?![\\p{L}\\p{N}_])", CI);

    /** Перевод строки файла: CRLF или LF — по большинству строк; без строк — CRLF, как принято в 1С. */
    public static String detectEol(String text) {
        int crlf = 0, lf = 0;
        for (int i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', i + 1)) {
            if (i > 0 && text.charAt(i - 1) == '\r') crlf++; else lf++;
        }
        return lf > crlf ? "\n" : "\r\n";
    }

    /**
     * Вставляет текст метода ({@code method} заканчивается на {@code eol}) перед закрывающей
     * директивой выбранной области с пустой строкой до и после; без областей — в конец модуля
     * с пустой строкой перед методом.
     */
    public static String insertMethod(String text, String method, String eol, String region) {
        String blank = eol + eol;
        boolean bom = text.startsWith("\uFEFF");
        if (bom) return "\uFEFF" + insertMethod(text.substring(1), method, eol, region);
        int at = insertionOffset(text, region);
        if (region != null && at < 0) throw new IllegalArgumentException("область BSL не найдена: " + region);
        if (at < 0) {
            StringBuilder sb = new StringBuilder(text);
            if (sb.length() > 0 && !text.endsWith(eol)) sb.append(eol);
            if (sb.length() > 0 && !sb.toString().endsWith(blank)) sb.append(eol);
            return sb.append(method).toString();
        }
        String before = text.substring(0, at);
        StringBuilder sb = new StringBuilder(before);
        if (!before.isEmpty() && !before.endsWith(blank)) sb.append(eol);
        return sb.append(method).append(eol).append(text, at, text.length()).toString();
    }

    /**
     * Начало строки с {@code #КонецОбласти}, перед которой вставлять метод: закрытие области
     * {@code ПрограммныйИнтерфейс}/{@code Public}, иначе первое закрытие области вне тел методов
     * (директивы внутри процедур пропускаются — иначе метод попал бы внутрь чужой процедуры).
     * {@code -1} — подходящих областей нет.
     */
    private static int insertionOffset(String text, String region) {
        Deque<String> open = new ArrayDeque<>();
        boolean inMethod = false;
        int firstClose = -1;
        int n = text.length();
        int lineStart = 0;
        while (lineStart < n) {
            int nl = text.indexOf('\n', lineStart);
            int next = (nl < 0) ? n : nl + 1;
            int lineEnd = (nl < 0) ? n : nl;
            if (lineEnd > lineStart && text.charAt(lineEnd - 1) == '\r') lineEnd--;
            String line = text.substring(lineStart, lineEnd);
            if (inMethod) {
                if (METHOD_CLOSE.matcher(line).find()) inMethod = false;
            } else if (METHOD_OPEN.matcher(line).find()) {
                inMethod = true;
            } else {
                Matcher o = REGION_OPEN.matcher(line);
                if (o.find()) {
                    open.push(o.group(1) == null ? "" : o.group(1));
                } else if (REGION_CLOSE.matcher(line).find() && !open.isEmpty()) {
                    String name = open.pop();
                    if (region != null && region.equalsIgnoreCase(name)) return lineStart;
                    if (firstClose < 0) firstClose = lineStart;
                    if (region == null && isPublicRegion(name)) return lineStart;
                }
            }
            lineStart = next;
        }
        return region == null ? firstClose : -1;
    }

    private static boolean isPublicRegion(String name) {
        return "ПрограммныйИнтерфейс".equalsIgnoreCase(name) || "Public".equalsIgnoreCase(name);
    }
}
