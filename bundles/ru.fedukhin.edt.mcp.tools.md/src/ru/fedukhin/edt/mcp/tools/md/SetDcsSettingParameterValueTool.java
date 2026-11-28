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
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.DcsFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code set_dcs_setting_parameter_value} — переопределить значение параметра в settingsVariant.
 *
 * <p>Replace-or-add: если SettingsParameterValue с таким {@code parameterName} уже есть в
 * {@code <dcsset:dataParameters>}, обновляем его {@code <dcscor:value>}; иначе создаём новый.
 *
 * <p>Args: {@code { project, reportFqn, templateName?, variantName?, parameterName, value? }}.
 * <ul>
 *   <li>{@code variantName} — имя settingsVariant'а (default {@code "Основной"}).</li>
 *   <li>{@code parameterName} — имя параметра (должен соответствовать root {@code <parameter>}).</li>
 *   <li>{@code value} — текстовое значение; если опущен — {@code xsi:nil="true"} (untyped null).</li>
 *   <li>{@code valueType} — {@code xsi:type} значения; без него выводится по виду значения
 *       ({@code xs:boolean}, {@code xs:decimal}, {@code xs:dateTime}, иначе {@code xs:string}).</li>
 * </ul>
 *
 * <p>Result: {@code { ..., changed }} ({@code changed=true} всегда, т.к. либо update либо add).
 */
public final class SetDcsSettingParameterValueTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DcsFileEditor           editor;

    @Inject
    public SetDcsSettingParameterValueTool(DcsFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    public SetDcsSettingParameterValueTool(Supplier<IWorkspaceRoot> rootSupplier, DcsFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "set_dcs_setting_parameter_value"; }
    @Override public String description() {
        return "Set (or add) a SettingsParameterValue in a settingsVariant of Template.dcs. "
             + "Args: reportFqn (Report/ExternalReport), templateName (default 'ОсновнаяСхема'), "
             + "variantName (default 'Основной'), parameterName, value (optional — omitted ⇒ xsi:nil), "
             + "valueType (xsi:type of value, e.g. xs:string; default inferred: boolean, decimal, "
             + "dateTime, else string). Replace-or-add semantics.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("project",       ToolProperty.described(str, "EDT workspace project name"));
        props.put("reportFqn",     ToolProperty.described(str, "Fully qualified report or external report name"));
        props.put("templateName",  ToolProperty.described(str, "Metadata template name"));
        props.put("variantName",   ToolProperty.described(str, "Name of the DCS settings variant"));
        props.put("parameterName", ToolProperty.described(str, "DCS parameter name"));
        props.put("value",         ToolProperty.described(str, "Value to assign"));
        props.put("valueType",     ToolProperty.described(str, "1C value type"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "reportFqn", "parameterName"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName   = requireString(args, "project");
        String reportFqn     = requireString(args, "reportFqn");
        String parameterName = requireString(args, "parameterName");
        String templateName  = optString(args, "templateName", "ОсновнаяСхема");
        String variantName   = optString(args, "variantName",  "Основной");
        // value: present-and-string → value; present-as-null → null (xsi:nil); absent → null too.
        String value = args.containsKey("value") && args.get("value") instanceof String s ? s : null;
        String valueType = args.get("valueType") instanceof String t && !t.isEmpty() ? t : null;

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

        boolean changed = editor.setSettingsParameterValue(dcsFile, variantName, parameterName, value,
                                                       valueType);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reportFqn",     reportFqn);
        result.put("templateName",  templateName);
        result.put("dcsPath",       dcsRel);
        result.put("variantName",   variantName);
        result.put("parameterName", parameterName);
        result.put("changed",       changed);
        if (value != null) {
            result.put("valueType",         DcsFileEditor.effectiveValueType(value, valueType));
            result.put("valueTypeInferred", valueType == null);
        }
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
