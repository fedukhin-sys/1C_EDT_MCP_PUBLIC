package ru.fedukhin.edt.mcp.tools.quality;

import jakarta.inject.Inject;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckRunResult;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckRunner;
import ru.fedukhin.edt.mcp.tools.quality.internal.QualityArgs;
import ru.fedukhin.edt.mcp.tools.quality.internal.ProjectBslLint;
import ru.fedukhin.edt.mcp.tools.quality.internal.QualityJson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** {@code check_run} — run validation on a project (or file path) and return markers. */
public class CheckRunTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final CheckRunner              runner;

    @Inject
    public CheckRunTool(CheckRunner runner) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), runner);
    }

    /** Test seam. */
    public CheckRunTool(Supplier<IWorkspaceRoot> rootSupplier, CheckRunner runner) {
        this.rootSupplier = rootSupplier;
        this.runner       = runner;
    }

    @Override public String name() { return "check_run"; }

    @Override public String description() {
        return "Run validation on a project (or a file path within); blocks until completion "
             + "or waitSeconds expires. Every marker carries category and blocksCompile; "
             + "summary.compileBlockers counts the markers that block compilation. "
             + "Paging: limit (default 500, max 5000), offset, summaryOnly (counts and byCategory only); "
             + "compile blockers come first, summary covers all markers. "
             + "Freshness: projectOpen, modelReady, per-marker stale and staleMarkers (a hint only: "
             + "the marker is older than its file, but revalidation may not recreate a marker, so stale "
             + "does not by itself mean it is wrong), warning when validation did not complete in time; a closed project or a project "
             + "without a loaded model is refused with a readable error";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> str = new LinkedHashMap<>(); str.put("type", "string");
        Map<String, Object> integer = new LinkedHashMap<>(); integer.put("type", "integer");
        Map<String, Object> bool = new LinkedHashMap<>(); bool.put("type", "boolean");
        Map<String, Object> strArr = new LinkedHashMap<>();
        strArr.put("type", "array");
        Map<String, Object> strItem = new LinkedHashMap<>(); strItem.put("type", "string");
        strArr.put("items", strItem);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project",      ToolProperty.described(new LinkedHashMap<>(str), "EDT workspace project name"));
        properties.put("path",         ToolProperty.described(new LinkedHashMap<>(str),
            "Project-relative file to validate (omit for the entire project)"));
        properties.put("checkIds",     ToolProperty.described(new LinkedHashMap<>(strArr),
            "Limit validation to these check identifiers"));
        properties.put("waitSeconds",  ToolProperty.described(new LinkedHashMap<>(integer), "Seconds to wait for the operation"));
        properties.put("clearFirst",   ToolProperty.described(new LinkedHashMap<>(bool), "Clear existing markers first (default true)"));
        properties.put("limit",        ToolProperty.described(new LinkedHashMap<>(integer), "Maximum number of entries to return"));
        properties.put("offset",       ToolProperty.described(new LinkedHashMap<>(integer), "Number of filtered entries to skip"));
        properties.put("summaryOnly",  ToolProperty.described(new LinkedHashMap<>(bool),
            "Return counts without individual marker entries"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        String name = QualityArgs.stringArg(args, "project");
        IProject project = rootSupplier.get().getProject(name);
        if (!project.exists()) {
            throw new ToolException("project '" + name + "' not found");
        }
        if (!project.isOpen()) {
            throw new ToolException("project '" + name + "' is closed: open it in EDT before check_run");
        }
        String path = QualityArgs.optStringArg(args, "path");
        List<String> idList = QualityArgs.stringListArg(args, "checkIds");
        Set<String> ids = idList == null ? Set.of() : new LinkedHashSet<>(idList);
        int waitSeconds = QualityArgs.intArg(args, "waitSeconds", 60, 1, 600);
        boolean clearFirst = QualityArgs.boolArg(args, "clearFirst", true);

        List<Object> scope;
        String scopeLabel;
        if (path == null) {
            scope = Collections.emptyList();
            scopeLabel = "project";
        } else {
            scope = new ArrayList<>();
            scope.add("/" + name + "/" + path);
            scopeLabel = "file";
        }
        var requestDeadline = java.time.Instant.now().plusSeconds(waitSeconds);
        CheckRunResult result = runner.run(project, scope, path, ids, waitSeconds, clearFirst);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ran",           true);
        out.put("project",       name);
        out.put("scope",         scopeLabel);
        out.put("waitedSeconds", result.waitedSeconds());
        out.put("completed",     result.completed());
        out.put("projectOpen",   true);
        out.put("modelReady",    result.modelReady());
        QualityJson.putPage(out, result.markers(),
                QualityArgs.intArg(args, "limit", QualityJson.DEFAULT_LIMIT, 1, QualityJson.MAX_LIMIT),
                QualityArgs.intArg(args, "offset", 0, 0, Integer.MAX_VALUE),
                QualityArgs.boolArg(args, "summaryOnly", false));
        out.put("summary",       QualityJson.severitySummaryToMap(result.summary()));
        List<String> warnings = new ArrayList<>();
        if (!result.completed()) {
            warnings.add("validation did not complete within waitSeconds (modelReady=" + result.modelReady()
                    + (result.syncProblem() == null ? "" : ", " + result.syncProblem())
                    + "): the markers may be incomplete and an empty list does not mean the project is "
                    + "clean; repeat with a larger waitSeconds");
        }
        if (ids.isEmpty() && !Boolean.TRUE.equals(args.get("summaryOnly"))
                && QualityArgs.intArg(args, "offset", 0, 0, Integer.MAX_VALUE) == 0
                && (path == null || ProjectBslLint.isModule(path))) {
            var lintDeadline = java.time.Instant.now().plusSeconds(5);
            out.putAll(ProjectBslLint.scan(project, path == null ? null : List.of(path), scopeLabel,
                lintDeadline.isBefore(requestDeadline) ? lintDeadline : requestDeadline));
        }
        if (!warnings.isEmpty()) out.put("warning", String.join("; ", warnings));
        return out;
    }
}
