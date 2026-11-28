package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Locale;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Распознаёт сбой обращения к BM, который значит «модель проекта ещё не поднята»: EDT отвечает на него
 * NPE ({@code this.platform} равно {@code null}) или {@code The namespace 'X' is inactive}. Такой сбой
 * становится понятным отказом, а не исключением с записью ERROR в журнал.
 */
public final class BmReadiness {

    private BmReadiness() { }

    /**
     * Отмена, неверный аргумент и прочие настоящие ошибки отказом не становятся: их маскировка выдала бы дефект
     * за «подождите». Чужое пространство имён внутри транзакции ({@code belongs to namespace}) — тоже дефект.
     *
     * @param taskStarted задача успела получить транзакцию: тогда NPE — дефект задачи, его не маскируем;
     *     неактивное пространство имён может прийти и изнутри транзакции
     * @return отказ либо {@code null}, если сбой не про готовность модели
     */
    public static ToolException refusal(String project, RuntimeException failure, boolean taskStarted) {
        boolean notReady = mentionsInactiveNamespace(failure)
            || !taskStarted && (failure instanceof NullPointerException || mentionsNamespace(failure));
        if (!notReady) {
            return null;
        }
        return new ToolException("проект '" + project + "' ещё не готов: модель BM не активна ("
            + EdtErrorChain.rootMessage(failure) + "). Дождитесь загрузки проекта (wait_project) и повторите",
            failure);
    }

    private static boolean mentionsInactiveNamespace(Throwable failure) {
        return mentions(failure, "is inactive");
    }

    private static boolean mentionsNamespace(Throwable failure) {
        return mentions(failure, "namespace");
    }

    private static boolean mentions(Throwable failure, String text) {
        for (String message : EdtErrorChain.messages(failure)) {
            if (message.toLowerCase(Locale.ROOT).contains(text)) {
                return true;
            }
        }
        return false;
    }
}
