package ru.fedukhin.edt.mcp.tools.infobase;

import jakarta.inject.Inject;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

public class ReloadInfobasesTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final InfobaseRegistry registry;

    @Inject
    public ReloadInfobasesTool(InfobaseRegistry registry) {
        this.registry = registry;
    }

    @Override public String name() { return "reload_infobases"; }
    @Override public String description() { return "Reload the EDT infobase list from disk."; }

    @Override public Map<String, Object> inputSchema() {
        return Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        registry.reload();
        return Map.of("reloaded", true, "count", registry.listAll().size());
    }
}
