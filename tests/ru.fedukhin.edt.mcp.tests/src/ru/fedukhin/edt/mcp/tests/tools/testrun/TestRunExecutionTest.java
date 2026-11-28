package ru.fedukhin.edt.mcp.tests.tools.testrun;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.InfobaseTextToolException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.core.privacy.IPrivacyFilter;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunExecution;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class TestRunExecutionTest {
    @Test public void backgroundLimitOnlyAppliesToBackgroundRuns() throws Exception {
        assertEquals(14400, TestRunExecution.timeout(14400, true));
        assertThrows(ToolException.class, () -> TestRunExecution.timeout(3601, false));
        assertThrows(ToolException.class, () -> TestRunExecution.timeout(30.5, true));
    }

    @Test public void interruptedCallerLeavesLockWithWorkerUntilCleanup() throws Exception {
        var ref = mock(InfobaseReference.class);
        when(ref.getUuid()).thenReturn(UUID.randomUUID());
        var started = new java.util.concurrent.CountDownLatch(1);
        var stopping = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var error = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var caller = new Thread(() -> {
            try {
                TestRunExecution.start("run_tests", "test", ref, Path.of("result"), 30, false, null, monitor -> {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        stopping.countDown();
                        try { release.await(); } catch (InterruptedException again) { throw new AssertionError(again); }
                    }
                    return new java.util.LinkedHashMap<>();
                });
            } catch (Throwable e) { error.set(e); }
        });
        String key = ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey.of(ref);
        caller.start();
        try {
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            caller.interrupt();
            assertTrue(stopping.await(5, java.util.concurrent.TimeUnit.SECONDS));
            caller.join(5000);
            assertTrue(error.get() instanceof ToolException);
            assertThrows(ru.fedukhin.edt.mcp.core.ipc.LockTimeoutException.class, () -> {
                try (var lock = ru.fedukhin.edt.mcp.core.ipc.InterProcessLock.acquire(key, "parallel", Duration.ofMillis(50))) {}
            });
        } finally { release.countDown(); }
        try (var lock = ru.fedukhin.edt.mcp.core.ipc.InterProcessLock.acquire(key, "next", Duration.ofSeconds(5))) {
            assertNotNull(lock);
        }
    }

    @Test public void jobStoresFilteredResultsAndFilteredErrors() throws Exception {
        var registry = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        var jobs = new InfobaseJobs(() -> registry, Duration.ofSeconds(1));
        var ref = mock(InfobaseReference.class);
        when(ref.getUuid()).thenReturn(UUID.randomUUID());
        var filter = mock(IPrivacyFilter.class);
        var path = Path.of("test-result.json");
        String tool = "run_test_method";
        var raw = Map.<String,Object>of("foreignSessionErrors", "закрытый текст");
        when(filter.redact(tool, null, raw)).thenReturn(Map.of("foreignSessionErrors", "скрыто"));

        var start = TestRunExecution.startJob(tool, "проверка", ref, path, Duration.ofSeconds(30),
            jobs, monitor -> raw, filter);
        assertEquals("get_job_status", start.get("poll"));
        assertEquals(path.toString(), start.get("resultFile"));
        var ok = registry.find((String) start.get("jobId")).orElseThrow().toMap();
        assertTrue(ok.toString(), ok.toString().contains("скрыто"));
        assertFalse(ok.toString().contains("закрытый текст"));

        when(filter.redactFreeText(tool, null, "исходная ошибка")).thenReturn("скрытая ошибка");
        var failed = TestRunExecution.startJob(tool, "проверка", ref, path, Duration.ofSeconds(30),
            jobs, monitor -> { throw new InfobaseTextToolException("Сбой: ", "исходная ошибка"); }, filter);
        var error = registry.find((String) failed.get("jobId")).orElseThrow().toMap();
        assertTrue(error.toString(), error.toString().contains("скрытая ошибка"));
        assertFalse(error.toString().contains("исходная ошибка"));
    }
}
