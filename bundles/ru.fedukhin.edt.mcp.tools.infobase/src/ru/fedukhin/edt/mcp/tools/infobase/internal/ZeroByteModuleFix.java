package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Platform;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Проверка владельцев и открытых редакторов находится в бандле метаданных. */
public interface ZeroByteModuleFix {
    List<String> candidates(IProject project, Collection<String> added) throws ToolException;
    List<String> quarantine(IProject project, List<String> candidates, Path destination) throws ToolException;

    void restore(IProject project, List<String> moved, Path quarantine) throws ToolException;

    static ZeroByteModuleFix find() throws ToolException {
        var registry = Platform.getExtensionRegistry();
        var entries = registry == null ? null : registry.getConfigurationElementsFor(
            "ru.fedukhin.edt.mcp.tools.infobase.zeroByteModuleFix");
        if (entries == null || entries.length != 1) throw new ToolException("Проверка ссылок на модули EDT недоступна");
        try {
            return (ZeroByteModuleFix) entries[0].createExecutableExtension("class");
        } catch (CoreException | RuntimeException | LinkageError e) {
            throw new ToolException("Не удалось подключить проверку модулей EDT", e);
        }
    }
}
