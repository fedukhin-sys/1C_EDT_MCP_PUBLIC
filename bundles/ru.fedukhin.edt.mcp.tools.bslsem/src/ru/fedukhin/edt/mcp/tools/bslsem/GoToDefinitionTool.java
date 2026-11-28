package ru.fedukhin.edt.mcp.tools.bslsem;

import ru.fedukhin.edt.mcp.tools.bslsem.internal.SymbolAtPositionTool;

public final class GoToDefinitionTool extends SymbolAtPositionTool {
    public GoToDefinitionTool() { super(false); }

    @Override public String name() { return "go_to_definition"; }
    @Override public String description() { return "Find the declaration of a BSL reference at the editor position."; }
}
