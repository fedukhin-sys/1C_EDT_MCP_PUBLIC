package ru.fedukhin.edt.mcp.tools.testrun.internal;

import java.util.List;

/**
 * Итог прогона.
 *
 * @param warning что в прогоне пошло не так, хотя результат получен (например, клиент 1С
 *                не закрылся сам и завершён принудительно), или {@code null}; только текст плагина
 * @param foreignErrors тексты ошибок других сеансов базы из журнала регистрации или {@code null}.
 *                Отдельно от {@code warning}, потому что это свободный текст базы: слой
 *                обезличивания скрывает его целиком, а свой текст предупреждения оставляет
 */
public record TestRunResult(int passed, int failed, long durationMs, List<TestResult> tests, String warning,
                            String foreignErrors) {

    public TestRunResult(int passed, int failed, long durationMs, List<TestResult> tests, String warning) {
        this(passed, failed, durationMs, tests, warning, null);
    }

    public TestRunResult(int passed, int failed, long durationMs, List<TestResult> tests) {
        this(passed, failed, durationMs, tests, null, null);
    }

    public TestRunResult withWarning(String text) {
        return new TestRunResult(passed, failed, durationMs, tests, text, foreignErrors);
    }

    public TestRunResult withForeignErrors(String text) {
        return new TestRunResult(passed, failed, durationMs, tests, warning, text);
    }
}
