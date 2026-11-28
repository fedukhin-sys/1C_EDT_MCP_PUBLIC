package ru.fedukhin.edt.mcp.tools.quality;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import jakarta.inject.Inject;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckRunResult;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerQuery;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;
import ru.fedukhin.edt.mcp.tools.quality.internal.QualityArgs;
import ru.fedukhin.edt.mcp.tools.quality.internal.QualityJson;

import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerBaselines;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerSubsystem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** {@code check_list_markers} — list current markers without running anything. */
public class CheckListMarkersTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }
    @Override public boolean destructive() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final IBmModelManager bm;
    private final MarkerReader             reader;
    /** {@code null} - только тестовый шов без проверки готовности модели. */
    private final ModelReadiness           readiness;

    @Inject public CheckListMarkersTool(MarkerReader reader, IBmModelManager bmModelManager,
                                        IDerivedDataManagerProvider derivedDataProvider) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), reader,
                new ModelReadiness(bmModelManager, derivedDataProvider), bmModelManager);
    }

    /** Test seam. */
    public CheckListMarkersTool(Supplier<IWorkspaceRoot> rootSupplier, MarkerReader reader) {
        this(rootSupplier, reader, null);
    }

    /** Test seam. */
    public CheckListMarkersTool(Supplier<IWorkspaceRoot> rootSupplier, MarkerReader reader,
                                ModelReadiness readiness) {
        this(rootSupplier, reader, readiness, null);
    }

    public CheckListMarkersTool(Supplier<IWorkspaceRoot> rootSupplier, MarkerReader reader, ModelReadiness readiness, IBmModelManager bm) {
        this.bm = bm;
        this.rootSupplier = rootSupplier;
        this.reader       = reader;
        this.readiness    = readiness;
    }

    @Override public String name() { return "check_list_markers"; }

    @Override public String description() {
        return "List EDT markers with compile blockers first. Filter by path, severity, check, source, objects or subsystem. "
            + "Save a project baseline or show new markers and existing compile blockers. New/fixed counts cover the project. "
            + "Use waitSeconds for freshness, summaryOnly for counts, and nextOffset for later pages.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> str = new LinkedHashMap<>(); str.put("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project",  ToolProperty.described(new LinkedHashMap<>(str), "EDT workspace project name"));
        properties.put("path",     ToolProperty.described(new LinkedHashMap<>(str), "Filter by project-relative file path"));
        properties.put("severity", ToolProperty.described(new LinkedHashMap<>(str), "Filter by check severity"));
        properties.put("checkId",  ToolProperty.described(new LinkedHashMap<>(str), "Identifier of an EDT check"));
        properties.put("source",   ToolProperty.described(new LinkedHashMap<>(str), "Filter markers by check provider"));
        Map<String, Object> strArr = new LinkedHashMap<>();
        strArr.put("type", "array");
        strArr.put("items", new LinkedHashMap<>(str));
        properties.put("objects",  ToolProperty.described(strArr, "Metadata objects to include in the marker list"));
        Map<String, Object> integer = new LinkedHashMap<>(); integer.put("type", "integer");
        Map<String, Object> bool = new LinkedHashMap<>(); bool.put("type", "boolean");
        properties.put("limit",       ToolProperty.described(new LinkedHashMap<>(integer), "Maximum number of entries to return"));
        properties.put("offset",      ToolProperty.described(new LinkedHashMap<>(integer), "Number of filtered entries to skip"));
        properties.put("summaryOnly", ToolProperty.described(new LinkedHashMap<>(bool),
            "Return counts without individual marker entries"));
        properties.put("waitSeconds", ToolProperty.described(new LinkedHashMap<>(integer), "Seconds to wait for the operation"));
        properties.put("saveBaseline", ToolProperty.described(new LinkedHashMap<>(bool), "Save a complete project snapshot before paging"));
        properties.put("sinceBaseline", ToolProperty.described(new LinkedHashMap<>(bool), "Show new markers and compile blockers, including existing blockers"));
        properties.put("subsystem", ToolProperty.described(new LinkedHashMap<>(str), "Filter by the contents of a subsystem and its children"));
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
            throw new ToolException("project '" + name + "' is closed: markers of a closed project are "
                    + "not available, open it in EDT first");
        }
        int waitSeconds = QualityArgs.intArg(args, "waitSeconds", 0, 0, 300);
        if (readiness != null && waitSeconds > 0) readiness.awaitReady(project, waitSeconds * 1000L);
        String path     = QualityArgs.optStringArg(args, "path");
        String severity = QualityArgs.optStringArg(args, "severity");
        String checkId  = QualityArgs.optStringArg(args, "checkId");
        String source   = QualityArgs.optStringArg(args, "source");
        Set<String> ids = checkId == null ? null : Set.of(checkId);
        List<String> objects = QualityArgs.stringListArg(args, "objects");
        boolean save = QualityArgs.boolArg(args,"saveBaseline",false);
        boolean since = QualityArgs.boolArg(args,"sinceBaseline",false);
        String subsystem = QualityArgs.optStringArg(args,"subsystem");
        boolean emptyScope = false;
        if (subsystem != null) {
            var members = MarkerSubsystem.objects(bm,project,subsystem);
            if (objects == null || objects.isEmpty()) objects = members;
            else {
                var scope = MarkerQuery.of(null,null,null,null,members);
                objects = objects.stream().filter(o -> !scope.ownersMatching(o).isEmpty()).toList();
            }
            emptyScope = objects.isEmpty();
        }
        MarkerQuery query = MarkerQuery.of(path, severity, ids, source, objects);
        boolean filtered = subsystem != null || query.hasObjectFilter() || path != null || severity != null || checkId != null || source != null;
        int limit = QualityArgs.intArg(args, "limit", QualityJson.DEFAULT_LIMIT, 1, QualityJson.MAX_LIMIT);
        int offset = QualityArgs.intArg(args, "offset", 0, 0, Integer.MAX_VALUE);
        MarkerReader.Result res;
        if (emptyScope) res = new MarkerReader.Result(List.of(), 0, 0, List.of(), List.of());
        else if (save && !filtered) res = reader.queryBaseline(project);
        else res = reader.query(project, query);
        List<CheckMarker> markers = res.markers();
        Map<String, Object> out = new LinkedHashMap<>();
        if (subsystem != null) out.put("subsystem",subsystem);
        if (save || since) {
            if (project.getLocation() == null) throw new ToolException("Недоступен каталог проекта для базовой линии");
            var directory = project.getLocation().toFile().toPath();
            List<CheckMarker> all = markers;
            if (filtered) {
                var snapshot = save ? reader.queryBaseline(project) : reader.query(project, MarkerQuery.all());
                all = snapshot.markers();
            }
            if (since) {
                var delta = MarkerBaselines.compare(directory,all);
                if (filtered) {
                    var included = new java.util.HashSet<>(delta.visible());
                    markers = markers.stream().filter(included::contains).toList();
                } else markers = delta.visible();
                out.put("new",delta.added());
                out.put("fixed",delta.fixed());
                out.put("baselineAge",delta.ageSeconds());
                out.put("baselineScope","project");
            }
            if (save) {
                if (readiness != null && !readiness.isReady(project)) throw new ToolException("Модель не готова для базовой линии");
                MarkerBaselines.save(directory,all);
                out.put("baselineSaved",true);
                out.put("baselineSize",all.size());
            }
        }
        QualityJson.putPage(out, markers, limit, offset, QualityArgs.boolArg(args, "summaryOnly", false));
        out.put("summary", QualityJson.severitySummaryToMap(CheckRunResult.SeveritySummary.of(markers)));
        if (query.pathPrefix() != null) {
            out.put("pathMatched", res.pathMatched());
            out.put("filteredOutWithoutPath", res.filteredOutWithoutPath());
        }
        if (query.hasObjectFilter()) {
            out.put("objectsNotFound", res.objectsNotFound());
            out.put("objectsUnsupported", res.objectsUnsupported());
            out.put("unattributed", res.unattributed());
        }
        List<String> warnings = new ArrayList<>(res.warnings());
        if (emptyScope) warnings.add("the selected subsystem and object filters contain no matching metadata objects");
        out.put("projectOpen", true);
        if (readiness != null) {
            boolean ready = readiness.isReady(project);
            out.put("modelReady", ready);
            if (!ready) {
                warnings.add("the model is not ready (still loading, locked or computing), so the list "
                        + (markers.isEmpty() ? "is empty but that does not mean the project is clean"
                                : "may be incomplete")
                        + "; repeat with waitSeconds");
            }
        }
        if (markers.stream().anyMatch(CheckMarker::stale)) {
            warnings.add("some markers are older than their files (stale: true) and may not reflect "
                    + "the latest edit; repeat with waitSeconds or run check_run");
        }
        if (!warnings.isEmpty()) out.put("warning", String.join("; ", warnings));
        return out;
    }
}
