package ru.fedukhin.edt.mcp.tools.bslsem;

import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslModuleLoader;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.ModuleStructure;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.SourceText;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

public final class GetModuleStructureTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    @Override public String name() { return "get_module_structure"; }
    @Override public String description() { return "List BSL methods, regions and module variables with 1-based lines and parser source."; }
    @Override public Map<String,Object> inputSchema() {
        return Map.of("type","object","required",List.of("project","path"),"additionalProperties",false,"properties",Map.of(
            "project",Map.of("type","string","description","Open EDT project"),
            "path",Map.of("type","string","description","Project-relative path to a .bsl module")));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        IFile file = SourceText.module(SourceText.project(args.get("project")), args.get("path"));
        String text = SourceText.read(file, new EditorBuffers());
        java.util.Optional<BslModuleLoader.Loaded> loaded;
        try {
            loaded = new BslModuleLoader().load(file, text);
        } catch (ToolException failure) {
            var fallback = new java.util.LinkedHashMap<>(ModuleStructure.describe(text, null));
            fallback.put("warning", failure.getMessage());
            return fallback;
        }
        if (loaded.isEmpty()) return ModuleStructure.describe(text, null);
        try (var ast = loaded.get()) {
            return ModuleStructure.describe(text, ast.module());
        }
    }
}
