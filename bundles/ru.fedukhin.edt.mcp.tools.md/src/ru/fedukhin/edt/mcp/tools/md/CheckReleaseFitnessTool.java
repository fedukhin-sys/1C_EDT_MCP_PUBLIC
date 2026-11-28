package ru.fedukhin.edt.mcp.tools.md;

import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.AdoptedObjectReader;

public final class CheckReleaseFitnessTool implements IMcpTool {
    @Override public String name() { return "check_release_fitness"; }
    @Override public boolean readOnly() { return true; }
    @Override public String description() { return "Compare adopted metadata UUIDs and checked types with a base project."; }
    @Override public Map<String,Object> inputSchema() {
        return Map.of("type","object","additionalProperties",false,"required",List.of("project","baseProject"),
                "properties",Map.of("project",Map.of("type","string","description","Extension project"),
                        "baseProject",Map.of("type","string","description","Base configuration project")));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        return AdoptedObjectReader.compare(AdoptedObjectReader.source(args.get("project"),true),
                AdoptedObjectReader.source(args.get("baseProject"),false));
    }
}
