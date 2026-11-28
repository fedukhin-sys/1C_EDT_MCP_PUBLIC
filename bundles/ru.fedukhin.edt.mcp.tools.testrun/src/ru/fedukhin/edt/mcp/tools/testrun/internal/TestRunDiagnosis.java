package ru.fedukhin.edt.mcp.tools.testrun.internal;

import java.util.Locale;

/** Причины, которые можно отличить по сообщению платформы или по полному чтению журнала. */
enum TestRunDiagnosis {
    AUTH_FAILED, SAFE_MODE, COMPILE_ERROR, NO_SESSION, MODAL_DIALOG;

    private static final String[] AUTH_MESSAGES = {
        "неверное имя или пароль", "неправильное имя или пароль пользователя", "идентификация пользователя не выполнена",
        "пользователь информационной базы не идентифицирован", "пользователь иб не идентифицирован", "ошибка аутентификации",
        "invalid username or password", "incorrect user name or password", "user authentication failed"
    };
    private static final String[] SAFE_MESSAGES = {
        "запрещен в безопасном режиме", "запрещено в безопасном режиме", "запрещена в безопасном режиме",
        "недоступно в безопасном режиме", "prohibited in safe mode", "not available in safe mode"
    };
    private static final String[] COMPILE_MESSAGES = {
        "ошибка инициализации модуля", "ошибка компиляции", "неопознанный оператор", "module compilation error"
    };

    private static boolean containsAny(String text, String[] messages) {
        for (String message : messages) if (text.contains(message)) return true;
        return false;
    }

    static TestRunDiagnosis from(boolean timedOut, TestRunnerLauncher.FailureProbe probe, String... messages) {
        if (probe != null && probe.authenticationFailed()) return AUTH_FAILED;
        for (String message : messages) {
            if (message == null) continue;
            String text = message.toLowerCase(Locale.ROOT);
            if (containsAny(text, AUTH_MESSAGES)) return AUTH_FAILED;
            if (containsAny(text, SAFE_MESSAGES)
                    || (text.contains("cannot apply the extension") && text.contains("extension is attached in safe mode"))
                    || (text.contains("расширение модуля запрещено") && text.contains("подключено в безопасном режиме"))) return SAFE_MODE;
            if (containsAny(text, COMPILE_MESSAGES)) return COMPILE_ERROR;
        }
        return timedOut && probe != null && Boolean.FALSE.equals(probe.sessionStarted()) ? NO_SESSION : null;
    }
}
