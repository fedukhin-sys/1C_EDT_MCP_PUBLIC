package ru.fedukhin.edt.mcp.tools.edt;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.version.IRuntimeVersionSupport;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.HashSet;
import org.eclipse.core.runtime.CoreException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;

public class ListProjectsTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    private final IV8ProjectManager projectManager;
    private final IRuntimeVersionSupport versionSupport;

    private final Supplier<IProject[]> workspaceProjects;

    @Inject
    public ListProjectsTool(IV8ProjectManager projectManager, IRuntimeVersionSupport versionSupport) {
        this(projectManager, versionSupport, () -> ResourcesPlugin.getWorkspace().getRoot().getProjects());
    }

    public ListProjectsTool(IV8ProjectManager projectManager, IRuntimeVersionSupport versionSupport,
                            Supplier<IProject[]> workspaceProjects) {
        this.workspaceProjects = workspaceProjects;
        this.projectManager = projectManager;
        this.versionSupport = versionSupport;
    }

    @Override public String name() { return "list_projects"; }
    @Override public String description() { return "List opened 1C projects in the workspace"; }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<String, Object>());
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public List<Map<String, Object>> call(Map<String, Object> args) throws ToolException {
        List<Map<String, Object>> out = new ArrayList<>();
        var registered = new HashSet<String>();
        for (IV8Project p : projectManager.getProjects()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", p.getProject().getName());
            registered.add(p.getProject().getName());
            entry.put("registered", true);
            entry.put("type", classify(p));
            entry.put("version", String.valueOf(versionSupport.getRuntimeVersion(p.getProject())));
            out.add(entry);
        }
        for (IProject project : workspaceProjects.get()) {
            if (!project.isOpen() || registered.contains(project.getName())) continue;
            try {
                String kind = unregisteredKind(project);
                if (kind == null) continue;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", project.getName());
                entry.put("type", kind);
                entry.put("version", null);
                entry.put("registered", false);
                out.add(entry);
            } catch (CoreException e) {
                if (project.isOpen()) throw new ToolException("Не удалось прочитать тип проекта " + project.getName(), e);
            }
        }
        return out;
    }

    private static String unregisteredKind(IProject project) throws CoreException {
        if (project.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")) return "external-object";
        if (project.hasNature("com._1c.g5.v8.dt.core.V8ExtensionNature")) return "extension";
        if (project.hasNature("com._1c.g5.v8.dt.core.V8ConfigurationNature")) return "configuration";
        return null;
    }

    private static String classify(IV8Project p) {
        if (p instanceof IConfigurationProject) return "configuration";
        if (p instanceof IExtensionProject) return "extension";
        if (p instanceof IExternalObjectProject) return "external-object";
        return "unknown";
    }
}
