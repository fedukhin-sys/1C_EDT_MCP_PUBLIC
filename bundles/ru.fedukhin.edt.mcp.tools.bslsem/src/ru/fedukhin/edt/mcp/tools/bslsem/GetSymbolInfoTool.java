package ru.fedukhin.edt.mcp.tools.bslsem;

import ru.fedukhin.edt.mcp.tools.bslsem.internal.SymbolAtPositionTool;

public final class GetSymbolInfoTool extends SymbolAtPositionTool {
    public GetSymbolInfoTool() { super(true); }

    @Override public String name() { return "get_symbol_info"; }
    @Override public String description() { return "Read the BSL symbol and its EDT-inferred types at the editor position."; }
}
