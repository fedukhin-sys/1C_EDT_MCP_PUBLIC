package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Платформа запрещает явные права основной роли расширения на заимствованный объект. */
public final class DefaultRoleRights {
    private DefaultRoleRights() { }

    public static void validate(Role role) throws ToolException {
        if (!(role.getRights() instanceof RoleDescription rights)) return;
        for (var entry : rights.getRights()) {
            if (!entry.getRights().isEmpty()) requireOwn(entry.getObject(), role.getName());
        }
    }

    public static void requireOwn(EObject target, String role) throws ToolException {
        if (target == null || target.eIsProxy()) throw new ToolException("Не удалось определить объект прав роли " + role);
        for (EObject object = target; object != null; object = object.eContainer()) {
            if (object instanceof MdObject md) {
                if (md.getObjectBelonging() == ObjectBelonging.ADOPTED) {
                    throw new ToolException("Основная роль расширения " + role
                            + " не может задавать права на заимствованный объект. Используйте для него отдельную роль.");
                }
                return;
            }
        }
    }
}
