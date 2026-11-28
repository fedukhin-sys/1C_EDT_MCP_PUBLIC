package ru.fedukhin.edt.mcp.tests.tools.jobs;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.EdtDialogButtons;

public class EdtDialogButtonsTest {
    private static final String MESSAGE = "org.eclipse.jface.dialogs.MessageDialog";
    private static final String UPDATE = "Обновление приложения";
    private static final String CLOUD = "com.e1c.g5.dt.cloud.auth.p2.ui.internal.LoginDialog";

    @Test public void updateNeedsExactWindowAndExplicitPermission() {
        assertFalse(EdtDialogButtons.allowed(MESSAGE, UPDATE, "Обновить и запустить", false));
        assertTrue(EdtDialogButtons.allowed(MESSAGE, UPDATE, "Обновить и запустить", true));
        assertFalse(EdtDialogButtons.allowed("другое окно", UPDATE, "Обновить и запустить", true));
        assertFalse(EdtDialogButtons.allowed(MESSAGE, "Удаление", "Обновить и запустить", true));
        assertFalse(EdtDialogButtons.allowed(MESSAGE, UPDATE, "Import", true));
        assertTrue(EdtDialogButtons.allowed(MESSAGE, "Application update", "Run without update", false));
        assertFalse(EdtDialogButtons.allowed(MESSAGE, "Application update", "Update then run", false));
        assertTrue(EdtDialogButtons.allowed(MESSAGE, "Application update", "Update then run", true));
        assertTrue(EdtDialogButtons.allowed(MESSAGE, UPDATE, "Отменить", false));
        assertTrue(EdtDialogButtons.allowed(MESSAGE, UPDATE, "Запустить без обновления", false));
    }

    @Test public void mergeConflictCanBeDismissedWithoutChangingSourceOrInfobase() {
        String type = "com._1c.g5.v8.dt.platform.services.ui.infobases.sync.InfobaseUpdateConflictDialog";
        String title = "Изменения конфигурации информационной базы";
        assertTrue(EdtDialogButtons.allowed(type, title, "Отмена", false));
        assertFalse(EdtDialogButtons.allowed(type, title, "Импортировать", true));
        assertFalse(EdtDialogButtons.allowed(type, title, "Перезаписать", false));
    }

    @Test public void cloudAuthorizationAllowsOnlyCancel() {
        assertTrue(EdtDialogButtons.allowed(CLOUD, "Авторизация", "&Отмена", false));
        assertFalse(EdtDialogButtons.allowed(CLOUD, "Авторизация", "Войти", true));
        assertFalse(EdtDialogButtons.allowed(CLOUD, "Авторизация", "OK", true));
    }
}
