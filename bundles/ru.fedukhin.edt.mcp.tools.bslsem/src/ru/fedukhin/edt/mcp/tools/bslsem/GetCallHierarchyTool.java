package ru.fedukhin.edt.mcp.tools.bslsem;

import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslCallHierarchy;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.SourceText;

public final class GetCallHierarchyTool implements IMcpTool {
    @Override public boolean readOnly() { return true; }
    @Override public String name() { return "get_call_hierarchy"; }
    @Override public String description() { return "Trace incoming or outgoing BSL calls by level. Dynamic calls can be missing."; }
    @Override public Map<String,Object> inputSchema() {
        var wait = JobAnswers.waitProperty();
        wait.put("default", 3);
        return Map.of("type", "object", "additionalProperties", false, "required", List.of("project","path","method"),
            "properties", Map.of("project", Map.of("type","string","description","Project containing the root method"),
                "path", Map.of("type","string","description","Project-relative BSL module path"),
                "method", Map.of("type","string","description","Declared procedure or function"),
                "direction", Map.of("type","string","enum",List.of("incoming","outgoing"),"description","Trace callers (default) or callees"),
                "depth", Map.of("type","integer","minimum",1,"description","Levels to expand, default 1, clamped to 5"),
                "limit", Map.of("type","integer","minimum",1,"description","Maximum edges returned (default 100, up to 1000)"),
                "scope", Map.of("type","string","enum",List.of("project","dependents"),"description","Incoming calls in project or also dependents (default)"),
                "waitSeconds", wait));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        var project = SourceText.project(args.get("project"));
        var file = SourceText.module(project,args.get("path"));
        if (!(args.get("method") instanceof String method) || method.isBlank()) throw new ToolException("Укажите method");
        var direction = args.getOrDefault("direction","incoming");
        if (!List.of("incoming","outgoing").contains(direction)) throw new ToolException("direction: incoming | outgoing");
        int depth = Math.min(5, Paging.integer(args,"depth",1,1));
        return NavigationJob.run(name(), project, args, (projects, limit, monitor) ->
            BslCallHierarchy.find(file, method, projects, "incoming".equals(direction), depth, limit, monitor));
    }
}
