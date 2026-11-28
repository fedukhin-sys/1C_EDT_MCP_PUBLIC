package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.designer.ssh.client.DesignerClientException;
import com._1c.g5.designer.ssh.client.IDesignerSession;
import com._1c.g5.designer.ssh.client.operation.IExtensionProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Установка и обратное чтение свойств конкретного расширения. */
public final class ExtensionProtections {
    private ExtensionProtections() { }

    public static void clearAndVerify(IDesignerSession session, String name) throws DesignerClientException {
        setAndVerify(session, name, false, false, null);
    }

    public static IExtensionProperties setAndVerify(IDesignerSession session, String name, Boolean safeMode,
                                                   Boolean protection, Boolean active) throws DesignerClientException {
        var properties = session.extensions().properties();
        var state = named(properties.get().extension(name).exec(), name);
        if (matches(state, safeMode, protection, active)) return state;
        var change = properties.set().extension(name);
        if (safeMode != null) change.safeMode(safeMode);
        if (protection != null) change.unsafeActionProtection(protection);
        if (active != null) change.active(active);
        change.exec();
        var updated = named(properties.get().extension(name).exec(), name);
        if (!matches(updated, safeMode, protection, active)) {
            throw new IllegalStateException("Агент не подтвердил свойства расширения " + name);
        }
        return updated;
    }

    private static boolean matches(IExtensionProperties value, Boolean safe, Boolean protection, Boolean active) {
        return (safe == null || safe == value.isSafeMode()) && (protection == null || protection == value.isUnsafeActionProtected())
            && (active == null || active == value.isActive());
    }

    static IExtensionProperties named(List<IExtensionProperties> values, String name) {
        if (values == null || values.size() != 1 || !name.equalsIgnoreCase(values.get(0).getName())) {
            throw new IllegalStateException("Агент не подтвердил имя расширения " + name);
        }
        return values.get(0);
    }

    public static Map<String, Object> describe(IExtensionProperties value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", value.getName());
        row.put("version", value.getVersion());
        row.put("active", value.isActive());
        row.put("safeMode", value.isSafeMode());
        row.put("unsafeActionProtection", value.isUnsafeActionProtected());
        row.put("hashSum", value.getHashSum());
        return row;
    }
}
