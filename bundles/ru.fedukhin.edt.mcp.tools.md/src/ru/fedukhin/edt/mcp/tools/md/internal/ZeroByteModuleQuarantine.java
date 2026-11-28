package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.CoreException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ZeroByteModuleFix;

/** Перемещает подтверждённые пустые модули в каталог рядом с копией снимка, сохраняя их пути. */
public final class ZeroByteModuleQuarantine implements ZeroByteModuleFix {
    @Override public List<String> candidates(IProject project, Collection<String> added) throws ToolException {
        if (project.getLocation() == null) throw new ToolException("Недоступен локальный каталог проекта");
        try {
            return UnreferencedZeroModules.find(project.getLocation().toFile().toPath(), added);
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new ToolException("Не удалось проверить ссылки на пустые модули: " + e.getMessage(), e);
        }
    }

    @Override public List<String> quarantine(IProject project, List<String> proposed, Path destination) throws ToolException {
        if (proposed.isEmpty()) return List.of();
        var editors = new EditorBuffers();
        for (String path : proposed) {
            var owner = ModuleMarks.forModulePath(path).orElseThrow().mdoPath();
            editors.requireSaved(project.getFile(path));
            editors.requireSaved(project.getFile(owner));
        }
        var moved = new ArrayList<String>();
        var root = project.getLocation().toFile().toPath();
        try {
            project.getWorkspace().run((IWorkspaceRunnable) monitor -> {
                try {
                    if (!candidates(project, proposed).equals(proposed)) throw new IOException("Состав пустых модулей изменился");
                    Files.createDirectory(destination);
                    for (String key : proposed) {
                        Path from = root.resolve(key);
                        Path to = destination.resolve(key);
                        if (!to.normalize().startsWith(destination) || !Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)
                                || !from.toRealPath().equals(from) || Files.size(from) != 0) {
                            throw new IOException("Изменился файл " + key);
                        }
                        Files.createDirectories(to.getParent());
                        isolate(from, to);
                        moved.add(key);
                    }
                    project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
                } catch (Exception e) {
                    for (int i = moved.size() - 1; i >= 0; i--) {
                        String key = moved.get(i);
                        try { Files.copy(destination.resolve(key), root.resolve(key), StandardCopyOption.COPY_ATTRIBUTES); }
                        catch (IOException rollback) { e.addSuppressed(rollback); }
                    }
                    try { project.refreshLocal(IResource.DEPTH_INFINITE, null); }
                    catch (CoreException refresh) { e.addSuppressed(refresh); }
                    throw new CoreException(org.eclipse.core.runtime.Status.error("Перенос пустых модулей прерван. Каталог копии: "
                        + destination + ". " + e.getMessage(), e));
                }
            }, project, IWorkspace.AVOID_UPDATE, null);
        } catch (CoreException e) {
            throw new ToolException(e.getMessage(), e);
        }
        return List.copyOf(moved);
    }

    /** Сначала переносим исходник в том же каталоге. Копия снимка может находиться на другом томе. */
    private static void isolate(Path source, Path target) throws IOException {
        Path staged = Files.createTempFile(source.getParent(), ".mcp-repair-", ".tmp");
        boolean detached = false;
        try {
            Files.move(source, staged, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            detached = true;
            if (Files.size(staged) != 0) throw new IOException("Во время переноса изменился " + source);
            Files.copy(staged, target, StandardCopyOption.COPY_ATTRIBUTES);
            if (Files.size(target) != 0 || Files.mismatch(staged, target) != -1) throw new IOException("Не подтверждена копия " + source);
            Files.delete(staged);
        } catch (IOException | RuntimeException e) {
            try {
                if (detached) Files.move(staged, source);
                else Files.deleteIfExists(staged);
            } catch (IOException rollback) {
                e.addSuppressed(rollback);
                throw new IOException("Не удалось вернуть " + source + ". Исходник сохранён в " + staged, e);
            }
            throw e;
        }
    }

    @Override public void restore(IProject project, List<String> moved, Path quarantine) throws ToolException {
        var failures = new ArrayList<String>();
        for (String key : moved) {
            try {
                // Существующий файл мог появиться после переноса. Копия остаётся в карантине.
                Files.copy(quarantine.resolve(key), project.getLocation().toFile().toPath().resolve(key),
                    StandardCopyOption.COPY_ATTRIBUTES);
            } catch (IOException e) {
                failures.add(key + ": " + e.getMessage());
            }
        }
        try { project.refreshLocal(IResource.DEPTH_INFINITE, null); }
        catch (CoreException e) { failures.add(e.getMessage()); }
        if (!failures.isEmpty()) throw new ToolException("Не удалось полностью вернуть модули из " + quarantine
            + ": " + String.join(", ", failures));
    }
}
