package ru.fedukhin.edt.mcp.core.api;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Предупреждения текущего вызова инструмента, которые надо донести до клиента из глубины кода:
 * метод редактора метаданных возвращает {@code void}, а ответ собирает инструмент.
 *
 * <p>Вызов открывает и закрывает {@code ToolSpecAdapter}: собранное попадает в поле {@code warning}
 * ответа; ответ не {@code Map} адаптер оборачивает в {@code {result, warning}}. Вне вызова (юнит-тест,
 * код без адаптера) {@link #add} ничего не делает.
 *
 * <p><b>Вызывать {@link #add} только с потока вызова инструмента.</b> С чужого потока (задача BM, job,
 * пул) предупреждение молча потеряется: такой код обязан вернуть его сам и добавить здесь.
 */
public final class ToolWarnings {

    private static final ThreadLocal<Set<String>> CURRENT = new ThreadLocal<>();

    private ToolWarnings() { }

    /** Открывает сбор для вызова инструмента. */
    public static void begin() {
        CURRENT.set(new LinkedHashSet<>());
    }

    /** Добавляет предупреждение; одинаковые тексты схлопываются, вне вызова пропускается. */
    public static void add(String warning) {
        Set<String> current = CURRENT.get();
        if (current != null && warning != null) {
            current.add(warning);
        }
    }

    /** Закрывает сбор и отдаёт накопленное в порядке появления. */
    public static List<String> end() {
        Set<String> current = CURRENT.get();
        CURRENT.remove();
        return current == null ? List.of() : new ArrayList<>(current);
    }
}
