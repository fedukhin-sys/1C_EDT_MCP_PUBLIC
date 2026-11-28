package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.wiring.ServiceAccess;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Set;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.emf.common.util.URI;

/** Область источников включает EDT-зависимости и обычные ссылки Eclipse-проектов. */
public record BslReferenceScope(Set<URI> sources, boolean widened) {
    public static Set<IProject> projects(IProject base) throws CoreException {
        var pending = new ArrayDeque<IProject>();
        var result = new LinkedHashSet<IProject>();
        var manager = ServiceAccess.get(IV8ProjectManager.class);
        var dependents = manager.getProjects(IDependentProject.class);
        pending.add(base);
        while (!pending.isEmpty()) {
            var project = pending.removeFirst();
            if (!project.isAccessible() || !result.add(project)) continue;
            for (var linked : project.getReferencingProjects()) pending.add(linked);
            for (var linked : dependents) if (project.equals(linked.getParentProject())) pending.add(linked.getProject());
        }
        return result;
    }

    public static BslReferenceScope select(Iterable<URI> descriptions, Set<String> projects) {
        var all = new LinkedHashSet<URI>();
        var selected = new LinkedHashSet<URI>();
        boolean unknown = projects.isEmpty();
        for (var uri : descriptions) {
            all.add(uri);
            if (uri.isPlatformResource() && uri.segmentCount() >= 2) {
                if (projects.contains(URI.decode(uri.segment(1)))) selected.add(uri);
            } else if (!uri.isPlatformPlugin() && !"classpath".equals(uri.scheme()) && !"java".equals(uri.scheme())) {
                unknown = true;
            }
        }
        return new BslReferenceScope(unknown ? all : selected, unknown);
    }
}
