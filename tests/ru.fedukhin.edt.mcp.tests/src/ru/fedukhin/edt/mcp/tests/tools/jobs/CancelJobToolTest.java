package ru.fedukhin.edt.mcp.tests.tools.jobs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.JobStatus;
import ru.fedukhin.edt.mcp.core.jobs.McpJob;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.edt.jobs.CancelJobTool;

public class CancelJobToolTest {

    @Test
    public void cancelsRunningJob() throws Exception {
        McpJobs jobs = new McpJobs((title, work, notStarted) -> {
            Thread t = new Thread(() -> work.accept(new NullProgressMonitor()), "test-job");
            t.setDaemon(true);
            t.start();
            return () -> { };
        }, Clock.systemUTC());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelSeen = new CountDownLatch(1);
        McpJob job = jobs.start("tool_x", "висит", null, ctx -> {
            started.countDown();
            while (!ctx.monitor().isCanceled()) {
                Thread.sleep(5);
            }
            cancelSeen.countDown();
            throw new OperationCanceledException();
        }, null);
        assertTrue(started.await(10, TimeUnit.SECONDS));

        Map<String, Object> out = new CancelJobTool(() -> jobs).call(Map.of("jobId", job.id()));

        assertEquals(job.id(), out.get("jobId"));
        assertEquals(Boolean.TRUE, out.get("cancelRequested"));
        assertEquals("get_job_status", out.get("poll"));
        assertTrue(cancelSeen.await(10, TimeUnit.SECONDS));
        assertTrue(job.await(Duration.ofSeconds(10)));
        assertEquals(JobStatus.CANCELLED, job.status());
        assertEquals("тот же тип, что и в cancel_job", Boolean.TRUE, job.toMap().get("cancelRequested"));
        assertEquals("cancel_job", job.toMap().get("cancelReason"));
    }

    @Test
    public void notStartedJob_cancelledThroughCanceller() throws Exception {
        CountDownLatch cancelled = new CountDownLatch(1);
        McpJobs jobs = new McpJobs((title, work, notStarted) -> () -> {
            notStarted.run();
            cancelled.countDown();
        }, Clock.systemUTC());
        McpJob job = jobs.start("tool_x", "в очереди", null, ctx -> { }, null);

        new CancelJobTool(() -> jobs).call(Map.of("jobId", job.id()));

        assertTrue(cancelled.await(10, TimeUnit.SECONDS));
        assertEquals(JobStatus.CANCELLED, job.status());
    }

    @Test
    public void finishedJob_answersItsStatusWithoutError() throws Exception {
        McpJobs jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        McpJob job = jobs.start("tool_x", "готово", null, ctx -> { }, null);

        Map<String, Object> out = new CancelJobTool(() -> jobs).call(Map.of("jobId", job.id()));

        assertEquals("SUCCEEDED", out.get("status"));
        assertEquals(Boolean.FALSE, out.get("cancelRequested"));
        assertFalse(out.containsKey("poll"));
        assertEquals(JobStatus.SUCCEEDED, job.status());
    }

    @Test
    public void unknownJob_refusedNamingListJobs() {
        McpJobs jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        try {
            new CancelJobTool(() -> jobs).call(Map.of("jobId", "j00000000"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("list_jobs"));
        }
    }

    @Test
    public void missingJobId_refused() {
        McpJobs jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        try {
            new CancelJobTool(() -> jobs).call(Map.of());
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("jobId"));
        }
    }
}
