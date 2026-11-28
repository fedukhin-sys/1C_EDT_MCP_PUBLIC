package ru.fedukhin.edt.mcp.core.api;

import java.util.function.UnaryOperator;

/**
 * Отказ инструмента, в текст которого вложен свободный текст из базы (комментарий журнала
 * регистрации, вывод 1cv8). Текст базы хранится отдельно от текста плагина, и
 * {@code ToolSpecAdapter} обезличивает через фильтр только его, не задевая подсказку вокруг.
 *
 * <p>{@link #getMessage()} отдаёт полный текст: он нужен внутри процесса (журнал EDT, тесты),
 * клиенту уходит только {@link #render(UnaryOperator)}.
 */
public final class InfobaseTextToolException extends ToolException {
    private static final long serialVersionUID = 1L;

    private final String[] parts;
    private final Enum<?> diagnosis;

    /** @param parts чередуются: нечётные по счёту (1, 3, ...) — текст плагина, чётные — текст базы; {@code null} даёт пустой кусок */
    public InfobaseTextToolException(String... parts) {
        this(null, parts);
    }

    private InfobaseTextToolException(Enum<?> diagnosis, String[] parts) {
        super(join(parts));
        this.diagnosis = diagnosis;
        this.parts = parts.clone();
    }

    public String diagnosis() { return diagnosis == null ? null : diagnosis.name().toLowerCase(java.util.Locale.ROOT); }

    /** Код выбирает плагин. Свободный текст из ИБ по-прежнему проходит через render. */
    public InfobaseTextToolException withDiagnosis(Enum<?> reason) {
        return reason == null ? this : new InfobaseTextToolException(reason, parts);
    }

    /** Текст, в котором каждый кусок из базы прошёл через {@code maskInfobaseText}. */
    public String render(UnaryOperator<String> maskInfobaseText) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null || parts[i].isEmpty()) continue;
            out.append(i % 2 == 0 ? parts[i] : maskInfobaseText.apply(parts[i]));
        }
        return out.toString();
    }

    /** Добавляет диагностический текст плагина, сохраняя границы фрагментов данных ИБ. */
    public InfobaseTextToolException withPrefix(String prefix) {
        if (parts.length == 0) return new InfobaseTextToolException(diagnosis, new String[] { prefix });
        var copy = parts.clone();
        copy[0] = prefix + (copy[0] == null ? "" : copy[0]);
        return new InfobaseTextToolException(diagnosis, copy);
    }

    private static String join(String[] parts) {
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (p != null) out.append(p);
        }
        return out.toString();
    }
}
