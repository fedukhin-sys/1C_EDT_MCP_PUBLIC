package ru.fedukhin.edt.mcp.tools.md;

import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.DcsFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code add_dcs_setting_grouping} — добавить группировку по полю в settingsVariant'е .dcs.
 *
 * <p>Args: {@code { project, reportFqn, templateName?, variantName?, field, groupType? }}.
 * <ul>
 *   <li>{@code variantName} — имя settingsVariant'а (default {@code "Основной"}).</li>
 *   <li>{@code field} — DCS-поле для группировки (e.g. "Номенклатура").</li>
 *   <li>{@code groupType} — {@code Items}/{@code Hierarchy}/{@code HierarchyOnly} (default Items).</li>
 * </ul>
 * <p>Result: {@code { reportFqn, templateName, dcsPath, variantName, field, added }}.
 * Идемпотентно по {@code (variantName, field)}.
 */
public final class AddDcsSettingGroupingTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DcsFileEditor           editor;

    @Inject
    public AddDcsSettingGroupingTool(DcsFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    public AddDcsSettingGroupingTool(Supplier<IWorkspaceRoot> rootSupplier, DcsFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_dcs_setting_grouping"; }
    @Override public String description() {
        return "Append a GroupItemField to root StructureItemGroup of a settingsVariant in Template.dcs. "
             + "Args: reportFqn (Report/ExternalReport), templateName (default 'ОсновнаяСхема'), "
             + "variantName (default 'Основной'), field, groupType (Items|Hierarchy|HierarchyOnly, "
             + "default Items). Idempotent on (variantName, field). Repeated calls with different fields build ONE "
             + "composite grouping (several fields in the same groupItems), not a nested hierarchy: "
             + "nested groupings, tables and charts are not supported (edit the .dcs by hand). "
             + "The whole file is re-saved on every call (2-space indent, noisy diff).";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",      ToolProperty.described(str, "EDT workspace project name"));
        props.put("reportFqn",    ToolProperty.described(str, "Fully qualified report or external report name"));
        props.put("templateName", ToolProperty.described(str, "Metadata template name"));
        props.put("variantName",  ToolProperty.described(str, "Name of the DCS settings variant"));
        props.put("field",        ToolProperty.described(str, "DCS field used for grouping"));
        props.put("groupType",    ToolProperty.described(str, "Kind of form group"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "reportFqn", "field"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName  = requireString(args, "project");
        String reportFqn    = requireString(args, "reportFqn");
        String field        = requireString(args, "field");
        String templateName = optString(args, "templateName", "ОсновнаяСхема");
        String variantName  = optString(args, "variantName",  "Основной");
        String groupType    = optString(args, "groupType",    "Items");

        var report = MdFqnResolver.report(reportFqn, templateName);
        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }
        BmSyncWaiter.refresh(project);

        String dcsRel = MdFqnResolver.portable(report.dcsPath());
        IFile dcsFile = project.getFile(dcsRel);
        if (!dcsFile.exists()) {
            throw AddDcsCalculatedFieldTool.templateNotFound(dcsRel, templateName);
        }

        boolean added = editor.addSettingsGrouping(dcsFile, variantName, field, groupType);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reportFqn",    reportFqn);
        result.put("templateName", templateName);
        result.put("dcsPath",      dcsRel);
        result.put("variantName",  variantName);
        result.put("field",        field);
        result.put("groupType",    groupType);
        result.put("added",        added);
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(dcsFile, result);
        return result;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }

    private static String optString(Map<String, Object> args, String key, String def) {
        Object v = args.get(key);
        return (v instanceof String s && !s.isEmpty()) ? s : def;
    }
}
