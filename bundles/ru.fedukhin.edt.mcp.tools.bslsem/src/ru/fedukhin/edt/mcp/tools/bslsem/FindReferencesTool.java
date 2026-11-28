package ru.fedukhin.edt.mcp.tools.bslsem;

import ru.fedukhin.edt.mcp.tools.bslsem.internal.MetadataReferences;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslMethodReferences;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.SourceText;

public final class FindReferencesTool implements IMcpTool {
    @Override public boolean readOnly() { return true; }
    @Override public String name() { return "find_references"; }
    @Override public String description() {
        return "Find references by path and method, or by metadata fqn. Text candidates are labelled.";
    }
    @Override public Map<String, Object> inputSchema() {
        var wait = JobAnswers.waitProperty();
        wait.put("default", 3);
        return Map.of("type", "object", "additionalProperties", false,
            "required", List.of("project"), "properties", Map.of(
                "project", Map.of("type", "string", "description", "Project containing the declaration"),
                "path", Map.of("type", "string", "description", "Project-relative BSL module path"),
                "method", Map.of("type", "string", "description", "Declared BSL procedure or function"),
                "fqn", Map.of("type", "string", "description", "Metadata Kind.Name instead of a BSL path and method"),
                "scope", Map.of("type", "string", "enum", List.of("project", "dependents"),
                    "description", "Search this project and, by default, its dependent projects"),
                "limit", Map.of("type", "integer", "minimum", 1, "description", "Maximum occurrences returned (default 100, up to 1000)"),
                "waitSeconds", wait));
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        var project = SourceText.project(args.get("project"));
        String fqn = args.get("fqn") instanceof String f ? f : null;
        String method = args.get("method") instanceof String m ? m : null;
        if (fqn != null && (fqn.isBlank() || args.containsKey("method") || args.containsKey("path")))
            throw new ToolException("Укажите либо fqn, либо path и method");
        if (fqn == null && (method == null || method.isBlank())) throw new ToolException("Укажите fqn либо path и method");
        var file = fqn == null ? SourceText.module(project, args.get("path")) : null;
        return NavigationJob.run(name(), project, args, (projects, limit, monitor) -> fqn == null
            ? BslMethodReferences.find(file, method, projects, limit, monitor)
            : MetadataReferences.find(project, fqn, projects, limit, monitor));
    }
}
