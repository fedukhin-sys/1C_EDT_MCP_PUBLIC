package ru.fedukhin.edt.mcp.tools.md;

import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringWorkflow;

/** Удаление объекта с предпросмотром ссылок. */
public final class DeleteMdObjectTool extends MdRefactoringTool {

    @Override public boolean destructive() { return true; }
    @Inject public DeleteMdObjectTool(MdRefactoringWorkflow workflow) {
        super(false, workflow);
    }
}
