package ru.fedukhin.edt.mcp.core.privacy;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Фрагменты исходников, возвращаемые для чтения, поиска, отладки и предварительного просмотра. */
final class SourceText {
    // Обрабатываем строку и комментарий в одном проходе, чтобы не принять // внутри строки за комментарий.
    // Вертикальная черта начинает продолжение литерала, в том числе в строке diff.
    private static final Pattern FRAGMENT = Pattern.compile(
        "(?m)//([^\\r\\n]*+)|(?:\"|^[+ -]?\\h*+\\|)((?:[^\"\\r\\n]++|\"\")*+)\"?");
    private static final Pattern REVISION = Pattern.compile("\\h*+\\d++\\h*+");

    private SourceText() { }

    static boolean applies(String tool, String key) {
        return switch (tool) {
            case "read_module" -> "content".equals(key);
            case "write_module" -> "diff".equals(key) || "content".equals(key);
            case "get_method", "search_code" -> "text".equals(key);
            case "set_breakpoint", "list_breakpoints" -> "condition".equals(key);
            default -> false;
        };
    }

    /** Сохраняем операторы BSL, разрывы строк и удвоенные кавычки вокруг вложенных значений. */
    static String mask(String source) {
        Matcher m = FRAGMENT.matcher(source);
        StringBuilder out = null;
        int from = 0;
        while (m.find()) {
            boolean comment = m.start(1) >= 0;
            int group = comment ? 1 : 2;
            String body = m.group(group);
            // Одиночный номер изменения в комментарии модуля не имеет признаков реквизита.
            if (comment && REVISION.matcher(body).matches()) continue;
            String text = comment ? body : body.replace("\"\"", "\"");
            String masked = PersonalText.mask(text);
            if (masked.equals(text)) continue;
            if (out == null) out = new StringBuilder(source.length());
            out.append(source, from, m.start(group)).append(comment ? masked : masked.replace("\"", "\"\""));
            from = m.end(group);
        }
        return out == null ? source : out.append(source, from, source.length()).toString();
    }
}
