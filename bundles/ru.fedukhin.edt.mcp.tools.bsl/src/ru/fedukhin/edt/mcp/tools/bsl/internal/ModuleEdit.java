package ru.fedukhin.edt.mcp.tools.bsl.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Точечные правки текста BSL-модуля: замена одного метода, вставка рядом с методом, дописывание в
 * конец, замена найденного фрагмента. Все остальные байты модуля остаются как были: переводы строк
 * исходника не пересчитываются, правка вставляет свои строки в переводе строки файла.
 *
 * <p>Границы метода ищутся по тексту после {@link BslMasker}: слово «Процедура» в комментарии или
 * строковом литерале (в том числе многострочном) определением не считается. Неоднозначность (одно
 * имя в нескольких местах, в том числе в ветках препроцессора), объявление на нескольких строках,
 * метод в одну строку, вложенность: отказ {@link ToolException}, текст не меняется.
 *
 * <p>Utility-класс, в Guice не биндится.
 */
public final class ModuleEdit {

    /** Режим записи. */
    public enum Mode {
        /** Весь модуль заменяется переданным текстом. */
        FULL,
        /** Метод {@code method} заменяется на {@code text}. */
        REPLACE_METHOD,
        /** {@code text} вставляется перед методом {@code method} (над его комментарием и аннотациями). */
        INSERT_BEFORE,
        /** {@code text} вставляется после метода {@code method}. */
        INSERT_AFTER,
        /** {@code text} дописывается в конец модуля. */
        APPEND,
        /** Единственное вхождение {@code search} заменяется на {@code text}. */
        SEARCH_REPLACE;

        /** {@code replace_method}, {@code replaceMethod} и {@code REPLACE_METHOD} дают одно значение. */
        public static Mode parse(String value) throws ToolException {
            if (value == null || value.isBlank()) {
                return FULL;
            }
            String normalized = value.trim().replace("-", "_").toUpperCase(Locale.ROOT);
            for (Mode m : values()) {
                if (m.name().equals(normalized) || m.name().replace("_", "").equals(normalized)) {
                    return m;
                }
            }
            throw new ToolException("unknown mode '" + value + "': expected full, replace_method, insert_before, "
                + "insert_after, append or search_replace");
        }

        /** Режим меняет часть модуля и потому требует {@code expectedHash}. */
        public boolean isPoint() {
            return this != FULL;
        }

        /** Имя в схеме инструмента. */
        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Что и как править. {@code text}: новое содержимое; {@code method}/{@code search}: цель правки. */
    public record EditSpec(Mode mode, String method, String text, String search, boolean regex) { }

    /**
     * Границы метода в исходнике. {@code commentStart}: начало блока комментариев над аннотациями (если
     * нет, совпадает с {@code annotationStart}); {@code annotationStart}: начало первой аннотации
     * ({@code &НаКлиенте}) или строки заголовка; {@code headerStart}: слово {@code Процедура} либо
     * {@code Асинх}; {@code end}: конец слова {@code КонецПроцедуры}. Остаток строки после него
     * в границы не входит.
     */
    public record Bounds(int commentStart, int annotationStart, int headerStart, int end) { }

    private static final String ID = "[\\p{L}\\p{N}_]";

    private static final Pattern HEADER = Pattern.compile(
        "(?iU)(?<!" + ID + ")((?:(?:Асинх|Async)[ \\t]+)?(Процедура|Procedure|Функция|Function))[ \\t]+"
      + "([A-Za-zА-ЯЁа-яё_][A-Za-zА-ЯЁа-яё0-9_]*)[ \\t]*\\(");

    private static final Pattern ANY_HEADER = Pattern.compile(
        "(?iU)(?<!" + ID + ")(Процедура|Procedure|Функция|Function)[ \\t]+[A-Za-zА-ЯЁа-яё_]");

    private static final Pattern END = Pattern.compile(
        "(?iU)(?<!" + ID + ")(КонецПроцедуры|EndProcedure|КонецФункции|EndFunction)(?!" + ID + ")");

    private ModuleEdit() {
    }

    // ------------------------------------------------------------------ точка входа

    /** Применяет правку к тексту модуля и возвращает новый текст. */
    public static String apply(String source, EditSpec spec) throws ToolException {
        String text = spec.text() == null ? "" : spec.text();
        String eol = detectEol(source);
        if (eol == null) {
            eol = "\r\n";
        }
        switch (spec.mode()) {
            case FULL:
                return text;
            case REPLACE_METHOD:
                return replaceMethod(source, spec.method(), text, eol);
            case INSERT_BEFORE:
                return insertBefore(source, spec.method(), text, eol);
            case INSERT_AFTER:
                return insertAfter(source, spec.method(), text, eol);
            case APPEND:
                return append(source, text, eol);
            case SEARCH_REPLACE:
                return searchReplace(source, spec, text, eol);
            default:
                throw new ToolException("unsupported mode " + spec.mode());
        }
    }

    // ------------------------------------------------------------------ режимы

    private static String replaceMethod(String source, String method, String text, String eol)
            throws ToolException {
        Bounds b = bounds(source, method);
        String t = trimBreaks(convertEol(text, eol));
        // Начало замены задаёт сама замена: со своим комментарием уходит и старый комментарий с аннотациями, со
        // своей аннотацией - старые аннотации (комментарий остаётся), а голый метод (вывод get_method) меняет
        // только тело с заголовком: директиву компиляции &НаСервере, &Вместо("X") и комментарий не теряет.
        String lead = t.stripLeading();
        int start = lead.startsWith("//") ? b.commentStart()
            : lead.startsWith("&") ? b.annotationStart() : b.headerStart();
        return source.substring(0, start) + t + source.substring(b.end());
    }

    private static String insertBefore(String source, String method, String text, String eol)
            throws ToolException {
        Bounds b = bounds(source, method);
        String t = trimBreaks(convertEol(text, eol));
        if (t.isEmpty()) {
            return source;
        }
        int q = lineStart(source, b.commentStart());
        String head = stripTrailingWhitespace(source.substring(0, q));
        String tail = source.substring(q);
        if (endsLine(head, t)) {
            return source;
        }
        return (head.isEmpty() ? "" : head + eol + eol) + t + eol + eol + tail;
    }

    private static String insertAfter(String source, String method, String text, String eol)
            throws ToolException {
        Bounds b = bounds(source, method);
        String t = trimBreaks(convertEol(text, eol));
        if (t.isEmpty()) {
            return source;
        }
        int p = lineEnd(source, b.end());
        String head = source.substring(0, p);
        String tail = source.substring(p);
        int ws = 0;
        while (ws < tail.length() && Character.isWhitespace(tail.charAt(ws))) {
            ws++;
        }
        boolean allBlank = ws == tail.length();
        int lastBreak = tail.lastIndexOf('\n', ws - 1);
        String rest = allBlank ? "" : tail.substring(lastBreak + 1);
        if (startsLine(rest, t)) {
            return source;
        }
        boolean finalBreak = allBlank && tail.indexOf('\n') >= 0;
        return head + eol + eol + t + (rest.isEmpty() ? (finalBreak ? eol : "") : eol + eol + rest);
    }

    private static String append(String source, String text, String eol) {
        String t = trimBreaks(convertEol(text, eol));
        if (t.isEmpty()) {
            return source;
        }
        String head = stripTrailingWhitespace(source);
        if (endsLine(head, t)) {
            return source;
        }
        boolean finalBreak = source.isEmpty() || source.endsWith("\n") || source.endsWith("\r");
        return (head.isEmpty() ? "" : head + eol + eol) + t + (finalBreak ? eol : "");
    }

    private static String searchReplace(String source, EditSpec spec, String text, String eol)
            throws ToolException {
        String search = spec.search();
        if (search == null || search.isEmpty()) {
            throw new ToolException("search_replace needs a non-empty 'search'");
        }
        int from;
        int to;
        if (spec.regex()) {
            Pattern p;
            try {
                p = Pattern.compile(search);
            } catch (PatternSyntaxException e) {
                throw new ToolException("invalid regex in 'search': " + e.getDescription());
            }
            Matcher m = p.matcher(source);
            if (!m.find()) {
                throw new ToolException("'search' not found in the module; nothing was written");
            }
            if (m.end() == m.start()) {
                throw new ToolException("regex in 'search' matches an empty string; make it match the text to replace. Nothing was written");
            }
            from = m.start();
            to = m.end();
            if (m.find()) {
                throw new ToolException("'search' matches more than once; make it unique (add context) so that "
                    + "exactly one place is changed. Nothing was written");
            }
        } else {
            String needle = convertEol(search, eol);
            from = source.indexOf(needle);
            if (from < 0) {
                throw new ToolException("'search' not found in the module; nothing was written");
            }
            if (source.indexOf(needle, from + 1) >= 0) {
                throw new ToolException("'search' occurs more than once; make it unique (add context) so that "
                    + "exactly one place is changed. Nothing was written");
            }
            to = from + needle.length();
        }
        return source.substring(0, from) + convertEol(text, eol) + source.substring(to);
    }

    // ------------------------------------------------------------------ границы метода

    /** Границы единственного метода с этим именем (регистр не важен). */
    public static Bounds bounds(String source, String method) throws ToolException {
        if (method == null || method.isBlank()) {
            throw new ToolException("'method' is required for this mode");
        }
        String masked = BslMasker.mask(source);
        List<Integer> found = new ArrayList<>();
        Matcher h = HEADER.matcher(masked);
        while (h.find()) {
            if (h.group(3).equalsIgnoreCase(method.trim())) {
                found.add(h.start());
            }
        }
        if (found.isEmpty()) {
            throw new ToolException("method '" + method + "' not found in the module (comments and string "
                + "literals are ignored); nothing was written");
        }
        if (found.size() > 1) {
            throw new ToolException("method '" + method + "' is defined " + found.size() + " times (preprocessor "
                + "branches?): the edit would be ambiguous. Use mode=full or search_replace with a unique context. "
                + "Nothing was written");
        }
        return boundsAt(source, masked, found.get(0), method);
    }

    private static Bounds boundsAt(String source, String masked, int headerStart, String method)
            throws ToolException {
        Matcher h = HEADER.matcher(masked);
        if (!h.find(headerStart)) {
            throw new ToolException("method '" + method + "': declaration lost");
        }
        boolean isFunction = h.group(2).equalsIgnoreCase("Функция") || h.group(2).equalsIgnoreCase("Function");
        int close = masked.indexOf(')', h.end());
        int headerLineEnd = lineEnd(masked, h.end());
        if (close < 0 || close > headerLineEnd) {
            throw new ToolException("method '" + method + "': the declaration spans several lines, its bounds "
                + "cannot be determined reliably. Edit it with mode=full or search_replace. Nothing was written");
        }
        Matcher sameLine = END.matcher(masked.substring(close, headerLineEnd));
        if (sameLine.find()) {
            throw new ToolException("method '" + method + "' is written on one line, its bounds cannot be "
                + "determined reliably. Edit it with mode=full or search_replace. Nothing was written");
        }
        Matcher end = END.matcher(masked);
        if (!end.find(headerLineEnd)) {
            throw new ToolException("method '" + method + "' has no closing keyword; nothing was written");
        }
        Matcher nested = ANY_HEADER.matcher(masked);
        nested.region(headerLineEnd, end.start());
        if (nested.find()) {
            throw new ToolException("method '" + method + "': another declaration starts before its end keyword, "
                + "bounds are ambiguous. Nothing was written");
        }
        boolean endIsFunction = end.group(1).equalsIgnoreCase("КонецФункции")
            || end.group(1).equalsIgnoreCase("EndFunction");
        if (endIsFunction != isFunction) {
            throw new ToolException("method '" + method + "' is closed by '" + end.group(1)
                + "' of another kind; nothing was written");
        }
        int lineStart = lineStart(source, headerStart);
        String prefix = masked.substring(lineStart, headerStart);
        // Аннотация на строке заголовка («&НаКлиенте Процедура П()») - часть блока метода, а не посторонний код.
        boolean codeBefore = !prefix.isBlank() && !prefix.stripLeading().startsWith("&");
        int annotation = codeBefore ? headerStart : lineStart;
        int comment = annotation;
        if (!codeBefore) {
            int cur = lineStart;
            while (cur > 0) {
                int prevStart = lineStart(source, cur - 1);
                String line = source.substring(prevStart, cur);
                String maskedLine = masked.substring(prevStart, cur).trim();
                boolean isComment = line.trim().startsWith("//") && maskedLine.isEmpty();
                boolean isAnnotation = maskedLine.startsWith("&");
                if (!isComment && !isAnnotation) {
                    break;
                }
                if (isAnnotation) {
                    annotation = prevStart;
                }
                comment = prevStart;
                cur = prevStart;
            }
            if (comment > annotation) {
                comment = annotation;
            }
        }
        return new Bounds(comment, annotation, headerStart, end.end());
    }

    /** Имена методов модуля (по тексту после маскирования); для сравнения «до и после» записи. */
    public static List<String> methodNames(String source) {
        List<String> names = new ArrayList<>();
        Matcher h = HEADER.matcher(BslMasker.mask(source));
        while (h.find()) {
            names.add(h.group(3));
        }
        return names;
    }

    // ------------------------------------------------------------------ переводы строк и символы

    /** Преобладающий перевод строки текста: {@code "\r\n"}, {@code "\n"} или {@code null}, если переводов нет. */
    public static String detectEol(String text) {
        int crlf = 0;
        int lf = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                if (i > 0 && text.charAt(i - 1) == '\r') {
                    crlf++;
                } else {
                    lf++;
                }
            }
        }
        if (crlf == 0 && lf == 0) {
            return null;
        }
        return crlf >= lf ? "\r\n" : "\n";
    }

    /** Приводит все переводы строк ({@code \r\n}, {@code \r}, {@code \n}) к одному. */
    public static String convertEol(String text, String eol) {
        if (text.indexOf('\r') < 0 && text.indexOf('\n') < 0) {
            return text;
        }
        return text.replaceAll("\r\n|\r|\n", Matcher.quoteReplacement(eol));
    }

    /** Результат {@link #normalize}. */
    public record Normalized(String text, List<String> notes) { }

    /**
     * Заменяет типографские символы, которые подставляют генераторы текста, на обычные: «ёлочки» и
     * «лапки» (в кавычки {@code "}), неразрывные пробелы (в пробел), тире (в дефис), удаляет
     * невидимые символы нулевой ширины. Строковые литералы и комментарии не трогаются: там эти символы
     * законны. Что заменено, возвращается в {@code notes}.
     */
    public static Normalized normalize(String text) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        String pass1 = rewrite(text, counts, true);
        String pass2 = rewrite(pass1, counts, false);
        List<String> notes = new ArrayList<>();
        counts.forEach((k, v) -> notes.add(v + " x " + k));
        return new Normalized(pass2, notes);
    }

    private static String rewrite(String text, Map<String, Integer> counts, boolean quotes) {
        String masked = BslMasker.mask(text);
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean code = masked.charAt(i) == c;
            String replacement = null;
            String what = null;
            if (code) {
                if (quotes) {
                    if (c == '“' || c == '”' || c == '„' || c == '«' || c == '»') {
                        replacement = "\"";
                        what = "типографская кавычка вне строки заменена на \"";
                    }
                } else if (c == ' ' || c == ' ' || c == ' ') {
                    replacement = " ";
                    what = "неразрывный пробел заменён на пробел";
                } else if (c == '​' || c == '‌' || c == '‍' || c == '⁠'
                        || (c == '﻿' && i > 0)) {
                    replacement = "";
                    what = "невидимый символ нулевой ширины удалён";
                } else if (c == '–' || c == '—' || c == '−') {
                    replacement = "-";
                    what = "длинное тире заменено на дефис";
                }
            }
            if (replacement == null) {
                out.append(c);
            } else {
                out.append(replacement);
                counts.merge(what, 1, Integer::sum);
            }
        }
        return out.toString();
    }

    /**
     * Символы, которым не место в тексте модуля: управляющие (кроме табуляции и переводов строк) и
     * U+FFFD (следы испорченной кодировки). Элемент: {@code "строка:столбец U+XXXX"}, не больше 20.
     */
    public static List<String> invalidCharacters(String text) {
        List<String> found = new ArrayList<>();
        int line = 1;
        int col = 1;
        for (int i = 0; i < text.length() && found.size() < 20; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                line++;
                col = 1;
                continue;
            }
            boolean bad = c == '�'
                || (Character.isISOControl(c) && c != '\t' && c != '\r');
            if (bad) {
                found.add(line + ":" + col + " " + codePoint(c));
            }
            col++;
        }
        return found;
    }

    /** {@code U+00F6}. */
    public static String codePoint(char c) {
        return String.format("U+%04X", (int) c);
    }

    // ------------------------------------------------------------------ различия

    /** Различия в виде unified diff с одним блоком; пусто, если тексты совпадают. */
    public static String diff(String before, String after) {
        if (before.equals(after)) {
            return "";
        }
        String[] a = before.split("\n", -1);
        String[] b = after.split("\n", -1);
        int pre = 0;
        while (pre < a.length && pre < b.length && a[pre].equals(b[pre])) {
            pre++;
        }
        int suf = 0;
        while (suf < a.length - pre && suf < b.length - pre
                && a[a.length - 1 - suf].equals(b[b.length - 1 - suf])) {
            suf++;
        }
        int context = 3;
        int from = Math.max(0, pre - context);
        int afterA = Math.min(a.length, a.length - suf + context);
        int removed = a.length - suf - pre;
        int added = b.length - suf - pre;
        StringBuilder sb = new StringBuilder();
        sb.append("@@ -").append(from + 1).append(',').append(afterA - from)
          .append(" +").append(from + 1).append(',').append(added + (pre - from) + (afterA - (a.length - suf)))
          .append(" @@\n");
        int budget = 400;
        for (int i = from; i < pre; i++) {
            budget = line(sb, ' ', a[i], budget);
        }
        for (int i = pre; i < pre + removed; i++) {
            budget = line(sb, '-', a[i], budget);
        }
        for (int i = pre; i < pre + added; i++) {
            budget = line(sb, '+', b[i], budget);
        }
        for (int i = a.length - suf; i < afterA; i++) {
            budget = line(sb, ' ', a[i], budget);
        }
        if (budget < 0) {
            sb.append("... (diff truncated)\n");
        }
        return sb.toString();
    }

    private static int line(StringBuilder sb, char sign, String text, int budget) {
        if (budget > 0) {
            sb.append(sign).append(text.replace("\r", "")).append('\n');
        }
        return budget - 1;
    }

    // ------------------------------------------------------------------ строки

    /** {@code head} заканчивается блоком {@code t}, начавшимся с начала строки (а не хвостом более длинной строки). */
    private static boolean endsLine(String head, String t) {
        if (!head.endsWith(t)) {
            return false;
        }
        int before = head.length() - t.length() - 1;
        return before < 0 || head.charAt(before) == '\n';
    }

    /** {@code rest} начинается блоком {@code t}, закончившимся концом строки («// Раздел» не равно «// Раздел 2»). */
    private static boolean startsLine(String rest, String t) {
        if (!rest.startsWith(t)) {
            return false;
        }
        return rest.length() == t.length() || rest.charAt(t.length()) == '\n' || rest.charAt(t.length()) == '\r';
    }

    private static String trimBreaks(String text) {
        int s = 0;
        int e = text.length();
        while (s < e && (text.charAt(s) == '\n' || text.charAt(s) == '\r')) {
            s++;
        }
        while (e > s && (text.charAt(e - 1) == '\n' || text.charAt(e - 1) == '\r')) {
            e--;
        }
        return text.substring(s, e);
    }

    private static String stripTrailingWhitespace(String text) {
        int e = text.length();
        while (e > 0 && Character.isWhitespace(text.charAt(e - 1))) {
            e--;
        }
        return text.substring(0, e);
    }

    /** Начало строки, содержащей позицию {@code at}. */
    private static int lineStart(String text, int at) {
        int i = Math.min(at, text.length());
        return i == 0 ? 0 : text.lastIndexOf('\n', i - 1) + 1;
    }

    /** Позиция перевода строки, завершающего строку с позицией {@code at}; длина текста для последней строки. */
    private static int lineEnd(String text, int at) {
        int i = at;
        while (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
            i++;
        }
        return i;
    }
}
