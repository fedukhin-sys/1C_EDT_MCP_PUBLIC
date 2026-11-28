package ru.fedukhin.edt.mcp.core.api;

import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Platform;

/** Модальные окна текущего Workbench. Все операции с виджетами выполняет UI-бандл. */
public interface IDialogWatch {
    List<Map<String, Object>> openDialogs() throws ToolException;
    Map<String, Object> answer(String title, String button, String dialogId, boolean allowUpdateAndLaunch) throws ToolException;

    static IDialogWatch find() throws ToolException {
        var registry = Platform.getExtensionRegistry();
        if (registry == null) throw new ToolException("Реестр расширений Eclipse недоступен");
        var entries = registry.getConfigurationElementsFor("ru.fedukhin.edt.mcp.core.dialogWatch");
        if (entries.length != 1) throw new ToolException("Сторож окон EDT недоступен");
        try {
            return (IDialogWatch) entries[0].createExecutableExtension("class");
        } catch (CoreException | RuntimeException | LinkageError e) {
            throw new ToolException("Не удалось открыть сервис окон EDT", e);
        }
    }
}
