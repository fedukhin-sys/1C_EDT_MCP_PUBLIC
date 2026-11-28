package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

/** {@code refreshLocal} проекта с пределом, монитором отмены и сбором того, что он увидел изменённым. */
public final class ProjectRefresh {

    static final int MAX_CHANGED = 50;

    private ProjectRefresh() {}

    /**
     * @param monitor монитор отмены; {@code null} — отмены нет
     * @param limitMs предел: файловая система не должна подвешивать вызов. Не уложились — запись в {@code warnings}
     * @return пути файлов своего проекта, не больше {@link #MAX_CHANGED}
     * @throws OperationCanceledException отменено монитором
     */
    public static List<String> run(IProject project, IProgressMonitor monitor, long limitMs, List<String> warnings)
            throws CoreException {
        List<String> changed = java.util.Collections.synchronizedList(new ArrayList<>());
        IWorkspace workspace = project.getWorkspace();
        IResourceChangeListener listener = event -> {
            // POST_CHANGE приходит и по чужим проектам рабочей области: берём только поддерево своего
            IResourceDelta all = event.getDelta();
            IResourceDelta own = all == null || project.getFullPath() == null ? null
                : all.findMember(project.getFullPath());
            collect(own, changed);
        };
        if (workspace != null) workspace.addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
        long deadline = System.currentTimeMillis() + limitMs;
        IProgressMonitor limited = new NullProgressMonitor() {
            @Override public boolean isCanceled() {
                return super.isCanceled() || (monitor != null && monitor.isCanceled())
                    || System.currentTimeMillis() > deadline;
            }
        };
        try {
            project.refreshLocal(IResource.DEPTH_INFINITE, limited);
        } catch (OperationCanceledException e) {
            if (monitor != null && monitor.isCanceled()) throw e;
            // предел вышел: идём с тем, что успело подтянуться, но молча это нельзя (A17)
            warnings.add("refreshLocal проекта " + project.getName() + " не уложился в " + limitMs / 1000
                + " с: правки мимо EDT могли не попасть в деплой");
        } finally {
            if (workspace != null) workspace.removeResourceChangeListener(listener);
        }
        synchronized (changed) {
            return new ArrayList<>(changed);
        }
    }

    private static void collect(IResourceDelta delta, List<String> out) {
        if (delta == null) return;
        try {
            delta.accept(d -> {
                if (out.size() < MAX_CHANGED && d.getResource() != null
                    && d.getResource().getType() == IResource.FILE) {
                    out.add(d.getFullPath().toString());
                }
                return true;
            });
        } catch (CoreException e) {
            // перечень изменений — справочный, на деплой не влияет
        }
    }
}
