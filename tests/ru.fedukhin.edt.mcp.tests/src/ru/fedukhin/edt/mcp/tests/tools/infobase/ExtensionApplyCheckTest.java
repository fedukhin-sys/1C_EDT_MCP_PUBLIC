package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.core.jobs.StepStatus;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ExtensionApplyCheck;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

public class ExtensionApplyCheckTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final ThickClientOps ops = mock(ThickClientOps.class);
    private final InfobaseTargets targets = mock(InfobaseTargets.class);
    private final ExtensionApplyCheck check = new ExtensionApplyCheck(ops, targets);
    private final InfobaseReference ref = mock(InfobaseReference.class);
    private final JobContext ctx = mock(JobContext.class);
    private final NullProgressMonitor monitor = new NullProgressMonitor();

    private IExtensionProject extension(String name, IProject parent) throws Exception {
        IProject p = mock(IProject.class);
        var path = temp.newFolder(name).toPath();
        when(p.getLocation()).thenReturn(org.eclipse.core.runtime.Path.fromOSString(path.toString()));
        var model = mock(Configuration.class);
        when(model.getName()).thenReturn(name);
        var ext = mock(IExtensionProject.class);
        when(ext.getConfiguration()).thenReturn(model);
        when(ext.getProject()).thenReturn(p);
        when(ext.getParentProject()).thenReturn(parent);
        return ext;
    }

    private void module(IExtensionProject ext, String name, boolean adopted) throws Exception {
        Path folder = ext.getProject().getLocation().toFile().toPath().resolve("src/CommonModules").resolve(name);
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(name + ".mdo"), adopted
            ? "<md><objectBelonging>Adopted</objectBelonging></md>" : "<md/>");
    }

    @Test public void duplicateObjectNameInSameInfobaseWarns() throws Exception {
        when(ctx.monitor()).thenReturn(monitor);
        var parent = mock(IProject.class);
        var own = extension("Наш", parent);
        var peer = extension("Сосед", parent);
        var foreign = extension("ЧужаяБаза", parent);
        var copy = extension("Копия", parent);
        when(copy.getConfiguration().getName()).thenReturn("Наш");
        module(copy, "Общий", false);
        module(own, "Общий", false);
        module(own, "Основа", true);
        module(peer, "общий", false);
        module(peer, "Основа", false);
        module(foreign, "Общий", false);
        when(targets.extensionProjects(parent)).thenReturn(List.of(own, peer, foreign, copy));
        when(ops.listExtensions(own.getProject(), ref, monitor)).thenReturn(List.of("Наш", "Сосед", "ЧужаяБаза"));
        when(targets.belongsTo(peer.getProject(), ref)).thenReturn(true);
        when(targets.belongsTo(copy.getProject(), ref)).thenReturn(true);
        check.checkNames(ctx, own, ref);
        verify(ctx).record(eq("extension-name-scan"), eq(StepStatus.WARNING), contains("несколько проектов"));
        verify(ctx).put("duplicateExtensionObjects", List.of("Сосед: CommonModules/Общий"));
    }

    @Test public void cannotApplyReported() throws Exception {
        var project = mock(IProject.class);
        when(ctx.monitor()).thenReturn(monitor);
        doThrow(new ToolException("Конфликт объектов")).when(ops).canApplyExtension(project, ref, "Обмен", monitor);
        var result = check.verify(ctx, project, ref, "Обмен");
        assertEquals("failed", result.get("platformCheck"));
        verify(ctx).record(eq("verify-extension Обмен"), eq(StepStatus.WARNING), contains("Конфликт объектов"));
    }
}
