package ru.fedukhin.edt.mcp.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import ru.fedukhin.edt.mcp.core.api.EdtDialogButtons;
import ru.fedukhin.edt.mcp.core.api.IDialogWatch;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Видны только модальные окна этого экземпляра Workbench. Поля ввода не перечисляются. */
public final class DialogWatch implements IDialogWatch {
    private static final String ID = "ru.fedukhin.edt.mcp.dialogId";

    @Override public List<Map<String, Object>> openDialogs() throws ToolException {
        return onUi(() -> {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Shell shell : Display.getCurrent().getShells()) {
                if (!modal(shell)) continue;
                boolean enabled = inputEnabled(shell);
                out.add(Map.of("dialogId", id(shell), "title", shell.getText(), "windowClass", owner(shell),
                    "inputEnabled", enabled, "buttons", buttons(shell).stream().filter(Button::isEnabled).map(DialogWatch::label).toList()));
            }
            return out;
        });
    }

    @Override public Map<String, Object> answer(String title, String button, String dialogId, boolean allowUpdateAndLaunch)
            throws ToolException {
        return onUi(() -> {
            List<Shell> found = new ArrayList<>();
            for (Shell shell : Display.getCurrent().getShells()) {
                if (modal(shell) && title.equals(shell.getText()) && (dialogId == null || dialogId.equals(id(shell)))) found.add(shell);
            }
            if (found.size() != 1) throw new ToolException("Окно закрыто или найдено несколько окон. Перечитайте список и укажите dialogId.");
            Shell shell = found.get(0);
            if (!inputEnabled(shell)) throw new ToolException("Окно сейчас не принимает ввод. Проверьте вложенные диалоги.");
            if (!EdtDialogButtons.allowed(owner(shell), title, button, allowUpdateAndLaunch)) {
                throw new ToolException("Эта кнопка или класс окна не поддерживается для ответа");
            }
            var keys = buttons(shell).stream().filter(b -> b.isEnabled() && label(b).equalsIgnoreCase(button)).toList();
            if (keys.size() != 1) throw new ToolException("У окна нет однозначной активной кнопки с таким названием");
            if (owner(shell).endsWith(".InfobaseAccessSettingsDialog") && ("OK".equalsIgnoreCase(button) || "ОК".equalsIgnoreCase(button))) {
                // getSettings() содержит старое значение до okPressed(). Проверяем только текущее поле логина.
                Object window = shell.getData();
                var userField = window.getClass().getDeclaredField("userName");
                if (!userField.trySetAccessible()
                        || !(userField.get(window) instanceof org.eclipse.swt.widgets.Text userName)
                        || userName.isDisposed() || !userName.isVisible() || !userName.isEnabled()
                        || userName.getText().isBlank()) {
                    throw new ToolException("В открытом окне настроек доступа не задан пользователь");
                }
            }
            String target = id(shell);
            keys.get(0).notifyListeners(SWT.Selection, new Event());
            return Map.of("answered", true, "dialogId", target, "button", button, "closed", shell.isDisposed() || !shell.isVisible());
        });
    }

    /** На Win32 SWT отключает родительский HWND модального окна, не меняя флаг
     * Control.isEnabled(). Проверяем нативное состояние в том же вызове UI, что и нажатие. */
    private static boolean inputEnabled(Shell shell) throws ToolException {
        if (!shell.isEnabled()) return false;
        if ("win32".equals(SWT.getPlatform())) {
            try {
                var os = Control.class.getClassLoader().loadClass("org.eclipse.swt.internal.win32.OS");
                long handle = Control.class.getField("handle").getLong(shell);
                return (boolean) os.getMethod("IsWindowEnabled", long.class).invoke(null, handle);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                throw new ToolException("Не удалось проверить, принимает ли окно ввод Win32", e);
            }
        }
        return shell == shell.getDisplay().getActiveShell();
    }

    private static boolean modal(Shell shell) {
        return !shell.isDisposed() && shell.isVisible()
            && (shell.getStyle() & (SWT.APPLICATION_MODAL | SWT.PRIMARY_MODAL | SWT.SYSTEM_MODAL)) != 0;
    }

    private static String id(Shell shell) {
        if (!(shell.getData(ID) instanceof String)) shell.setData(ID, UUID.randomUUID().toString());
        return (String) shell.getData(ID);
    }

    private static String owner(Shell shell) {
        return shell.getData() == null ? shell.getClass().getName() : shell.getData().getClass().getName();
    }

    private static String label(Button button) {
        return button.getText().replace("&", "").strip();
    }

    private static List<Button> buttons(Composite root) {
        List<Button> result = new ArrayList<>();
        for (Control child : root.getChildren()) {
            if (!child.isVisible()) continue;
            if (child instanceof Button b && (b.getStyle() & SWT.PUSH) != 0) result.add(b);
            else if (child instanceof Composite c) result.addAll(buttons(c));
        }
        return result;
    }

    private static <T> T onUi(Callable<T> action) throws ToolException {
        if (!PlatformUI.isWorkbenchRunning()) throw new ToolException("Workbench не запущен");
        Display display = PlatformUI.getWorkbench().getDisplay();
        var task = new FutureTask<>(action);
        try {
            if (Display.getCurrent() == display) task.run();
            else display.asyncExec(task);
            return task.get(2, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            task.cancel(false);
            throw new ToolException("UI-поток не ответил за 2 секунды. Перед повтором перечитайте состояние окон.");
        } catch (InterruptedException e) {
            task.cancel(false);
            Thread.currentThread().interrupt();
            throw new ToolException("Ожидание окна EDT прервано");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ToolException known) throw known;
            throw new ToolException("Не удалось проверить состояние окна EDT", e.getCause());
        } catch (RuntimeException e) {
            throw new ToolException("Рабочее окно EDT недоступно", e);
        }
    }
}
