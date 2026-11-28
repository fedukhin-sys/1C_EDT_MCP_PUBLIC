package ru.fedukhin.edt.mcp.tools.form;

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
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

/**
 * {@code add_form_attribute} — добавляет атрибут (FormAttribute) к существующей форме.
 *
 * <p>Args: {@code { project, formFqn, name, type, title?, main? }}
 * <p>Result: {@code { formFqn, name, type, formPath }}
 *
 * <p>Type-выражения:
 * <ul>
 *   <li>{@code String(50)} / {@code String} — строка с/без длины</li>
 *   <li>{@code Number(10,2)} / {@code Number} — число с precision/scale</li>
 *   <li>{@code Date} / {@code Date(DateTime)} — дата</li>
 *   <li>{@code Boolean}</li>
 *   <li>{@code CatalogRef.X}, {@code DocumentRef.X}, {@code EnumRef.X}, {@code CatalogObject.X}, etc.</li>
 * </ul>
 *
 * <p>Stage 8b v1: только добавление, никакой синхронизации с item-tree формы
 * (Stage 8c: add_form_field bound to attribute via dataPath).
 */
public final class AddFormAttributeTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final FormFileEditor           editor;

    @Inject
    public AddFormAttributeTool(FormFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    /** Test seam. */
    public AddFormAttributeTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_form_attribute"; }
    @Override public String description() {
        return "ValueTable/ValueTree use columns, ValueList uses itemTypes, DynamicList needs mainTable. replaceMain transfers the main flag.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> strType = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project", ToolProperty.described(strType, "EDT workspace project name"));
        props.put("formFqn", ToolProperty.described(strType, "Fully qualified form name"));
        props.put("name",    ToolProperty.described(strType, "Name of the metadata item"));
        props.put("type",    ToolProperty.described(strType, "1C type expression"));
        props.put("title",   ToolProperty.described(strType, "Display title"));
        props.put("columns", ToolProperty.described(Map.of("type", "array", "items", Map.of("type", "object",
                "properties", Map.of("name", strType, "type", strType, "title", strType),
                "required", List.of("name", "type"), "additionalProperties", false)), "Column definitions for the ValueTable or ValueTree"));
        props.put("itemTypes", ToolProperty.described(Map.of("type", "array", "items", strType),
            "Permitted 1C value types for a ValueList form attribute"));
        props.put("mainTable", ToolProperty.described(strType, "Table for the dynamic list"));
        props.put("main",    Map.of("type", "boolean", "description", "Designate the form attribute as the main attribute"));
        props.put("replaceMain", Map.of("type", "boolean", "description", "Permit replacing the existing main form attribute"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "formFqn", "name", "type"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String formFqn     = requireString(args, "formFqn");
        String attrName    = requireString(args, "name");
        String type        = requireString(args, "type");
        String title       = args.get("title") instanceof String s ? s : null;
        boolean main       = args.get("main") instanceof Boolean b && b;
        boolean replaceMain = args.get("replaceMain") instanceof Boolean b && b;

        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        String formPath = formFileRelPath(formFqn);
        IFile formFile = project.getFile(formPath);
        if (!formFile.exists()) {
            throw new ToolException("Form.form not found at '" + formPath
                    + "' — form may not exist or was created in a build prior to Stage 8a v3");
        }

        var columns = new java.util.ArrayList<FormFileEditor.ColumnSpec>();
        for (Object item : list(args, "columns")) {
            if (!(item instanceof Map<?, ?> column) || !(column.get("name") instanceof String name) || name.isBlank()
                    || !(column.get("type") instanceof String valueType) || valueType.isBlank()
                    || column.containsKey("title") && !(column.get("title") instanceof String)
                    || !java.util.Set.of("name", "type", "title").containsAll(column.keySet())) {
                throw new ToolException("Каждая колонка должна содержать name, type и необязательный title");
            }
            columns.add(new FormFileEditor.ColumnSpec(name, valueType, (String) column.get("title")));
        }
        var itemTypes = new java.util.ArrayList<String>();
        for (Object item : list(args, "itemTypes")) {
            if (!(item instanceof String value) || value.isBlank()) throw new ToolException("itemTypes должен содержать имена типов");
            itemTypes.add(value);
        }
        String mainTable = args.containsKey("mainTable") ? requireString(args, "mainTable") : null;
        editor.addAttribute(formFile, new FormFileEditor.AttributeSpec(attrName, type, title, main, replaceMain,
                columns, itemTypes, mainTable));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("formFqn",  formFqn);
        result.put("name",     attrName);
        result.put("type",     type);
        result.put("formPath", formPath);
        editor.reportModelState(project, formFqn, "FormAttribute", attrName, result);
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(formFile, result);
        return result;
    }

    /**
     * "Catalog.X.Form.Y" → "src/Catalogs/X/Forms/Y/Form.form".
     */
    static String formFileRelPath(String formFqn) throws ToolException {
        var form = MdFqnResolver.parse(formFqn);
        if (form.formPath() == null) throw new ToolException("Ожидается FQN формы: " + formFqn);
        return MdFqnResolver.portable(form.formPath());
    }

    private static List<?> list(Map<String, Object> args, String key) throws ToolException {
        if (!args.containsKey(key)) return List.of();
        if (args.get(key) instanceof List<?> values) return values;
        throw new ToolException(key + " должен быть массивом");
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
