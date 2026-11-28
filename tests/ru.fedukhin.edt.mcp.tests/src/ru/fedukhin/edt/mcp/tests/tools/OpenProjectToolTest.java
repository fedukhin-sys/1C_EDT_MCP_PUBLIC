package ru.fedukhin.edt.mcp.tests.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.JobStatus;
import ru.fedukhin.edt.mcp.core.jobs.McpJob;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.edt.workspace.CloseProjectTool;
import ru.fedukhin.edt.mcp.tools.edt.workspace.DtProjectLifecycle;
import ru.fedukhin.edt.mcp.tools.edt.workspace.OpenProjectTool;

/** T11: {@code open_project} и {@code close_project} как задания с синхронным ответом. */
public class OpenProjectToolTest {

    private final McpJobs threaded = new McpJobs((title, work, notStarted) -> {
        Thread t = new Thread(() -> work.accept(new NullProgressMonitor()), "test-job");
        t.setDaemon(true);
        t.start();
        return () -> { };
    }, Clock.systemUTC());

    private static DtProjectLifecycle fastLifecycle(IV8ProjectManager pm) {
        return new DtProjectLifecycle(pm, 1L, 100L, 5L, 100L);
    }

    private static IWorkspaceRoot rootWith(IProject p) {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(p);
        return root;
    }

    private static IV8ProjectManager registered(IProject p) {
        IV8ProjectManager pm = mock(IV8ProjectManager.class);
        when(pm.getProject(p)).thenReturn(mock(IV8Project.class));
        return pm;
    }

    /** Закрытый проект, чьё открытие висит до {@code release}. */
    private static IProject opening(CountDownLatch release) throws Exception {
        IProject p = mock(IProject.class);
        when(p.exists()).thenReturn(true);
        when(p.isOpen()).thenReturn(false).thenReturn(true);
        doAnswer(inv -> {
            release.await(30, TimeUnit.SECONDS);
            return null;
        }).when(p).open(any(IProgressMonitor.class));
        return p;
    }

    @Test
    public void returnsJobIdWhenStillRunning() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        IProject p = opening(release);

        Map<String, Object> out = new OpenProjectTool(() -> rootWith(p), fastLifecycle(registered(p)), () -> threaded)
            .call(Map.of("name", "P", "waitSeconds", 0));

        assertEquals("RUNNING", out.get("status"));
        assertEquals("get_job_status", out.get("poll"));
        assertEquals("P", out.get("name"));
        assertNull("итога ещё нет", out.get("open"));
        McpJob job = threaded.find((String) out.get("jobId")).orElseThrow();
        release.countDown();
        assertTrue(job.await(Duration.ofSeconds(10)));
        assertEquals(job.error(), JobStatus.SUCCEEDED, job.status());
        assertEquals(Boolean.TRUE, job.result().get("open"));
    }

    @Test
    public void returnsResultWhenFinishedInTime() throws Exception {
        CountDownLatch release = new CountDownLatch(0);
        IProject p = opening(release);

        Map<String, Object> out = new OpenProjectTool(() -> rootWith(p), fastLifecycle(registered(p)), () -> threaded)
            .call(Map.of("name", "P", "waitSeconds", 30));

        assertEquals(Boolean.TRUE, out.get("open"));
        assertEquals("P", out.get("name"));
        assertTrue(out.get("jobId") instanceof String);
        assertNull(out.get("poll"));
    }

    @Test
    public void identicalCall_attachesToLiveJob() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        IProject p = opening(release);
        OpenProjectTool tool = new OpenProjectTool(() -> rootWith(p), fastLifecycle(registered(p)), () -> threaded);

        Map<String, Object> first = tool.call(Map.of("name", "P", "waitSeconds", 0));
        Map<String, Object> second = tool.call(Map.of("name", "P", "waitSeconds", 0));

        assertEquals(first.get("jobId"), second.get("jobId"));
        assertEquals(Boolean.TRUE, second.get("attachedToRunningJob"));
        release.countDown();
        assertTrue(threaded.find((String) first.get("jobId")).orElseThrow().await(Duration.ofSeconds(10)));
        verify(p, times(1)).open(any(IProgressMonitor.class));
    }

    /** Ответ с jobId развязал руки клиенту: закрыть проект, который ещё открывается, он не сможет. */
    @Test
    public void closeWhileOpening_refusedWithJobId() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        IProject p = opening(release);
        Map<String, Object> first = new OpenProjectTool(() -> rootWith(p), fastLifecycle(registered(p)), () -> threaded)
            .call(Map.of("name", "P", "waitSeconds", 0));
        try {
            new CloseProjectTool(() -> rootWith(p), fastLifecycle(registered(p)), () -> threaded)
                .call(Map.of("name", "P", "waitSeconds", 0));
            fail("проект ещё открывается");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains((String) first.get("jobId")));
        } finally {
            release.countDown();
        }
        assertTrue(threaded.find((String) first.get("jobId")).orElseThrow().await(Duration.ofSeconds(10)));
    }

    @Test
    public void openFailure_isRefusalWithReason() throws Exception {
        IProject p = mock(IProject.class);
        when(p.exists()).thenReturn(true);
        when(p.isOpen()).thenReturn(false);
        doThrow(new CoreException(Status.error("диск недоступен"))).when(p).open(any(IProgressMonitor.class));
        McpJobs sync = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        try {
            new OpenProjectTool(() -> rootWith(p), fastLifecycle(registered(p)), () -> sync).call(Map.of("name", "P"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("failed to open 'P'"));
            assertTrue(e.getMessage(), e.getMessage().contains("диск недоступен"));
        }
    }

    /** Отмена слышна и в ожидании активации, а не только в {@code IProject.open}. */
    @Test
    public void cancelledDuringActivationWait_isCancelled() throws Exception {
        IProject p = mock(IProject.class);
        when(p.exists()).thenReturn(true);
        when(p.isOpen()).thenReturn(true);
        IV8ProjectManager pm = mock(IV8ProjectManager.class); // проект не регистрируется: ждём до предела
        DtProjectLifecycle slow = new DtProjectLifecycle(pm, 1L, 30_000L, 5L, 100L);

        Map<String, Object> out = new OpenProjectTool(() -> rootWith(p), slow, () -> threaded)
            .call(Map.of("name", "P", "waitSeconds", 0));
        assertTrue(threaded.cancel((String) out.get("jobId"), "проба").isPresent());

        McpJob job = threaded.find((String) out.get("jobId")).orElseThrow();
        assertTrue("отмена не должна ждать предел регистрации", job.await(Duration.ofSeconds(10)));
        assertEquals(JobStatus.CANCELLED, job.status());
    }

    @Test
    public void closeReturnsJobIdWhenStillRunning() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        IProject p = mock(IProject.class);
        when(p.exists()).thenReturn(true);
        when(p.isOpen()).thenReturn(true).thenReturn(false);
        doAnswer(inv -> {
            release.await(30, TimeUnit.SECONDS);
            return null;
        }).when(p).close(any(IProgressMonitor.class));

        Map<String, Object> out = new CloseProjectTool(() -> rootWith(p), fastLifecycle(mock(IV8ProjectManager.class)),
            () -> threaded).call(Map.of("name", "P", "waitSeconds", 0));

        assertEquals("RUNNING", out.get("status"));
        McpJob job = threaded.find((String) out.get("jobId")).orElseThrow();
        release.countDown();
        assertTrue(job.await(Duration.ofSeconds(10)));
        assertEquals(Boolean.FALSE, job.result().get("open"));
    }
}
