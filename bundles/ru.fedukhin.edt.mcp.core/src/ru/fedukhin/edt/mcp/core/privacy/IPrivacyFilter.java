package ru.fedukhin.edt.mcp.core.privacy;

import java.util.Map;

/** Обезличивает результат инструмента перед отправкой клиенту. */
public interface IPrivacyFilter {
    /** Отдельный проход для общей настройки, без исключений по флагу конкретной ИБ. */
    default ProtectedResult newProtectedResult() {
        return new ProtectedResult();
    }

    /**
     * Возвращает обезличенную копию (или исходный объект, если обезличивание не требуется).
     *
     * @param infobaseKey ключ инфобазы для проверки флага {@code containsRealPersonalData};
     *                    {@code null} → инфобаза неизвестна, fail-closed (обезличиваем всегда).
     *                    Вычисляется инструментом, а не берётся из сырых args.
     */
    Object redact(String toolName, String infobaseKey, Object result);

    /**
     * То же с аргументами вызова: {@code evaluate} классифицирует значение по выражению.
     * Аргументы только усиливают маскирование: флаг базы проверяется по {@code infobaseKey}.
     */
    default Object redact(String toolName, String infobaseKey, Object result, Map<String, Object> args) {
        return redact(toolName, infobaseKey, result);
    }

    /**
     * Обезличивает свободный текст базы вне структуры результата (текст отказа инструмента).
     * По умолчанию текст скрывается целиком: реализация, не знающая флага базы, не вправе его показать.
     */
    default String redactFreeText(String toolName, String infobaseKey, String text) {
        return "[текст базы скрыт]";
    }

    /**
     * Почему инструмент с данными этой базы сейчас нельзя выполнять, или {@code null}, если можно.
     * Проверяется до вызова инструмента: иначе он успел бы отработать, а regex-сеть, которой ключ не нужен,
     * выдала бы данные без псевдонимов.
     */
    default String unavailableReason(String infobaseKey) {
        return null;
    }
}
