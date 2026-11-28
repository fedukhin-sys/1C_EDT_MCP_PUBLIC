package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.w3c.dom.Element;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.NestedAdoption;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

/** Сопоставляет владельца модуля и его форму по UUID исходного объекта. */
public final class AdoptedModules {
    private static final java.util.regex.Pattern INTERCEPTOR = java.util.regex.Pattern.compile(
        "(?iu)^\\s*&(?:Перед|После|Вместо|ИзменениеИКонтроль|Before|After|Around|ChangeAndValidate)"
            + "\\s*\\(\\s*\"([\\p{L}_][\\p{L}\\p{N}_]*)\"\\s*\\)\\s*$");

    public static String interceptedName(String annotation) {
        var match = INTERCEPTOR.matcher(annotation);
        return match.matches() ? match.group(1) : null;
    }

    private AdoptedModules() { }

    public static List<IFile> copies(IFile module, Set<IProject> projects, IProgressMonitor monitor)
            throws CoreException, ToolException {
        var result = new ArrayList<IFile>();
        var path = module.getProjectRelativePath();
        if (projects.size() < 2 || path.segmentCount() < 4 || !"src".equals(path.segment(0))) return result;
        var ownerPath = path.uptoSegment(3);
        var owner = module.getProject().getFile(ownerPath.append(path.segment(2) + ".mdo"));
        if (!owner.isAccessible()) return result;
        var base = XmlFiles.read(owner).getDocumentElement();
        for (var project : projects) {
            if (project.equals(module.getProject())) continue;
            var folder = project.getFolder(path.uptoSegment(2));
            if (!folder.isAccessible()) continue;
            for (var item : folder.members()) {
                if (monitor.isCanceled() || Thread.currentThread().isInterrupted()) return result;
                if (!(item instanceof IContainer directory)) continue;
                var candidate = directory.getFile(new org.eclipse.core.runtime.Path(item.getName() + ".mdo"));
                if (!candidate.isAccessible()) continue;
                var copy = XmlFiles.read(candidate).getDocumentElement();
                if (!NestedAdoption.sameSource(copy, base)) continue;
                var relative = copiedPath(base, copy, path.removeFirstSegments(3));
                if (relative == null) continue;
                var file = directory.getFile(relative);
                if (file.isAccessible()) result.add(file);
            }
        }
        return result;
    }

    public static IPath copiedPath(Element base, Element copy, IPath relative) {
        if (!"Forms".equals(relative.segment(0)) || relative.segmentCount() < 3) return relative;
        var baseForms = base.getElementsByTagName("forms");
        var copyForms = copy.getElementsByTagName("forms");
        for (int i = 0; i < baseForms.getLength(); i++) {
            var form = (Element)baseForms.item(i);
            if (!relative.segment(1).equals(name(form))) continue;
            for (int j = 0; j < copyForms.getLength(); j++) {
                var other = (Element)copyForms.item(j);
                if (NestedAdoption.sameSource(other, form) && name(other) != null)
                    return relative.uptoSegment(1).append(name(other)).append(relative.removeFirstSegments(2));
            }
        }
        return null;
    }

    private static String name(Element element) {
        var names = element.getElementsByTagName("name");
        return names.getLength() == 0 ? null : names.item(0).getTextContent();
    }
}
