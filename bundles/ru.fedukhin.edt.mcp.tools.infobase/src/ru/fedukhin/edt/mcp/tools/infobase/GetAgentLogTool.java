package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.DiagnosticLogTail;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

public final class GetAgentLogTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    private final InfobaseRegistry registry;
    private final IInfobaseAssociationManager associations;
    private final ThickClientOps ops;

    @Inject public GetAgentLogTool(InfobaseRegistry registry, IInfobaseAssociationManager associations, ThickClientOps ops) {
        this.registry = registry;
        this.associations = associations;
        this.ops = ops;
    }

    @Override public String name() { return "get_agent_log"; }
    @Override public String description() { return "Tail the current Designer agent log by infobase name or UUID."; }
    @Override public boolean returnsInfobaseData() { return true; }

    @Override public Map<String, Object> inputSchema() {
        return Map.of("type", "object", "additionalProperties", false, "required", List.of("infobase"),
            "properties", Map.of("infobase", Map.of("type", "string", "description", "Name of the infobase registered in EDT"),
                "sinceMs", Map.of("type", "integer", "minimum", 0, "description", "Minimum file mtime (Unix ms)"),
                "grep", ToolProperty.described(Map.of("type", "string", "maxLength", 256), "Filter log lines by text"),
                "maxLines", ToolProperty.described(Map.of("type", "integer", "minimum", 1, "maximum", 200), "Maximum number of log lines")));
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        var ref = registry.unique(ToolArgs.required(args, "infobase"));
        var filter = DiagnosticLogTail.from(args.getOrDefault("sinceMs", 0),
            args.getOrDefault("maxLines", 50), args.getOrDefault("grep", ""));
        try {
            var project = associations.getAssociation(ref).map(IInfobaseAssociation::getProject).orElse(null);
            var path = ops.existingAgentLog(project, ref);
            if (path == null) return unavailable();
            long modified = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis();
            var result = modified >= filter.since() ? filter.read(path, line -> true, line -> false)
                : Map.<String, Object>of("lines", List.of(), "truncated", false);
            var response = new java.util.LinkedHashMap<>(result);
            response.put("available", true);
            response.put("lastModifiedMs", modified);
            return response;
        } catch (NoSuchFileException e) {
            return unavailable();
        } catch (IOException | InfobaseAssociationException e) {
            throw new ToolException("Не удалось прочитать журнал агента (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static Map<String, Object> unavailable() {
        return Map.of("available", false, "lines", List.of(), "truncated", false);
    }
}
