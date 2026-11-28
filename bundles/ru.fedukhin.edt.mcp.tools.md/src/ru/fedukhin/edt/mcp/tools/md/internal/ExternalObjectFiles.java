package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** В проекте внешних объектов каждый владелец хранится в своей папке вместе с одноимённым .mdo. */
public final class ExternalObjectFiles {
    public record Owner(String kind, IFolder directory) {
        public String name() { return directory.getName(); }
        public String fqn() { return kind + "." + name(); }
    }

    private ExternalObjectFiles() {}

    public static Predicate<IProject> externalType(IV8ProjectManager manager) {
        return project -> manager.getProject(project) instanceof IExternalObjectProject;
    }

    public static boolean isExternalProject(IProject project, Predicate<IProject> externalType) {
        try {
            if (externalType.test(project)) return true;
        } catch (RuntimeException | LinkageError e) {
            // В старых версиях EDT или до регистрации проекта используем его структуру.
        }
        try {
            if (project.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")) return true;
        } catch (CoreException e) {
            // Манифест может ещё загружаться; остаётся файловый признак.
        }
        return MdFqnResolver.EXTERNAL_FOLDERS.values().stream().map(f -> project.getFolder("src/" + f))
            .anyMatch(folder -> folder != null && folder.exists());
    }

    public static List<Owner> list(IProject project, String filterKind) throws ToolException {
        List<Owner> owners = new ArrayList<>();
        for (var entry : MdFqnResolver.EXTERNAL_FOLDERS.entrySet()) {
            if (filterKind != null && !filterKind.equals(entry.getKey())) continue;
            var folder = project.getFolder("src/" + entry.getValue());
            if (folder == null || !folder.exists()) continue;
            try {
                for (var member : folder.members()) {
                    if (member instanceof IFolder object && object.getFile(object.getName() + ".mdo").exists()) {
                        owners.add(new Owner(entry.getKey(), object));
                    }
                }
            } catch (CoreException e) {
                throw new ToolException("Не удалось прочитать " + folder.getFullPath(), e);
            }
        }
        return owners;
    }
}
