package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.core.resources.IProject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.JobStatus;
import ru.fedukhin.edt.mcp.core.jobs.McpJob;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.infobase.ExportExtensionFromInfobaseTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

public class ExportExtensionFromInfobaseToolTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final ThickClientOps ops = mock(ThickClientOps.class);
    private final McpJobs jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
    private ExportExtensionFromInfobaseTool tool;
    private Path out;

    @Before public void prepare() throws Exception {
        var registry = mock(InfobaseRegistry.class);
        var manager = mock(IInfobaseAssociationManager.class);
        var association = mock(IInfobaseAssociation.class);
        var project = mock(IProject.class);
        var ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        when(registry.unique("Demo")).thenReturn(ref);
        when(manager.getAssociation(ref)).thenReturn(Optional.of(association));
        when(association.getProject()).thenReturn(project);
        when(project.getName()).thenReturn("P");
        when(ops.listExtensions(eq(project), eq(ref), any())).thenReturn(List.of("Ext"));
        doAnswer(i -> Files.writeString(i.<Path>getArgument(3), "CFE")).when(ops)
            .exportExtension(eq(project), eq(ref), eq("Ext"), any(), any());
        tool = new ExportExtensionFromInfobaseTool(registry, manager, ops,
            new InfobaseJobs(() -> jobs, Duration.ofMillis(300)));
        out = tmp.getRoot().toPath().resolve("result.cfe");
    }

    private McpJob run(String name, boolean overwrite) throws ToolException {
        var answer = tool.call(Map.of("infobase", "Demo", "extension", name,
            "outPath", out.toString(), "overwrite", overwrite));
        return jobs.find((String) answer.get("jobId")).orElseThrow();
    }

    @Test public void writesActualFile() throws Exception {
        var job = run("ext", false);
        assertEquals(job.error(), JobStatus.SUCCEEDED, job.status());
        assertEquals(3L, job.result().get("sizeBytes"));
        assertEquals("CFE", Files.readString(out));
    }

    @Test public void unknownExtensionKeepsDestination() throws Exception {
        Files.writeString(out, "old");
        assertEquals(JobStatus.FAILED, run("Unknown", true).status());
        assertEquals("old", Files.readString(out));
        verify(ops, never()).exportExtension(any(), any(), any(), any(), any());
    }

    @Test public void existingFileRequiresOverwrite() throws Exception {
        Files.writeString(out, "old");
        assertThrows(ToolException.class, () -> run("Ext", false));
        assertEquals("old", Files.readString(out));
        assertEquals(JobStatus.SUCCEEDED, run("Ext", true).status());
        assertEquals("CFE", Files.readString(out));
    }
}
