package ru.fedukhin.edt.mcp.tools.quality.internal;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Читает состав подсистемы и её дочерних подсистем в одной транзакции. */
public final class MarkerSubsystem {
    private MarkerSubsystem() { }

    public static List<String> objects(IBmModelManager model, IProject project, String fqn) throws ToolException {
        String[] path = fqn.replace(".Subsystem.",".").split("\\.",-1);
        if (path.length == 0 || java.util.Arrays.stream(path).anyMatch(String::isBlank))
            throw new ToolException("Укажите имя или FQN подсистемы");
        int start = "Subsystem".equalsIgnoreCase(path[0]) ? 1 : 0;
        if (start == path.length || model == null) throw new ToolException("Подсистема недоступна: " + fqn);
        List<String> contents = model.executeReadOnlyTask(project, txn -> {
            if (!(txn.getTopObjectByFqn("Subsystem." + path[start]) instanceof Subsystem root)) return null;
            var selected = root;
            for (int i = start + 1; i < path.length; i++) {
                final String name = path[i];
                selected = selected.getSubsystems().stream().filter(s -> name.equalsIgnoreCase(s.getName())).findFirst().orElse(null);
                if (selected == null) return null;
            }
            return collect(selected);
        });
        if (contents == null) throw new ToolException("Не найден полный состав подсистемы " + fqn);
        return contents;
    }

    static List<String> collect(Subsystem root) {
        var pending = new ArrayDeque<Subsystem>();
        Set<Subsystem> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        var objects = new LinkedHashSet<String>();
        pending.add(root);
        while (!pending.isEmpty()) {
            var item = pending.removeFirst();
            if (!visited.add(item)) continue;
            pending.addAll(item.getSubsystems());
            for (var member : item.getContent()) {
                if (!(member instanceof IBmObject object) || object.eIsProxy()) return null;
                var owner = object.bmGetTopObject();
                if (owner == null || owner.bmGetFqn() == null) return null;
                objects.add(owner.bmGetFqn());
            }
        }
        return List.copyOf(objects);
    }
}
