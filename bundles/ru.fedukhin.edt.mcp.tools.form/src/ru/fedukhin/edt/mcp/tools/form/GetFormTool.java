package ru.fedukhin.edt.mcp.tools.form;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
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
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileReader;
import ru.fedukhin.edt.mcp.tools.form.internal.FormReader;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code get_form} — детальная информация о конкретной форме по FQN.
 *
 * <p>Args: {@code { project, fqn }}
 * <p>Result: {@code { fqn, name, title?, items[], tree[], attributes[], commands[], hasModule, modulePath? }}
 *
 * <p>fqn = {@code Catalog.X.Form.Y} или {@code CommonForm.Y}.
 *
 * <p>По умолчанию читает файл. Параметр source=model возвращает состояние BM в транзакции EDT.
 */
public final class GetFormTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final FormFileReader formFileReader;
    private final IBmModelManager bm;

    @Inject
    public GetFormTool(FormFileReader formFileReader, IBmModelManager bm) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), formFileReader, bm);
    }

    public GetFormTool(FormFileReader formFileReader) {
        this(formFileReader, null);
    }

    /** Test seam. */
    public GetFormTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileReader formFileReader) {
        this(rootSupplier, formFileReader, null);
    }

    public GetFormTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileReader formFileReader, IBmModelManager bm) {
        this.bm = bm;
        this.rootSupplier   = rootSupplier;
        this.formFileReader = formFileReader;
    }

    @Override public String name()        { return "get_form"; }
    @Override public String description() {
        return "Read form (disk by default)";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", Map.of("type", "string", "description", "EDT workspace project name"));
        properties.put("fqn",     Map.of("type", "string", "description", "Fully qualified metadata name"));
        properties.put("section", Map.of("type", "string", "enum", List.of("items", "attributes", "commands", "tree"),
            "description", "Return one form section, paged by offset and limit"));
        properties.put("source", ToolProperty.described(Map.of("type", "string", "enum", List.of("disk", "model")),
            "Read the saved form or the EDT model"));
        Paging.addSchema(properties);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project", "fqn"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String fqn         = requireString(args, "fqn");

        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }
        var parsed = MdFqnResolver.parse(fqn);
        if (parsed.formPath() == null) throw new ToolException("Ожидался FQN формы: " + fqn);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fqn", fqn);
        m.put("name", parsed.formName());
        String section = null;
        Paging paging = null;
        if (args.containsKey("section") || args.containsKey("offset") || args.containsKey("limit")) {
            Object selected = args.getOrDefault("section", "items");
            if (!(selected instanceof String key) || !List.of("items", "attributes", "commands", "tree").contains(key))
                throw new ToolException("section: items | attributes | commands | tree");
            section = key;
            paging = Paging.of(args, 100, 1000);
        }
        Object source = args.getOrDefault("source", "disk");
        if ("model".equals(source)) {
            m.putAll(new FormReader().snapshot(bm, project, fqn, section));
        } else if ("disk".equals(source)) {
            BmSyncWaiter.refresh(project);
            String formRel = MdFqnResolver.portable(parsed.formPath());
            IFile formFile = project.getFile(formRel);
            if (!formFile.exists()) throw new ToolException("Form.form not found at " + formRel);
            String title = formFileReader.readTitle(formFile);
            if (title != null && !title.isEmpty()) m.put("title", title);
            if (section == null || section.equals("items")) m.put("items", formFileReader.readItemsFlat(formFile));
            if (section == null || section.equals("tree")) m.put("tree", formFileReader.readItemsTree(formFile));
            if (section == null || section.equals("attributes")) m.put("attributes", formFileReader.readAttributes(formFile));
            if (section == null || section.equals("commands")) m.put("commands", formFileReader.readCommands(formFile));
        } else {
            throw new ToolException("source: disk | model");
        }

        String modulePath = MdFqnResolver.portable(parsed.formModulePath());
        IFile moduleFile  = project.getFile(modulePath);
        boolean hasModule = moduleFile != null && moduleFile.exists();
        m.put("hasModule", hasModule);
        if (hasModule) m.put("modulePath", modulePath);

        if (paging != null) m.putAll(paging.page(section, (List<?>) m.get(section)));
        return m;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) s;
    }
}
