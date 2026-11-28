package ru.fedukhin.edt.mcp.tools.infobase;

import jakarta.inject.Inject;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseExtensionSettings;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

public final class ListInfobaseExtensionsTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    private final InfobaseExtensionSettings settings;

    @Inject public ListInfobaseExtensionsTool(InfobaseExtensionSettings settings) {
        this.settings = settings;
    }

    @Override public String name() { return "list_infobase_extensions"; }
    @Override public String description() { return "Read installed extension versions, flags, hashes and matching EDT projects."; }
    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("infobase", "Registered infobase name or UUID", true).build();
    }
    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        return settings.list(name(), ToolArgs.required(args, "infobase"));
    }
}
