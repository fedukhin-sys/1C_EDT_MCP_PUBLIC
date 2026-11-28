package ru.fedukhin.edt.mcp.tools.infobase;

import jakarta.inject.Inject;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseExtensionSettings;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

public final class SetExtensionFlagsTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final InfobaseExtensionSettings settings;

    @Inject public SetExtensionFlagsTool(InfobaseExtensionSettings settings) {
        this.settings = settings;
    }

    @Override public String name() { return "set_extension_flags"; }
    @Override public String description() { return "Update and verify selected flags of one installed extension."; }
    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("infobase", "Registered infobase name or UUID", true)
            .string("extension", "Installed extension name", true)
            .bool("safeMode", "Safe mode").bool("unsafeActionProtection", "Unsafe action protection")
            .bool("active", "Extension is active").bool("confirmNonLocal", "Confirm a non-local infobase").build();
    }
    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        return settings.set(name(), ToolArgs.required(args, "infobase"), ToolArgs.required(args, "extension"),
            flag(args, "safeMode"), flag(args, "unsafeActionProtection"), flag(args, "active"),
            Boolean.TRUE.equals(flag(args, "confirmNonLocal")));
    }

    private static Boolean flag(Map<String, Object> args, String key) throws ToolException {
        if (!args.containsKey(key)) return null;
        if (args.get(key) instanceof Boolean value) return value;
        throw new ToolException("Ожидается логическое значение " + key);
    }
}
