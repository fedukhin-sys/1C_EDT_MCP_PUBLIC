package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness.Readiness;

public class ProjectReadinessTest {
    @Test public void pendingRegistration_keepsWaitJobPolling() throws Exception {
        var targets = mock(InfobaseTargets.class);
        var project = mock(IProject.class);
        when(project.getName()).thenReturn("UTDemo.Tests");
        when(targets.openProject("UTDemo.Tests")).thenReturn(project);
        when(targets.syncInfobases(project)).thenThrow(new InfobaseTargets.ModelPendingException("Загрузка"));
        var state = new ProjectReadiness(targets, null, null).status("UTDemo.Tests");
        assertFalse(state.ready());
        assertFalse(state.modelSynced());
        org.junit.Assert.assertNull(state.flowActive());
    }

    @Test public void activeBuild_notReady() {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("ТестГотовности");
        Job build = new Job("Тестовая сборка Т58") {
            @Override public boolean belongsTo(Object family) { return family == ResourcesPlugin.FAMILY_AUTO_BUILD; }
            @Override protected IStatus run(IProgressMonitor monitor) { return Status.OK_STATUS; }
        };
        build.schedule(60000);
        try {
            var jobs = EdtImportJobs.busyNames(project);
            assertTrue(jobs.contains(build.getName()));
            assertFalse(new Readiness(jobs, true, false).ready());
        } finally {
            build.cancel();
        }
    }

    @Test public void requiresModelAndKnownInactiveFlow() {
        assertFalse(new Readiness(List.of(), false, false).ready());
        assertFalse(new Readiness(List.of(), true, null).ready());
        assertFalse(new Readiness(List.of(), true, true).ready());
        assertTrue(new Readiness(List.of(), true, false).ready());
    }
}
