package ru.fedukhin.edt.mcp.tools.md;

import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringWorkflow;

/** Переименование объекта с предпросмотром ссылок. */
public final class RenameMdObjectTool extends MdRefactoringTool {

    @Override public boolean destructive() { return true; }
    @Inject public RenameMdObjectTool(MdRefactoringWorkflow workflow) {
        super(true, workflow);
    }
}
