package ru.fedukhin.edt.mcp.tests.jobs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.JobStatus;
import ru.fedukhin.edt.mcp.core.jobs.McpJob;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/** T11: подключение повторного вызова к живому заданию и синхронный ответ. */
public class McpJobsAttachTest {

    /** Запуск, который не исполняет работу: задание навсегда RUNNING. */
    private final McpJobs idle = new McpJobs((title, work, notStarted) -> () -> { }, Clock.systemUTC());
    private final McpJobs sync = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());

    private McpJobs.Launch launch(McpJobs jobs, String identity) {
        return jobs.attachOrStart(identity, () -> jobs.start("tool_x", "проба", null, ctx -> { }, null));
    }

    @Test
    public void sameIdentity_attachesToLiveJob_differentOne_doesNot() {
        McpJobs.Launch first = launch(idle, "a");
        McpJobs.Launch second = launch(idle, "a");
        McpJobs.Launch other = launch(idle, "b");

        assertFalse(first.attached());
        assertTrue(second.attached());
        assertSame(first.job(), second.job());
        assertFalse(other.attached());
        assertNotEquals(first.job().id(), other.job().id());
    }

    @Test
    public void finishedJob_isNotAttached() {
        McpJobs.Launch first = launch(sync, "a");
        McpJobs.Launch second = launch(sync, "a");

        assertFalse(second.attached());
        assertNotEquals(first.job().id(), second.job().id());
    }

    @Test
    public void cancelRequestedJob_isNotAttached() {
        McpJobs.Launch first = launch(idle, "a");
        assertTrue(idle.cancel(first.job().id(), "проба").isPresent());

        assertTrue(idle.findLive("a").isEmpty());
        assertFalse(launch(idle, "a").attached());
    }

    /** Гонка: одновременные одинаковые вызовы дают одно задание, даже пока первый ещё ждёт замок в запуске. */
    @Test
    public void concurrentIdenticalCalls_startOnce() throws Exception {
        AtomicInteger started = new AtomicInteger();
        int callers = 8;
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<McpJobs.Launch>> calls = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                calls.add(pool.submit(() -> {
                    go.await();
                    return idle.attachOrStart("a", () -> {
                        started.incrementAndGet();
                        try {
                            Thread.sleep(50); // как ожидание замка базы
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return idle.start("tool_x", "проба", null, ctx -> { }, null);
                    });
                }));
            }
            go.countDown();
            for (Future<McpJobs.Launch> call : calls) call.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, started.get());
        assertEquals(1, idle.list().size());
    }

    /** Запуск не удался: повторный вызов пробует снова, а не подключается к пустоте. */
    @Test
    public void failedStarter_propagates_nextCallStarts() throws Exception {
        try {
            sync.attachOrStart("a", () -> { throw new ToolException("база занята"); });
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertEquals("база занята", e.getMessage());
        }
        assertFalse(launch(sync, "a").attached());
    }

    @Test
    public void cancel_unknownId_isEmpty() {
        assertTrue(sync.cancel("j00000000", "проба").isEmpty());
    }

    /** Лимит в секундах (у deploy_project от 30 с) не округляется до «0 мин». */
    @Test
    public void timeoutMessage_namesSecondsForShortLimit() {
        CountDownLatch never = new CountDownLatch(1);
        McpJobs threads = new McpJobs((title, work, notStarted) -> {
            Thread t = new Thread(() -> work.accept(new org.eclipse.core.runtime.NullProgressMonitor()), "test-job");
            t.setDaemon(true);
            t.start();
            return () -> { };
        }, Clock.systemUTC());
        McpJob job = threads.start("tool_x", "проба", Duration.ofSeconds(1), ctx -> {
            while (!ctx.monitor().isCanceled()) {
                never.await(5, TimeUnit.MILLISECONDS);
            }
        }, null);

        assertTrue(job.await(Duration.ofSeconds(10)));
        assertEquals(JobStatus.FAILED, job.status());
        assertTrue(job.error(), job.error().contains("(1 с)"));
        assertTrue(job.error(), job.error().contains("лимит времени"));
    }

    // ---- JobAnswers ----

    @Test
    public void waitArg_defaultRangeAndType() throws Exception {
        assertEquals(Duration.ofSeconds(45), JobAnswers.waitArg(null));
        assertEquals(Duration.ZERO, JobAnswers.waitArg(0));
        assertEquals(Duration.ofSeconds(240), JobAnswers.waitArg(null, 3600));
        assertEquals(Duration.ofSeconds(30), JobAnswers.waitArg(null, 30));
        assertEquals(Duration.ZERO, JobAnswers.waitArg(0, 300));
        assertEquals(Duration.ofSeconds(240), JobAnswers.waitArg(240));
        for (Object bad : new Object[] {-1, 241, "45"}) {
            try {
                JobAnswers.waitArg(bad);
                fail("ожидался отказ: " + bad);
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("waitSeconds"));
            }
        }
    }

    @Test
    public void answer_succeeded_isResultWithJobId() throws Exception {
        McpJob job = sync.start("tool_x", "проба", null, ctx -> ctx.put("deployed", true), null);

        Map<String, Object> out = JobAnswers.answer(new McpJobs.Launch(job, false), Map.of("project", "P"), Duration.ZERO);

        assertEquals(Boolean.TRUE, out.get("deployed"));
        assertEquals(job.id(), out.get("jobId"));
        assertEquals("SUCCEEDED", out.get("status"));
        assertFalse("эхо нужно только пока итога нет", out.containsKey("project"));
    }

    @Test
    public void answer_attached_addsFlagAndWarning_keepsOwnWarning() throws Exception {
        McpJob job = sync.start("tool_x", "проба", null, ctx -> ctx.put("warning", "своё"), null);

        Map<String, Object> out = JobAnswers.answer(new McpJobs.Launch(job, true), Map.of(), Duration.ZERO);

        assertEquals(Boolean.TRUE, out.get("attachedToRunningJob"));
        String warning = String.valueOf(out.get("warning"));
        assertTrue(warning, warning.contains("своё"));
        assertTrue(warning, warning.contains(job.id()));
    }

    @Test
    public void answer_failedOrCancelled_throwsJobError() {
        McpJob failed = sync.start("tool_x", "проба", null, ctx -> { throw new ToolException("причина X"); }, null);
        try {
            JobAnswers.answer(new McpJobs.Launch(failed, false), Map.of(), Duration.ZERO);
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("причина X"));
        }
    }

    @Test
    public void answer_running_waitBounded_isJobIdEchoAndPoll() throws Exception {
        McpJob job = idle.start("tool_x", "висит", null, ctx -> { }, null);
        long t0 = System.nanoTime();

        Map<String, Object> out = JobAnswers.answer(new McpJobs.Launch(job, false), Map.of("project", "P"),
            Duration.ofMillis(50));

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) >= 40);
        assertEquals(job.id(), out.get("jobId"));
        assertEquals("RUNNING", out.get("status"));
        assertEquals("tool_x", out.get("tool"));
        assertEquals("P", out.get("project"));
        assertEquals("get_job_status", out.get("poll"));
    }

    // ---- Раунд 1 ревью ----

    /** Подключение к заданию, которое завершилось сбоем: поля подключения есть, текст СУБД маскирован всегда. */
    @Test
    public void answer_attachedFailure_isMachineReadable_errorMasked() throws Exception {
        McpJob failed = sync.start("tool_x", "проба", null, ctx -> {
            throw new ToolException("ERROR: дубль\n  DETAIL: Key (_fld11)=(Иванов Иван) already exists.");
        }, null);

        Map<String, Object> out = JobAnswers.answer(new McpJobs.Launch(failed, true), Map.of(), Duration.ZERO);

        assertEquals(Boolean.TRUE, out.get("attachedToRunningJob"));
        assertEquals(failed.startedAt().toString(), out.get("attachedJobStartedAt"));
        assertEquals("FAILED", out.get("status"));
        String error = String.valueOf(out.get("error"));
        assertTrue(error, error.contains("_fld11"));
        assertFalse(error, error.contains("Иванов"));
    }

    @Test
    public void answer_attachedRunning_namesStart() throws Exception {
        McpJob job = idle.start("tool_x", "висит", null, ctx -> { }, null);

        Map<String, Object> out = JobAnswers.answer(new McpJobs.Launch(job, true), Map.of(), Duration.ZERO);

        assertEquals(job.startedAt().toString(), out.get("attachedJobStartedAt"));
        assertEquals("RUNNING", out.get("status"));
    }

    @Test
    public void answer_appliedDespiteStop_isResultWithError() throws Exception {
        McpJob job = sync.start("tool_x", "проба", null, ctx -> {
            ctx.put("deployed", true);
            ctx.put(JobAnswers.APPLIED_DESPITE_STOP, true);
            throw new ToolException("остановлено после применения");
        }, null);

        Map<String, Object> out = JobAnswers.answer(new McpJobs.Launch(job, false), Map.of(), Duration.ZERO);

        assertEquals(Boolean.TRUE, out.get("deployed"));
        assertEquals("FAILED", out.get("status"));
        assertTrue(String.valueOf(out.get("error")), String.valueOf(out.get("error")).contains("после применения"));
    }

    /** Отмена из Progress view идёт мимо реестра, прямо в монитор: подключаться к такому заданию нельзя. */
    @Test
    public void progressViewCancel_isNotAttached_andReported() throws Exception {
        org.eclipse.core.runtime.NullProgressMonitor monitor = new org.eclipse.core.runtime.NullProgressMonitor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        McpJobs jobs = new McpJobs((title, work, notStarted) -> {
            Thread t = new Thread(() -> work.accept(monitor), "test-job");
            t.setDaemon(true);
            t.start();
            return () -> { };
        }, Clock.systemUTC());
        McpJobs.Launch first = jobs.attachOrStart("a", () -> jobs.start("tool_x", "проба", null, ctx -> {
            started.countDown();
            release.await(30, TimeUnit.SECONDS);
        }, null));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        assertTrue(jobs.findLive("a").isPresent());

        monitor.setCanceled(true);

        assertTrue(jobs.findLive("a").isEmpty());
        assertEquals(Boolean.TRUE, first.job().toMap().get("cancelRequested"));
        release.countDown();
        assertTrue(first.job().await(Duration.ofSeconds(10)));
        assertEquals(JobStatus.CANCELLED, first.job().status());
        assertEquals("после завершения отмена не теряется", Boolean.TRUE, first.job().toMap().get("cancelRequested"));
    }

    /** Часы теста: задание не слушает монитор, отмена висит. */
    private static final class MovableClock extends Clock {
        private java.time.Instant now = java.time.Instant.parse("2026-11-07T10:00:00Z");

        void advance(Duration d) { now = now.plus(d); }

        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }

        @Override public Clock withZone(java.time.ZoneId zone) { return this; }

        @Override public java.time.Instant instant() { return now; }
    }

    @Test
    public void stuckCancel_hintAfter60Seconds_inJobStatus() {
        MovableClock clock = new MovableClock();
        McpJobs jobs = new McpJobs((title, work, notStarted) -> () -> { }, clock);
        McpJob job = jobs.start("tool_x", "висит", null, ctx -> { }, null);

        assertFalse(job.toMap().containsKey("cancelHint"));
        jobs.cancel(job.id(), "cancel_job");
        assertEquals(Boolean.TRUE, job.toMap().get("cancelRequested"));
        assertEquals("cancel_job", job.toMap().get("cancelReason"));
        clock.advance(Duration.ofSeconds(59));
        assertFalse("рано: отмена может ещё дойти", job.toMap().containsKey("cancelHint"));
        clock.advance(Duration.ofSeconds(1));

        String hint = String.valueOf(job.toMap().get("cancelHint"));
        assertTrue(hint, hint.contains("перезапустите"));
        assertFalse("задание не убито", job.isFinished());
    }

    @Test
    public void noCancel_cancelRequestedIsFalse() {
        McpJob job = idle.start("tool_x", "висит", null, ctx -> { }, null);
        assertEquals(Boolean.FALSE, job.toMap().get("cancelRequested"));
        assertFalse(job.toMap().containsKey("cancelReason"));
    }

    @Test
    public void liveHolder_findsRunningJobByLockKey_notFinished() {
        McpJob running = idle.start("tool_x", "висит", null, ctx -> { }, null, "ib:a");
        sync.start("tool_x", "готово", null, ctx -> { }, null, "ib:a");

        assertSame(running, idle.liveHolder("ib:a").orElseThrow());
        assertTrue(idle.liveHolder("ib:b").isEmpty());
        assertTrue(sync.liveHolder("ib:a").isEmpty());
    }
}
