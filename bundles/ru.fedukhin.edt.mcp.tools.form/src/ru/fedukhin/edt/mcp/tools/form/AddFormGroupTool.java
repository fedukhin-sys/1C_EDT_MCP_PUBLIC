package ru.fedukhin.edt.mcp.tools.form;

import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

/**
 * {@code add_form_group} — FormGroup типа Pages/Page/UsualGroup (Stage 8c).
 *
 * <p>Args: {@code { project, formFqn, name, groupType, parentPath?, title? }}
 * <p>Result: {@code { formFqn, name, groupType, parentPath, formPath }}
 *
 * <p>groupType:
 * <ul>
 *   <li>{@code Pages} — контейнер закладок (страниц).</li>
 *   <li>{@code Page} — одна закладка; парент обычно — Pages-группа.</li>
 *   <li>{@code UsualGroup} — обычная группа для группировки полей.</li>
 * </ul>
 */
public final class AddFormGroupTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final FormFileEditor           editor;

    @Inject
    public AddFormGroupTool(FormFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor);
    }

    public AddFormGroupTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileEditor editor) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
    }

    @Override public String name()        { return "add_form_group"; }
    @Override public String description() {
        return "Add a group under parentPath or at form root.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",    ToolProperty.described(str, "EDT workspace project name"));
        props.put("formFqn",    ToolProperty.described(str, "Fully qualified form name"));
        props.put("name",       ToolProperty.described(str, "Name of the metadata item"));
        props.put("groupType",  ToolProperty.described(Map.of("type", "string", "enum",
                List.of("Pages", "Page", "UsualGroup")), "Kind of form group"));
        props.put("parentPath", ToolProperty.described(str, "Parent item path in the form"));
        props.put("title",      ToolProperty.described(str, "Display title"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "formFqn", "name", "groupType"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String formFqn     = requireString(args, "formFqn");
        String groupName   = requireString(args, "name");
        String groupType   = requireString(args, "groupType");
        String parentPath  = args.get("parentPath") instanceof String s ? s : null;
        String title       = args.get("title")      instanceof String s ? s : null;

        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        String formPath = AddFormAttributeTool.formFileRelPath(formFqn);
        IFile formFile = project.getFile(formPath);
        if (!formFile.exists()) {
            throw new ToolException("Form.form not found at '" + formPath + "'");
        }

        editor.addGroup(formFile, new FormFileEditor.GroupSpec(
                groupName, groupType, parentPath, title));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("formFqn",    formFqn);
        result.put("name",       groupName);
        result.put("groupType",  groupType);
        result.put("parentPath", parentPath);
        result.put("formPath",   formPath);
        editor.reportModelState(project, formFqn, "FormGroup", groupName, result);
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(formFile, result);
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
