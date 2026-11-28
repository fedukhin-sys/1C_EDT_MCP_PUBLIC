package ru.fedukhin.edt.mcp.tools.edt.jobs;

import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IDialogWatch;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;

public final class AnswerEdtDialogTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    @Override public String name() { return "answer_edt_dialog"; }
    @Override public String description() { return "List workbench modal dialogs, or press one supported button in a named dialog."; }

    @Override public Map<String, Object> inputSchema() {
        return Map.of("type", "object", "additionalProperties", false, "properties", Map.of(
            "title", Map.of("type", "string", "description", "Title of the EDT dialog to target"), "button", Map.of("type", "string", "description", "Label of the dialog button to press"),
            "dialogId", Map.of("type", "string", "description", "Identifier of the displayed EDT dialog"), "allowUpdateAndLaunch", Map.of("type", "boolean", "description", "Permit a dialog action that updates the infobase and launches the client")));
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        var watch = IDialogWatch.find();
        if (args == null || args.isEmpty()) return Map.of("dialogs", watch.openDialogs());
        if (!(args.get("title") instanceof String title) || title.isBlank()
                || !(args.get("button") instanceof String button) || button.isBlank()) {
            throw new ToolException("Для ответа нужны title и button. Пустой запрос показывает открытые окна.");
        }
        Object id = args.get("dialogId");
        if (id != null && !(id instanceof String)) throw new ToolException("dialogId должен быть строкой");
        return watch.answer(title, button, (String) id, Boolean.TRUE.equals(args.get("allowUpdateAndLaunch")));
    }

    @Override public boolean returnsInfobaseData() { return true; }
}
