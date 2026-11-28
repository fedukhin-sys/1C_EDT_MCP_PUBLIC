package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;

/** Проверяет локальные роли расширения для собственных объектов, которым EDT определяет права. */
public final class ExtensionRoleCoverage {
    private ExtensionRoleCoverage() { }

    public static List<String> warnings(Set<String> refs, Function<String, EObject> resolve,
            Function<EObject, Set<String>> availableRights, long deadline) {
        Set<EObject> covered = new HashSet<>();
        var automatic = new ArrayList<Map<EObject, Set<String>>>();
        for (String fqn : refs) {
            if (!fqn.startsWith("Role.")) continue;
            if (expired(deadline)) return List.of("Не завершена проверка прав объектов расширения");
            if (!(resolve.apply(fqn) instanceof Role role) || !(role.getRights() instanceof RoleDescription desc)) {
                return List.of("EDT не предоставил описание прав " + fqn + " для проверки новых объектов");
            }
            var denied = new HashMap<EObject, Set<String>>();
            if (desc.isSetForNewObjects()) automatic.add(denied);
            for (var row : desc.getRights()) {
                if (expired(deadline)) return List.of("Не завершена проверка прав объектов расширения");
                var target = row.getObject();
                if (target == null || target.eIsProxy()) return List.of("Не разрешена ссылка в правах " + fqn);
                for (var right : row.getRights()) {
                    if (right.getValue() != RightValue.UNSET) covered.add(target);
                    else if (desc.isSetForNewObjects() && right.getRight() != null) {
                        denied.computeIfAbsent(target, key -> new HashSet<>()).add(right.getRight().getName());
                    }
                }
            }
        }
        var uncovered = new TreeSet<String>();
        for (String fqn : refs) {
            if (expired(deadline)) return List.of("Не завершена проверка прав объектов расширения");
            var obj = resolve.apply(fqn);
            if (obj instanceof MdObject md && !(md instanceof Role) && !md.eIsProxy()
                    && md.getObjectBelonging() != ObjectBelonging.ADOPTED && !covered.contains(md)) {
                Set<String> rights = availableRights.apply(md);
                if (!rights.isEmpty() && automatic.stream().allMatch(role ->
                        role.getOrDefault(md, Set.of()).containsAll(rights))) uncovered.add(fqn);
            }
        }
        if (uncovered.isEmpty()) return List.of();
        return List.of("Собственные объекты без разрешающих прав в ролях расширения (" + uncovered.size() + "): "
                + String.join(", ", uncovered.stream().limit(20).toList())
                + ". Проверьте доступ обычного пользователя с учётом ролей основной конфигурации.");
    }

    private static boolean expired(long deadline) {
        return Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0;
    }
}
