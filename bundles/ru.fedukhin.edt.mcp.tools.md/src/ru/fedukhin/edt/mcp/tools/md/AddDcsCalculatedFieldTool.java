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
 * {@code add_dcs_calculated_field} — добавить {@code <calculatedField>} в .dcs root.
 *
 * <p>Args: {@code { project, reportFqn, templateName?, dataPath, expression, title? }}.
 * <p>Result: {@code { reportFqn, templateName, dcsPath, dataPath, added }}.
 *
 * <p>Идемпотентно по {@code dataPath}.
 */
public final class AddDcsCalculatedFieldTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DcsFileEditor           editor;

    @Inject
    public AddDcsCalculatedFieldTool(DcsFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    public AddDcsCalculatedFieldTool(Supplier<IWorkspaceRoot> rootSupplier, DcsFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_dcs_calculated_field"; }
    @Override public String description() {
        return "Append a <calculatedField> to Template.dcs root. Args: reportFqn (Report/ExternalReport), "
             + "templateName (default 'ОсновнаяСхема'), dataPath, expression (1C calc formula), "
             + "title (optional ru-localized). Idempotent on dataPath.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",      ToolProperty.described(str, "EDT workspace project name"));
        props.put("reportFqn",    ToolProperty.described(str, "Fully qualified report or external report name"));
        props.put("templateName", ToolProperty.described(str, "Metadata template name"));
        props.put("dataPath",     ToolProperty.described(str, "Form data path bound to the item"));
        props.put("expression",   ToolProperty.described(str, "BSL expression"));
        props.put("title",        ToolProperty.described(str, "Display title"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "reportFqn", "dataPath", "expression"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName  = requireString(args, "project");
        String reportFqn    = requireString(args, "reportFqn");
        String dataPath     = requireString(args, "dataPath");
        String expression   = requireString(args, "expression");
        String title        = args.get("title") instanceof String s && !s.isEmpty() ? s : null;
        String templateName = args.get("templateName") instanceof String t && !t.isEmpty()
                ? t : "ОсновнаяСхема";

        IFile dcsFile = resolveDcs(rootSupplier.get(), projectName, reportFqn, templateName);
        boolean added = editor.addCalculatedField(dcsFile, dataPath, expression, title);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reportFqn",    reportFqn);
        result.put("templateName", templateName);
        result.put("dcsPath",      dcsFile.getProjectRelativePath().toString());
        result.put("dataPath",     dataPath);
        result.put("added",        added);
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(dcsFile, result);
        return result;
    }

    /**
     * Отказ «схемы нет» (dcs.7). Макет в вызове не запоминается, умолчание {@code ОсновнаяСхема} у каждого
     * инструмента своё: сообщение называет переданный макет и подсказывает параметр.
     */
    public static ToolException templateNotFound(String dcsRel, String templateName) {
        return new ToolException("Template.dcs not found at " + dcsRel + ": макет схемы '" + templateName
            + "' (аргумент templateName, умолчание 'ОсновнаяСхема', между вызовами не запоминается) не найден. "
            + "Передай в templateName имя макета, с которым создана схема (create_data_composition_schema), "
            + "или создай схему сначала");
    }

    static IFile resolveDcs(IWorkspaceRoot root, String projectName, String reportFqn,
                            String templateName) throws ToolException {
        var report = MdFqnResolver.report(reportFqn, templateName);
        IProject project = root.getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }
        BmSyncWaiter.refresh(project);
        String dcsRel = MdFqnResolver.portable(report.dcsPath());
        IFile dcsFile = project.getFile(dcsRel);
        if (!dcsFile.exists()) {
            throw AddDcsCalculatedFieldTool.templateNotFound(dcsRel, templateName);
        }
        return dcsFile;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
