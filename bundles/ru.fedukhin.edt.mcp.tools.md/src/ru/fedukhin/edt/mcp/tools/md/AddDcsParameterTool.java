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
 * {@code add_dcs_parameter} — Stage 8f sub-tool: добавить {@code <parameter>} в .dcs.
 *
 * <p>Args: {@code { project, reportFqn, templateName?, parameterName, valueType?, title? }}.
 * <ul>
 *   <li>{@code valueType} — XSD-имя ({@code xs:boolean}/{@code xs:string}/{@code xs:dateTime}/
 *       {@code xs:decimal}), {@code Date}/{@code DateTime} (пишутся как {@code xs:dateTime} с
 *       {@code DateQualifiers}) или ссылочный тип конфигурации ({@code CatalogRef.X}; пишется как
 *       {@code d4p1:CatalogRef.X} с {@code xmlns:d4p1}). Если пропущен — параметр untyped.</li>
 * </ul>
 *
 * <p>Result: {@code { reportFqn, templateName, dcsPath, parameterName, added }}.
 *
 * <p>Идемпотентно: параметр с таким именем не дублируется.
 */
public final class AddDcsParameterTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DcsFileEditor           editor;

    @Inject
    public AddDcsParameterTool(DcsFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    public AddDcsParameterTool(Supplier<IWorkspaceRoot> rootSupplier, DcsFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_dcs_parameter"; }
    @Override public String description() {
        return "Append a <parameter> to Template.dcs. Args: reportFqn (Report/ExternalReport), "
             + "templateName (default 'ОсновнаяСхема'), parameterName, valueType (xs:string/xs:decimal/"
             + "xs:boolean, Date/DateTime -> xs:dateTime, v8:StandardPeriod, or a config ref type like "
             + "CatalogRef.X), title (optional). Idempotent on parameterName.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",       ToolProperty.described(str, "EDT workspace project name"));
        props.put("reportFqn",     ToolProperty.described(str, "Fully qualified report or external report name"));
        props.put("templateName",  ToolProperty.described(str, "Metadata template name"));
        props.put("parameterName", ToolProperty.described(str, "DCS parameter name"));
        props.put("valueType",     ToolProperty.described(str, "1C value type"));
        props.put("title",         ToolProperty.described(str, "Display title"));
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
        String valueType     = args.get("valueType") instanceof String v && !v.isEmpty() ? v : null;
        String title         = args.get("title")     instanceof String t && !t.isEmpty() ? t : null;
        String templateName  = args.get("templateName") instanceof String n && !n.isEmpty()
                ? n : "ОсновнаяСхема";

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

        boolean added = editor.addParameter(dcsFile, parameterName, valueType, title);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reportFqn",     reportFqn);
        result.put("templateName",  templateName);
        result.put("dcsPath",       dcsRel);
        result.put("parameterName", parameterName);
        result.put("added",         added);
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
}
