package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Общий формат входной позиции и дедлайн для навигации в редакторском буфере. */
public abstract class SymbolAtPositionTool implements IMcpTool {
    private final boolean types;

    protected SymbolAtPositionTool(boolean types) { this.types = types; }

    @Override public boolean readOnly() { return true; }

    @Override public Map<String, Object> inputSchema() {
        return Map.of("type", "object", "additionalProperties", false,
            "required", List.of("project", "path", "line", "column"), "properties", Map.of(
                "project", Map.of("type", "string", "description", "EDT workspace project name"),
                "path", Map.of("type", "string", "description", "Project-relative BSL module path"),
                "line", Map.of("type", "integer", "minimum", 1, "description", "One-based editor line"),
                "column", Map.of("type", "integer", "minimum", 1, "description", "One-based UTF-16 editor column")));
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        var project = SourceText.project(args.get("project"));
        var file = SourceText.module(project, args.get("path"));
        int line = Paging.integer(args, "line", 0, 1);
        int column = Paging.integer(args, "column", 0, 1);
        return NavigationGate.run(project, name(), () -> BslSymbolLookup.at(file, line, column, types));
    }
}
