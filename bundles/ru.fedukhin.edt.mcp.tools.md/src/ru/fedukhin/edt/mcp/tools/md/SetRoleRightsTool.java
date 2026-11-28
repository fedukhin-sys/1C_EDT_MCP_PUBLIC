package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.rights.IRightInfosService;
import com._1c.g5.wiring.ServiceAccess;
import com._1c.g5.v8.dt.core.naming.ISymbolicNameService;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import com._1c.g5.v8.dt.rights.model.RightsPackage;
import jakarta.inject.Inject;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.DefaultRoleRights;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectLocator;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.MdNames;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRights;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRightsEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

/** Проверяет запрос по правам реального объекта в EDT и сохраняет результат одной записью. */
public final class SetRoleRightsTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final IBmModelManager models;

    private final IConfigurationProvider configurations;
    private final IV8ProjectManager projects;

    @Inject public SetRoleRightsTool(IBmModelManager models, IConfigurationProvider configurations,
            IV8ProjectManager projects) {
        this.models = models;
        this.projects = projects;
        this.configurations = configurations;
    }

    @Override public String name() { return "set_role_rights"; }
    @Override public String description() { return "Set named rights on a role object. Omitted rights and RLS stay in place."; }

    @Override public Map<String, Object> inputSchema() {
        var string = Map.of("type", "string");
        var bool = Map.of("type", "boolean");
        return Map.of("type", "object", "properties", Map.of(
                "project", ToolProperty.described(string, "EDT workspace project name"),
                "role", ToolProperty.described(string, "Name of the role whose rights will change"),
                "object", ToolProperty.described(string, "Fully qualified metadata object to grant rights on"),
                "rights", ToolProperty.described(Map.of("type", "object", "minProperties", 1, "additionalProperties", bool),
                    "Rights and their assigned boolean values"),
                "conditions", ToolProperty.described(Map.of("type", "object", "additionalProperties", string),
                    "Record-level restrictions by right"),
                "setForNewObjects", ToolProperty.described(bool, "Default rights for newly added objects")),
                "required", List.of("project", "role", "object", "rights"), "additionalProperties", false);
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        if (!(args.get("project") instanceof String name) || name.isBlank()
                || !(args.get("role") instanceof String role)
                || !(args.get("object") instanceof String object) || object.isBlank()
                || !(args.get("rights") instanceof Map<?, ?> rights)) {
            throw new ToolException("Укажите project, role, object и rights");
        }
        if (args.containsKey("setForNewObjects") && !(args.get("setForNewObjects") instanceof Boolean)) {
            throw new ToolException("setForNewObjects требует true или false");
        }
        String roleName = role.startsWith("Role.") ? role.substring(5) : role;
        MdNames.requireValid(roleName);
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (!project.isAccessible()) throw new ToolException("Проект не открыт: " + name);
        var folder = project.getFolder("src/Roles/" + roleName);
        var metadata = folder.getFile(roleName + ".mdo");
        var file = folder.getFile(RoleRights.FILE_NAME);
        var config = project.getFile("src/Configuration/Configuration.mdo");
        return FileEditLocks.withLocks(List.of(config, metadata, file), () -> {
            if (!metadata.exists() || !file.exists()) throw new ToolException("Не найдена роль или её файл прав: " + roleName);
            EditGate.forModel(models).requireEditable(project, "Role." + roleName);
            var buffers = new EditorBuffers();
            buffers.requireSaved(config);
            buffers.requireSaved(metadata);
            buffers.requireSaved(file);
            Set<String> allowed = allowedRights(project, object, roleName,
                    args.get("conditions") instanceof Map<?, ?> conditions && !conditions.isEmpty());
            var doc = XmlFiles.read(file);
            var result = RoleRightsEditor.apply(doc, object, allowed, rights, args.get("conditions"),
                    (Boolean) args.get("setForNewObjects"));
            if (result.changed()) {
                XmlFiles.write(file, doc, false);
                if (!XmlFiles.sameContent(doc, XmlFiles.read(file))) throw new ToolException("EDT не подтвердил запись прав роли");
            }
            return Map.of("role", roleName, "object", object, "changed", result.changed(),
                    "rights", result.rights(), "conditions", result.conditions());
        });
    }

    private Set<String> allowedRights(IProject project, String object, String roleName, boolean hasConditions) throws ToolException {
        var service = ServiceAccess.get(IRightInfosService.class);
        if (service == null) throw new ToolException("EDT не предоставил сервис допустимых прав объектов");
        ToolException[] invalid = new ToolException[1];
        Set<String> result = models.executeReadOnlyTask(project, (IBmSingleNamespaceTask<Set<String>>) tx -> {
            EObject target;
            try {
                target = tx.getTopObjectByFqn(object);
                if (target == null) {
                    var names = ServiceAccess.get(ISymbolicNameService.class);
                    if (names == null) throw new ToolException("EDT не предоставила сервис имён объектов прав");
                    var uri = names.convertSymbolicNameToUri(object,
                            RightsFactory.eINSTANCE.createObjectRights(),
                            RightsPackage.Literals.OBJECT_RIGHTS__OBJECT,
                            "Role." + roleName, models.getModel(project).getEngine(), projects.getProject(project).getVersion());
                    target = uri == null ? null : tx.getObjectByUri(uri);
                }
                if (target == null || target.eIsProxy()) return null;
                if (target instanceof com._1c.g5.v8.dt.metadata.mdclass.Configuration cfg
                        && !object.equalsIgnoreCase("Configuration." + cfg.getName())) return null;
                if (hasConditions && (!(target instanceof com._1c.g5.v8.bm.core.IBmObject)
                        || target instanceof com._1c.g5.v8.dt.metadata.mdclass.Constant)) {
                    throw new ToolException("EDT не поддерживает RLS для " + object);
                }
                var config = MdObjectLocator.configuration(tx, project, configurations);
                if (config.getObjectBelonging() == ObjectBelonging.ADOPTED
                        && config.getDefaultRoles().stream().anyMatch(role -> roleName.equalsIgnoreCase(role.getName()))) {
                    DefaultRoleRights.requireOwn(target, roleName);
                }
            } catch (ToolException e) {
                invalid[0] = e;
                return null;
            }
            var names = new LinkedHashSet<String>();
            for (var right : service.getRights(target)) names.add(right.getName());
            return names;
        });
        if (invalid[0] != null) throw invalid[0];
        if (result == null) throw new ToolException("Объект отсутствует в модели проекта: " + object);
        if (result.isEmpty()) throw new ToolException("EDT не предусматривает прав для " + object);
        return result;
    }
}
