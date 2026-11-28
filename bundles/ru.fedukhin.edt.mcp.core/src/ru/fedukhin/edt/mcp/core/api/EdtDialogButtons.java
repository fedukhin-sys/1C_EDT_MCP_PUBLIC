package ru.fedukhin.edt.mcp.core.api;

import java.util.Locale;
import java.util.Set;

/** Ответы разрешены только для известных классов окон и конкретных кнопок. */
public final class EdtDialogButtons {
    private EdtDialogButtons() {}

    private static final String QUESTION = "com._1c.g5.v8.dt.internal.platform.services.ui.infobases.sync.InfobaseSynchonizationQuestionDialog";
    private static final String MERGE = "com._1c.g5.v8.dt.platform.services.ui.infobases.sync.InfobaseUpdateConflictDialog";
    private static final String ACCESS = "com._1c.g5.v8.dt.platform.services.ui.infobases.InfobaseAccessSettingsDialog";
    private static final String CLOUD_LOGIN = "com.e1c.g5.dt.cloud.auth.p2.ui.internal.LoginDialog";

    public static boolean allowed(String windowClass, String title, String button, boolean allowUpdateAndLaunch) {
        String label = button.replace("&", "").strip().toLowerCase(Locale.ROOT);
        boolean cancel = Set.of("отмена", "отменить", "cancel").contains(label);
        if (QUESTION.equals(windowClass)) {
            return cancel || Set.of("повторить", "retry", "обновить динамически", "update dynamically").contains(label);
        }
        if (ACCESS.equals(windowClass)) return cancel || Set.of("ок", "ok").contains(label);
        if (CLOUD_LOGIN.equals(windowClass) || MERGE.equals(windowClass)) return cancel;
        if (!"org.eclipse.jface.dialogs.MessageDialog".equals(windowClass)
                || !Set.of("Обновление приложения", "Application update").contains(title)) return false;
        return cancel || Set.of("запустить без обновления", "launch without updating", "launch without update", "run without update").contains(label)
            || (allowUpdateAndLaunch && Set.of("обновить и запустить", "update and launch", "update then run").contains(label));
    }
}
