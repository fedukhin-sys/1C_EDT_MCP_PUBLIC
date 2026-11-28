package ru.fedukhin.edt.mcp.tools.infobase.internal;

import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/**
 * Потерянная связь проекта с базой (T104).
 *
 * <p>Связь проекта с базой живёт в метаданных workspace и пропадает при жёстком завершении EDT
 * ({@code Stop-Process}, kill, падение). Без неё EDT не держит соединение синхронизации, и
 * {@code update_project_from_infobase} падает внутренним исключением
 * {@code IllegalStateException: Connection is not registered for infobase …}. Лечится
 * {@code associate_infobase}; этот класс превращает исключение в отказ с лекарством.
 *
 * <p>Распознаётся только это исключение по тексту: любой другой {@code IllegalStateException}
 * остаётся как есть, иначе чужая ошибка лечилась бы не тем лекарством.
 *
 * <p>Utility-класс, в Guice не биндится.
 */
public final class AssociationLost {

    /** Начало текста исключения EDT. */
    static final String EDT_MESSAGE = "Connection is not registered";

    /** Глубина обхода цепочки причин: защита от циклов. */
    private static final int MAX_CAUSE_DEPTH = 10;

    private AssociationLost() {
    }

    /** Исключение EDT «Connection is not registered…» в цепочке причин или {@code null}. */
    public static IllegalStateException find(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof IllegalStateException state && state.getMessage() != null
                    && state.getMessage().contains(EDT_MESSAGE)) {
                return state;
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * Отказ с подсказкой. Подлинный текст исключения EDT сохранён в причине и в тексте отказа
     * (через {@link McpJobs#describe}, с маскированием секретов); если вызывающий инструмент помечен
     * {@code returnsInfobaseData}, текст ошибки дополнительно обезличивает {@code ToolSpecAdapter}.
     */
    public static ToolException refusal(String projectName, IllegalStateException cause, boolean retryable) {
        // После загрузки .dt/.cfe «повторите вызов» вредит: следом идёт указание AfterLoad (не вызывать
        // deploy_project, забрать базу с discardProjectChanges), поэтому здесь только лечение связи.
        String next = retryable ? "Выполните associate_infobase для проекта конфигурации и повторите вызов. "
            : "Выполните associate_infobase для проекта конфигурации. ";
        return new ToolException("проект '" + projectName + "' потерял связь с информационной базой в EDT "
            + "(связь хранится в метаданных workspace и пропадает, если EDT завершён жёстко): обновить проект из "
            + "базы нельзя. " + next + "Исходная ошибка EDT: " + McpJobs.describe(cause), cause);
    }
}
