package ru.fedukhin.edt.mcp.tools.md;

import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.AdoptedObjectReader;
import ru.fedukhin.edt.mcp.tools.md.internal.InterceptorCheck;

public final class ListInterceptorsTool implements IMcpTool {
    @Override public String name() { return "list_interceptors"; }
    @Override public boolean readOnly() { return true; }
    @Override public String description() { return "List BSL extension interceptors and check signatures and controlled text against a base project."; }
    @Override public Map<String,Object> inputSchema() {
        return Map.of("type","object","additionalProperties",false,"required",List.of("project"),
                "properties",Map.of("project",Map.of("type","string","description","Extension project"),
                        "baseProject",Map.of("type","string","description","Base project for validation")));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        return InterceptorCheck.project(AdoptedObjectReader.source(args.get("project"),true),
                args.containsKey("baseProject") ? AdoptedObjectReader.source(args.get("baseProject"),false) : null);
    }
}
