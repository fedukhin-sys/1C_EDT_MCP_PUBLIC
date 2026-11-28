package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.BmReadiness;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.DefaultRoleRights;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.MdNames;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectLocator;

/** Заменяет список основных ролей конфигурации одной операцией модели. */
public final class SetDefaultRolesTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final BmPersistentExecutor executor;
    private final IConfigurationProvider configurations;

    @Inject public SetDefaultRolesTool(BmPersistentExecutor executor, IConfigurationProvider configurations) {
        this.executor = executor;
        this.configurations = configurations;
    }

    @Override public String name() { return "set_default_roles"; }
    @Override public String description() { return "Replace configuration default roles."; }

    @Override public Map<String, Object> inputSchema() {
        var text = Map.of("type", "string");
        return Map.of("type", "object", "properties", Map.of("project", ToolProperty.described(text, "EDT workspace project name"),
                "roles", ToolProperty.described(Map.of("type", "array", "items", text, "uniqueItems", true), "Names of default roles")),
                "required", List.of("project", "roles"), "additionalProperties", false);
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        if (!(args.get("project") instanceof String name) || name.isBlank()
                || !(args.get("roles") instanceof List<?> roles)) {
            throw new ToolException("Укажите проект и список ролей");
        }
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (!project.isAccessible()) throw new ToolException("Проект не открыт: " + name);
        var file = project.getFile("src/Configuration/Configuration.mdo");
        return FileEditLocks.withLock(file, () -> {
            executor.requireEditable(project, "Configuration");
            new EditorBuffers().requireSaved(file);
            var started = new AtomicBoolean();
            try {
                boolean changed = executor.execute(project, "MCP set_default_roles", tx -> {
                    started.set(true);
                    try {
                        return replace(MdObjectLocator.configuration(tx, project, configurations), roles);
                    } catch (ToolException e) {
                        throw new IllegalArgumentException(e.getMessage(), e);
                    }
                });
                return Map.of("project", name, "roleCount", roles.size(), "changed", changed);
            } catch (RuntimeException e) {
                var refusal = BmReadiness.refusal(name, e, started.get());
                if (refusal != null) throw refusal;
                throw new ToolException("Не удалось изменить основные роли: " + EdtErrorChain.rootMessage(e), e);
            }
        });
    }

    /** Сначала проверяет все ссылки, затем изменяет список с сохранением порядка. */
    public static boolean replace(Configuration cfg, List<?> requested) throws ToolException {
        var names = new LinkedHashSet<String>();
        for (Object item : requested) {
            if (!(item instanceof String text)) throw new ToolException("Имя роли должно быть строкой");
            String name = text.startsWith("Role.") ? text.substring(5) : text;
            MdNames.requireValid(name);
            if (!names.add(name.toLowerCase(Locale.ROOT))) throw new ToolException("Роль указана дважды: " + name);
        }
        var found = new LinkedHashMap<String, Role>();
        if (!names.isEmpty()) {
            for (Role role : cfg.getRoles()) {
                if (role.getName() == null || role.eIsProxy()) continue;
                String key = role.getName().toLowerCase(Locale.ROOT);
                if (names.contains(key)) found.put(key, role);
            }
        }
        var result = new ArrayList<Role>(names.size());
        for (String name : names) {
            Role role = found.get(name);
            if (role == null) throw new ToolException("Роль отсутствует в конфигурации: " + name);
            result.add(role);
        }
        var defaults = cfg.getDefaultRoles();
        boolean changed = !defaults.equals(result);
        if (cfg.getObjectBelonging() == ObjectBelonging.ADOPTED) {
            for (Role role : result) DefaultRoleRights.validate(role);
            if (cfg.getExtension() == null) {
                cfg.setExtension(MdClassExtensionFactory.eINSTANCE.createConfigurationExtension());
            }
            if (!(cfg.getExtension() instanceof ConfigurationExtension ext)) {
                throw new ToolException("Ожидается описание расширения конфигурации");
            }
            if (ext.getDefaultRoles() != MdPropertyState.EXTENDED) {
                ext.setDefaultRoles(MdPropertyState.EXTENDED);
                changed = true;
            }
        }
        if (!defaults.equals(result)) {
            defaults.clear();
            defaults.addAll(result);
        }
        return changed;
    }
}
