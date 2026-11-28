package ru.fedukhin.edt.mcp.tools.testrun.internal;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

/** Читает свойство только для того расширения, которому адресован селектор теста. */
public final class TestExtensionMode {
    private final IV8ProjectManager projects;
    private final ThickClientOps operations;

    @Inject public TestExtensionMode(IV8ProjectManager projects, ThickClientOps operations) {
        this.projects = projects;
        this.operations = operations;
    }

    public boolean confirmedSafe(IProject project, InfobaseReference ref, IProgressMonitor monitor) {
        try {
            if (!(projects.getProject(project) instanceof IExtensionProject extension)) return false;
            String name = InfobaseTargets.extensionName(extension);
            return name != null && operations.activeSafeExtension(extension.getParentProject(), ref, monitor, name);
        } catch (OperationCanceledException e) {
            throw e;
        } catch (ToolException | RuntimeException | LinkageError unavailable) {
            // Отсутствие сведений не даёт оснований для диагноза.
            return false;
        }
    }
}
