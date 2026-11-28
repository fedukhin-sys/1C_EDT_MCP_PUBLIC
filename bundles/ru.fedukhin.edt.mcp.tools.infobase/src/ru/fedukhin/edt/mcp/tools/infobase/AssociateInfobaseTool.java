package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseGuard;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

public class AssociateInfobaseTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final InfobaseRegistry registry;
    private final IInfobaseAssociationManager assoc;
    private final BranchContext branch;
    private final IV8ProjectManager projects;
    private final ThickClientOps ops;

    @Inject
    public AssociateInfobaseTool(InfobaseRegistry registry, IInfobaseAssociationManager assoc, BranchContext branch,
                                 IV8ProjectManager projects, ThickClientOps ops) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), registry, assoc, branch, projects, ops);
    }

    /** Test seam: без контекстов веток (проект без git). */
    public AssociateInfobaseTool(Supplier<IWorkspaceRoot> rootSupplier,
                                 InfobaseRegistry registry,
                                 IInfobaseAssociationManager assoc) {
        this(rootSupplier, registry, assoc, BranchContext.none());
    }

    public AssociateInfobaseTool(Supplier<IWorkspaceRoot> rootSupplier,
                                 InfobaseRegistry registry,
                                 IInfobaseAssociationManager assoc,
                                 BranchContext branch) {
        this(rootSupplier, registry, assoc, branch, null, null);
    }

    public AssociateInfobaseTool(Supplier<IWorkspaceRoot> rootSupplier, InfobaseRegistry registry,
                                 IInfobaseAssociationManager assoc, BranchContext branch,
                                 IV8ProjectManager projects, ThickClientOps ops) {
        this.projects = projects;
        this.ops = ops;
        this.rootSupplier = rootSupplier;
        this.registry = registry;
        this.assoc = assoc;
        this.branch = branch;
    }

    @Override public String name() { return "associate_infobase"; }
    @Override public String description() {
        return "Associate a project with an infobase (optionally as default). The default is written to the context of "
             + "the project's current git branch; if the branch cannot be determined the call is refused. "
             + "Idempotent; does not remove associations.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> proj = new LinkedHashMap<>(); proj.put("type", "string");
        Map<String, Object> ib = new LinkedHashMap<>(); ib.put("type", "string");
        Map<String, Object> def = new LinkedHashMap<>(); def.put("type", "boolean");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", ToolProperty.described(proj, "EDT workspace project name"));
        properties.put("infobase", ToolProperty.described(ib, "Name of the infobase registered in EDT"));
        properties.put("setDefault", ToolProperty.described(def, "Set the new form as the owner’s default form"));
        properties.put("user", Map.of("type", "string", "description", "1C infobase user"));
        properties.put("password", ToolProperty.described(Map.of("type", "string", "writeOnly", true), "Password for the infobase user"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project", "infobase"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String projectName = CreateInfobaseTool.stringArg(args, "project");
        String infobaseName = CreateInfobaseTool.stringArg(args, "infobase");
        Object sd = args == null ? null : args.get("setDefault");
        boolean setDefault = sd instanceof Boolean ? (Boolean) sd : true;

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not open");
        }
        InfobaseReference ref = registry.findByName(infobaseName).orElseThrow(() ->
            new ToolException("infobase '" + infobaseName + "' not found"));

        // Связи живут по контекстам (git-ветка проекта). Запись «основной» в пустой контекст ушла бы в контекст по
        // умолчанию, а не в ветку проекта: деплой потом пошёл бы в базу не той ветки. Ветку не определили - отказ.
        BranchContext.Current current = branch.current(project);
        if (current.problem() != null) {
            throw new ToolException("связь проекта '" + projectName + "' с базой '" + infobaseName + "' не записана: "
                + current.problem() + ". Запись в контекст по умолчанию могла бы уйти не в ту ветку; повторите, когда "
                + "проект будет полностью загружен");
        }
        String user = args.get("user") instanceof String value ? value : null;
        String password = args.get("password") instanceof String value ? value : null;
        if (password != null && (user == null || user.isBlank())) {
            throw new ToolException("параметр password требует имя пользователя базы в user");
        }

        if (projects != null && projects.getProject(project) instanceof IDependentProject dependent) {
            IProject parent = dependent.getParentProject();
            if (parent != null && parent.isOpen()) {
                var parentBranch = branch.current(parent);
                if (parentBranch.problem() != null) throw new ToolException(parentBranch.problem());
                var inherited = InfobaseGuard.associatedNames(assoc, parent, parentBranch);
                var own = InfobaseGuard.associatedNames(assoc, project, current);
                if (own.isPresent() && own.get().isEmpty()
                        && inherited.isPresent() && inherited.get().contains(infobaseName)) {
                    var association = InfobaseTargets.association(assoc, parent, parentBranch);
                    var selected = association == null ? null : association.getDefaultInfobase();
                    boolean isDefault = selected != null && infobaseName.equals(selected.getName());
                    if (setDefault && !isDefault) {
                        throw new ToolException("База '" + infobaseName + "' связана с родительским проектом '"
                            + parent.getName() + "'. Чтобы назначить её основной для всех зависимых проектов, "
                            + "вызовите associate_infobase для родительского проекта или передайте setDefault=false");
                    }
                    if (user != null && !user.isBlank()) ops.storeCredentials(ref, user, password);
                    return Map.of("project", projectName, "infobase", infobaseName, "inherited", true,
                        "via", parent.getName(), "context", parentBranch.label(), "default", isDefault);
                }
            }
        }
        if (user != null && !user.isBlank()) ops.storeCredentials(ref, user, password);
        try {
            assoc.associate(project, ref, BranchContext.settings(current));
            if (setDefault) {
                assoc.setDefaultInfobase(project, ref, current.context());
            }
        } catch (InfobaseAssociationException e) {
            throw new ToolException("association failed: " + e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new ToolException("основная база не назначена: база '" + infobaseName + "' не найдена среди связей проекта '"
                + projectName + "' в контексте " + current.label() + " (" + e.getMessage() + "). Связь могла быть записана "
                + "без назначения основной: проверьте get_project и повторите associate_infobase", e);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("project", projectName);
        out.put("infobase", infobaseName);
        out.put("default", setDefault);
        out.put("context", current.label());
        if (current.note() != null) {
            out.put("contextNote", current.note());
        }
        return out;
    }
}
