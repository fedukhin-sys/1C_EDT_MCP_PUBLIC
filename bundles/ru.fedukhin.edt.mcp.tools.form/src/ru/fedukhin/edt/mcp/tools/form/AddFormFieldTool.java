package ru.fedukhin.edt.mcp.tools.form;

import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFieldExport;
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
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

/**
 * {@code add_form_field} — InputField bound to data path (Stage 8c).
 *
 * <p>Args: {@code { project, formFqn, name, dataPath, parentPath?, title? }}
 * <p>Result: {@code { formFqn, name, dataPath, parentPath, formPath }}
 *
 * <p>dataPath — путь к данным: {@code Объект.X} для атрибута объекта,
 * {@code Список.Период} для колонки таблицы, {@code МойРеквизит} для form
 * attribute. parentPath — путь через "/" к containing group, e.g.
 * {@code Страницы/Реквизиты}; {@code null} = root формы.
 */
public final class AddFormFieldTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final FormFileEditor           editor;

    private final FormFieldExport export;

    @Inject
    public AddFormFieldTool(FormFileEditor editor, FormFieldExport export) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor, export);
    }

    public AddFormFieldTool(FormFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    /** Test seam. */
    public AddFormFieldTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileEditor editor) {
        this(rootSupplier, editor, null);
    }

    public AddFormFieldTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileEditor editor, FormFieldExport export) {
        this.export = export;
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_form_field"; }
    @Override public String description() {
        return "Bind a field to dataPath. Boolean attributes use CheckBoxField. Names are unique across the form. "
             + "parentPath nests the field. Adopted forms check EDT export; generateProgrammaticField creates it in BSL.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",    ToolProperty.described(str, "EDT workspace project name"));
        props.put("formFqn",    ToolProperty.described(str, "Fully qualified form name"));
        props.put("name",       ToolProperty.described(str, "Name of the metadata item"));
        props.put("dataPath",   ToolProperty.described(str, "Form data path bound to the item"));
        props.put("parentPath", ToolProperty.described(str, "Parent item path in the form"));
        props.put("title",      ToolProperty.described(str, "Display title"));
        props.put("generateProgrammaticField", Map.of("type", "boolean", "description", "Generate the form field in BSL for an adopted form"));
        props.put("fieldType",  ToolProperty.described(Map.of("type", "string", "enum", List.of("InputField", "CheckBoxField")),
            "Kind of form field"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "formFqn", "name", "dataPath"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String formFqn     = requireString(args, "formFqn");
        String fieldName   = requireString(args, "name");
        String dataPath    = requireString(args, "dataPath");
        String parentPath  = args.get("parentPath") instanceof String s ? s : null;
        String title       = args.get("title")      instanceof String s ? s : null;
        String fieldType   = args.get("fieldType")  instanceof String s && !s.isEmpty() ? s : null;

        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        String formPath = AddFormAttributeTool.formFileRelPath(formFqn);
        IFile formFile = project.getFile(formPath);
        if (!formFile.exists()) {
            throw new ToolException("Form.form not found at '" + formPath + "'");
        }

        var spec = new FormFileEditor.FieldSpec(fieldName, dataPath, parentPath, title, fieldType);
        boolean adopted = formFile.getParent() != null && formFile.getParent().findMember("BaseForm/Form.form") != null;
        boolean programmatic = Boolean.TRUE.equals(args.get("generateProgrammaticField"));
        String modulePath = null;
        String handler = null;
        if (programmatic) {
            if (!adopted) throw new ToolException("Генерация поля при создании формы применяется к заимствованной форме");
            modulePath = formPath.substring(0, formPath.lastIndexOf('/') + 1) + "Module.bsl";
            handler = editor.addProgrammaticField(formFile, project.getFile(modulePath), spec);
        } else if (adopted) {
            if (export == null) throw new ToolException("Недоступна проверка экспорта заимствованной формы");
            editor.addCheckedField(formFile, spec, () -> export.skipsPath(project, formFqn, spec));
        } else {
            editor.addField(formFile, spec);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("formFqn",    formFqn);
        result.put("name",       fieldName);
        result.put("dataPath",   dataPath);
        result.put("parentPath", parentPath);
        result.put("formPath",   formPath);
        if (programmatic) {
            result.put("creationMode", "programmatic");
            result.put("modulePath", modulePath);
            result.put("handlerName", handler);
        } else {
            editor.reportModelState(project, formFqn, "FormField", fieldName, result);
        }
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) {
            if (programmatic) PostWriteMarkers.collect(formFile, project.getFile(modulePath), result);
            else PostWriteMarkers.collect(formFile, result);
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
}
