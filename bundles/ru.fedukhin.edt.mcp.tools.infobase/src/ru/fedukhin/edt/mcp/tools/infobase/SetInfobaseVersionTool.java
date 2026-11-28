package ru.fedukhin.edt.mcp.tools.infobase;

import jakarta.inject.Inject;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

public class SetInfobaseVersionTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final InfobaseRegistry registry;

    @Inject
    public SetInfobaseVersionTool(InfobaseRegistry registry) {
        this.registry = registry;
    }

    @Override public String name() { return "set_infobase_version"; }
    @Override public String description() { return "Set the platform branch or exact build for a registered infobase."; }

    @Override public Map<String, Object> inputSchema() {
        var string = Map.of("type", "string");
        return Map.of("type", "object", "properties", Map.of(
                "infobase", ToolProperty.described(string, "Name of the infobase registered in EDT"),
                "version", ToolProperty.described(string, "1C platform version or full build")),
                "required", java.util.List.of("infobase", "version"), "additionalProperties", false);
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        String name = CreateInfobaseTool.stringArg(args, "infobase");
        String version = CreateInfobaseTool.stringArg(args, "version");
        return Map.of("infobase", name, "version", registry.setVersion(name, version));
    }
}
