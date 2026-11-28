package ru.fedukhin.edt.mcp.core.internal.protocol;

/** Ограничение размера текста, который клиент получит после обезличивания. */
final class OutputGuard {
    private static final int LIMIT = 256_000;

    private OutputGuard() { }

    static String refusal(String tool, String text) {
        if (text == null || text.length() <= LIMIT || text.codePointCount(0, text.length()) <= LIMIT) return null;
        String hint = switch (tool) {
            case "read_module" -> "Укажите startLine и endLine.";
            case "list_project_files" -> "Укажите glob или уменьшите limit и продолжите с offset.";
            case "list_md_objects" -> "Укажите kind, textFilter или меньший limit и offset.";
            case "get_form" -> "Укажите section=items, attributes или commands и меньший limit.";
            case "search_code" -> "Уменьшите limit или используйте mode=count.";
            default -> "Уточните параметры выборки. Для операции записи проверьте её результат перед повтором.";
        };
        return "Ответ " + tool + " превышает предел " + LIMIT + " символов. " + hint;
    }
}
