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
 * {@code add_dcs_setting_filter} — добавить условие фильтра в settingsVariant.
 *
 * <p>Args: {@code { project, reportFqn, templateName?, variantName?, leftField,
 * comparisonType, use? }}.
 * <ul>
 *   <li>{@code variantName} — имя settingsVariant'а (default {@code "Основной"}).</li>
 *   <li>{@code leftField} — DCS-выражение слева (e.g. {@code "Номенклатура.ВидНоменклатуры"}).</li>
 *   <li>{@code comparisonType} — {@code Equal}/{@code NotEqual}/{@code Greater}/etc.</li>
 *   <li>{@code use} — boolean: включён ли фильтр изначально (default {@code false}).</li>
 *   <li>{@code right} — правое значение (необязательно), {@code rightType} — его {@code xsi:type}
 *       ({@code xs:decimal}, {@code xs:string}, {@code dcscor:DesignTimeValue}...); без типа
 *       выводится по виду значения.</li>
 * </ul>
 * <p>Result: {@code { ..., added }}. Идемпотентно по {@code (leftField, comparisonType)}.
 */
public final class AddDcsSettingFilterTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DcsFileEditor           editor;

    @Inject
    public AddDcsSettingFilterTool(DcsFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    public AddDcsSettingFilterTool(Supplier<IWorkspaceRoot> rootSupplier, DcsFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_dcs_setting_filter"; }
    @Override public String description() {
        return "Append a FilterItemComparison to a settingsVariant in Template.dcs. "
             + "Args: reportFqn (Report/ExternalReport), templateName (default 'ОсновнаяСхема'), "
             + "variantName (default 'Основной'), leftField, comparisonType, use (default false), "
             + "right (right-hand value, optional), rightType (xsi:type of right, e.g. xs:decimal, "
             + "xs:string, dcscor:DesignTimeValue; default inferred from the value). "
             + "Idempotent on (leftField, comparisonType, right).";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str  = Map.of("type", "string");
        Map<String, Object> bool = Map.of("type", "boolean");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",        ToolProperty.described(str, "EDT workspace project name"));
        props.put("reportFqn",      ToolProperty.described(str, "Fully qualified report or external report name"));
        props.put("templateName",   ToolProperty.described(str, "Metadata template name"));
        props.put("variantName",    ToolProperty.described(str, "Name of the DCS settings variant"));
        props.put("leftField",      ToolProperty.described(str, "Data field on the left side of the DCS filter"));
        props.put("comparisonType", ToolProperty.described(str, "DCS filter comparison operator"));
        props.put("use",            ToolProperty.described(bool, "Enable this filter in the selected variant"));
        props.put("right",          ToolProperty.described(str, "Value on the right side of the filter"));
        props.put("rightType",      ToolProperty.described(str, "XML type of the right-hand filter value"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "reportFqn", "leftField", "comparisonType"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName    = requireString(args, "project");
        String reportFqn      = requireString(args, "reportFqn");
        String leftField      = requireString(args, "leftField");
        String comparisonType = requireString(args, "comparisonType");
        String templateName   = optString(args, "templateName", "ОсновнаяСхема");
        String variantName    = optString(args, "variantName",  "Основной");
        boolean use           = args.get("use") instanceof Boolean b ? b : false;
        String right          = args.get("right") instanceof String r ? r : null;
        String rightType      = args.get("rightType") instanceof String t && !t.isEmpty() ? t : null;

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

        boolean added = editor.addSettingsFilter(dcsFile, variantName, leftField, comparisonType, use,
                                               right, rightType);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reportFqn",      reportFqn);
        result.put("templateName",   templateName);
        result.put("dcsPath",        dcsRel);
        result.put("variantName",    variantName);
        result.put("leftField",      leftField);
        result.put("comparisonType", comparisonType);
        result.put("use",            use);
        if (right != null) {
            result.put("right",             right);
            result.put("rightType",         DcsFileEditor.effectiveValueType(right, rightType));
            result.put("rightTypeInferred", rightType == null);
        }
        result.put("added",          added);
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
