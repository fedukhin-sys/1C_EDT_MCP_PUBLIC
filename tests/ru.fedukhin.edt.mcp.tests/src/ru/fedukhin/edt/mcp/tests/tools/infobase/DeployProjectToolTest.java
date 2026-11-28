package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.core.ipc.LockTimeoutException;
import ru.fedukhin.edt.mcp.core.jobs.JobBody;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.JobStatus;
import ru.fedukhin.edt.mcp.core.jobs.McpJob;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.edt.jobs.CancelJobTool;
import ru.fedukhin.edt.mcp.tools.infobase.DeployProjectTool;
import ru.fedukhin.edt.mcp.tools.infobase.GetInfobaseLockTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployPrecheck;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DataLossPlan;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot;
import ru.fedukhin.edt.mcp.tools.infobase.internal.FullLoadFallback;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseDeployer;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncStateVerifier;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;

public class DeployProjectToolTest {

    private final McpJobs jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
    private final InfobaseJobs infobaseJobs = new InfobaseJobs(() -> jobs, Duration.ofMillis(300));

    /** Запись лимита и ожидания, с которыми инструмент ставит задание. */
    private final class RecordingJobs extends InfobaseJobs {
        Duration timeout;
        Duration wait;
        long callStartNanos;

        RecordingJobs() {
            super(() -> jobs, Duration.ofMillis(300));
        }

        @Override public Map<String, Object> startAndWait(String tool, String title, InfobaseReference ref, String subject,
                Duration timeout, InfobaseJobs.BeforeLock beforeLock, JobBody body, Map<String, Object> echo,
                Duration wait, long callStartNanos) throws ToolException {
            this.timeout = timeout;
            this.wait = wait;
            this.callStartNanos = callStartNanos;
            return super.startAndWait(tool, title, ref, subject, timeout, beforeLock, body, echo, wait, callStartNanos);
        }
    }

    private static JobLauncher threads() {
        return (title, work, notStarted) -> {
            Thread t = new Thread(() -> work.accept(new NullProgressMonitor()), "test-job");
            t.setDaemon(true);
            t.start();
            return () -> { };
        };
    }

    private static InfobaseReference namedRef() {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("t-" + UUID.randomUUID());
        return ref;
    }

    /** Деплой висит до {@code release} и отмены не слушает: так ведёт себя занятая синхронизация EDT. */
    private static InfobaseDeployer blockingDeployer(IProject project, InfobaseReference ref, CountDownLatch release)
            throws Exception {
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), any(DeployMode.class), any())).thenAnswer(inv -> {
            release.await(30, java.util.concurrent.TimeUnit.SECONDS);
            return new InfobaseDeployer.DeployResult(true, 30_000L);
        });
        return deployer;
    }

    @Test
    public void call_happy_returnsDeployedTrue() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.unique("Demo")).thenReturn(ref);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 1234L));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "MyConf"); args.put("infobase", "Demo");
        Map<String, Object> out = new DeployProjectTool(() -> root, registry, deployer, infobaseJobs).call(args);
        assertEquals("MyConf", out.get("project"));
        assertEquals("Demo", out.get("infobase"));
        assertTrue((Boolean) out.get("deployed"));
        assertEquals(1234L, ((Number) out.get("durationMs")).longValue());
    }

    @Test
    public void call_realDeploy_noWarning() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.unique("Demo")).thenReturn(ref);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "MyConf"); args.put("infobase", "Demo");
        Map<String, Object> out = new DeployProjectTool(() -> root, registry, deployer, infobaseJobs).call(args);
        assertNull("a real 30s deploy must not warn", out.get("warning"));
    }

    private static IWorkspaceRoot rootWith(IProject project) {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        return root;
    }

    private static IProject openProject() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        return project;
    }

    private static InfobaseRegistry registryWith(InfobaseReference ref) throws ToolException {
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.findByName("Demo")).thenReturn(Optional.of(ref));
        when(registry.unique("Demo")).thenReturn(ref);
        return registry;
    }

    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        m.put("project", "MyConf"); m.put("infobase", "Demo");
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    public void force_isIgnoredWithWarning() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs)
            .call(args("force", true));

        verify(deployer).deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any());
        assertEquals("incremental", out.get("mode"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("mode=full"));
    }

    @Test
    public void modeFull_callsReloadInfobase() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.FULL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer,
            null, p -> true, (p, r) -> null, infobaseJobs).call(args("mode", "full"));

        verify(deployer).deploy(eq(project), eq(ref), eq(DeployMode.FULL), any());
        assertEquals("full", out.get("mode"));
        assertNull(out.get("warning"));
    }

    @Test
    public void modeFull_onConfigurationProject_refusedWithoutAllowFullLoad() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer,
            null, p -> false, (p, r) -> null, infobaseJobs);
        try {
            tool.call(args("mode", "full"));
            fail("полная загрузка основной конфигурации без allowFullLoad должна быть отказом");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowFullLoad"));
        }
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any());

        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.FULL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L));
        tool.call(args("mode", "full", "allowFullLoad", true));
        verify(deployer).deploy(eq(project), eq(ref), eq(DeployMode.FULL), any());
    }

    @Test
    public void modeFull_unknownProjectType_refused() throws Exception {
        IProject project = openProject();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(mock(InfobaseReference.class)), deployer, infobaseJobs)
                .call(args("mode", "full"));
            fail("тип проекта не определён как расширение: отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowFullLoad"));
        }
    }

    @Test
    public void unknownMode_throws() throws ToolException {
        IProject project = openProject();
        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(mock(InfobaseReference.class)),
                mock(InfobaseDeployer.class), infobaseJobs).call(args("mode", "turbo"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("turbo"));
        }
    }

    @Test
    public void resultCarriesChangedResourcesAndRelatedProjects() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L, java.util.List.of("/P/a.bsl"),
                java.util.List.of("Base"), java.util.List.of("модель: BM занят")));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());

        assertEquals(java.util.List.of("/P/a.bsl"), out.get("changedResources"));
        assertEquals(java.util.List.of("Base"), out.get("relatedProjects"));
        assertTrue(String.valueOf(out.get("warning")).contains("BM занят"));
    }

    @Test
    public void call_deployerThrows_propagates() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.unique("Demo")).thenReturn(ref);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(any(), any(), any(DeployMode.class), any()))
            .thenThrow(new ToolException("deploy failed: conflict X"));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "MyConf"); args.put("infobase", "Demo");
        try {
            new DeployProjectTool(() -> root, registry, deployer, infobaseJobs).call(args);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("conflict X"));
        }
    }

    @Test
    public void call_projectNotOpen_throws() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(false);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("X")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "X"); args.put("infobase", "Demo");
        try {
            new DeployProjectTool(() -> root, mock(InfobaseRegistry.class), mock(InfobaseDeployer.class), infobaseJobs).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_infobaseNotFound_throws() throws ToolException {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.unique("None")).thenThrow(new ToolException("infobase None not found"));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "MyConf"); args.put("infobase", "None");
        try {
            new DeployProjectTool(() -> root, registry, mock(InfobaseDeployer.class), infobaseJobs).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_timeoutSecondsDefault_isJobLimit600() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L));
        RecordingJobs recording = new RecordingJobs();

        new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, recording).call(args());

        assertEquals(Duration.ofSeconds(600), recording.timeout);
        assertEquals("ожидание по умолчанию 45 с", Duration.ofSeconds(45), recording.wait);
        assertTrue("засечка в начале вызова", recording.callStartNanos != 0L && recording.callStartNanos <= System.nanoTime());
    }

    @Test
    public void call_timeoutAndWaitCustom_passedToJob() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L));
        RecordingJobs recording = new RecordingJobs();

        new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, recording)
            .call(args("timeoutSeconds", 120, "waitSeconds", 240));

        assertEquals(Duration.ofSeconds(120), recording.timeout);
        assertEquals(Duration.ofSeconds(240), recording.wait);
    }

    @Test
    public void waitSecondsOutOfRange_refused() throws ToolException {
        IProject project = openProject();
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(namedRef()),
            mock(InfobaseDeployer.class), infobaseJobs);
        try {
            tool.call(args("waitSeconds", 241));
            fail("максимум 240");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("240"));
        }
    }

    @Test
    public void schemaAndDescription_tellAboutJobAndBusyRefusal() throws ToolException {
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(openProject()), registryWith(namedRef()),
            mock(InfobaseDeployer.class), infobaseJobs);
        @SuppressWarnings("unchecked")
        Map<String, Object> wait = (Map<String, Object>) ((Map<String, Object>) tool.inputSchema().get("properties"))
            .get("waitSeconds");
        assertEquals(240, wait.get("maximum"));
        assertEquals(45, wait.get("default"));
        assertTrue(tool.description(), tool.description().contains("10 s"));
        assertTrue(tool.description(), tool.description().contains("get_job_status"));
    }

    // ---- T11: деплой как задание с синхронным ответом ----

    @Test
    public void returnsResultWhenFinishedInTime() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 40_000L, java.util.List.of("/P/a.bsl"),
                java.util.List.of("Base"), java.util.List.of(), 30_000L));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer,
            infobaseJobs).call(args());

        assertEquals(Boolean.TRUE, out.get("deployed"));
        assertEquals(40_000L, ((Number) out.get("durationMs")).longValue());
        assertEquals(30_000L, ((Number) out.get("updateMs")).longValue());
        assertEquals(java.util.List.of("/P/a.bsl"), out.get("changedResources"));
        assertEquals(java.util.List.of("Base"), out.get("relatedProjects"));
        assertEquals("MyConf", out.get("project"));
        assertEquals("Demo", out.get("infobase"));
        assertEquals("incremental", out.get("mode"));
        assertTrue(out.get("jobId") instanceof String);
        assertNull("итог получен, опрашивать нечего", out.get("poll"));
        McpJob job = jobs.find((String) out.get("jobId")).orElseThrow();
        assertEquals(InfobaseJobs.EDT_CHECKS_STEP, job.steps().get(0).name());
        assertEquals("deploy", job.steps().get(1).name());
        assertEquals("тот же итог виден и в get_job_status", Boolean.TRUE, job.result().get("deployed"));
    }

    /** Эхо force и предупреждения деплоера идут в итог задания, а не только в синхронный ответ. */
    @Test
    public void softWarningsAreInJobResult() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 40_000L, java.util.List.of(), java.util.List.of(),
                java.util.List.of("модель занята"), 949L));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> false, (p, r) -> "EQUAL", infobaseJobs).call(args("force", true));

        String warning = String.valueOf(jobs.find((String) out.get("jobId")).orElseThrow().result().get("warning"));
        assertFalse(warning, warning.contains("BUG-18"));
        assertTrue(warning, warning.contains("mode=full"));
        assertTrue(warning, warning.contains("модель занята"));
    }

    /** Связка cancel_job -> монитор задания -> deploy(): деплоер видит отмену на том мониторе, что получил. */
    @Test
    public void deployerGetsJobMonitor() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        boolean[] before = new boolean[1];
        boolean[] after = new boolean[1];
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenAnswer(inv -> {
            org.eclipse.core.runtime.IProgressMonitor monitor = inv.getArgument(3);
            before[0] = monitor.isCanceled();
            new CancelJobTool(() -> jobs).call(Map.of("jobId", jobs.list().get(0).id()));
            after[0] = monitor.isCanceled();
            throw new org.eclipse.core.runtime.OperationCanceledException();
        });

        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());
            fail("отменённый деплой: отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("отменен"));
        }

        assertFalse("до отмены монитор чист", before[0]);
        assertTrue("cancel_job доходит до монитора деплоера", after[0]);
    }

    /** Платформа вернула CANCEL, монитор не отменён: задание успешно, но обновления не было, и это сказано. */
    @Test
    public void platformCancel_warnsNotApplied_withStep() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(false, 30_000L));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer,
            infobaseJobs).call(args());

        assertEquals(Boolean.FALSE, out.get("deployed"));
        String warning = String.valueOf(out.get("warning"));
        assertTrue(warning, warning.contains("обновление не выполнено"));
        assertFalse("это не проверка быстрого обновления: " + warning, warning.contains("BUG-18"));
        McpJob job = jobs.find((String) out.get("jobId")).orElseThrow();
        assertEquals(JobStatus.SUCCEEDED, job.status());
        assertEquals(warning, job.result().get("warning"));
        assertTrue(job.steps().stream().anyMatch(st -> "deploy-result".equals(st.name())
            && st.status() == ru.fedukhin.edt.mcp.core.jobs.StepStatus.WARNING));
    }

    /** Остановка пришла, когда обновление уже выполнено: ответ обязан сказать, что база обновлена. */
    private Map<String, Object> deployStoppedAfterUpdate(String reason) throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenAnswer(inv -> {
            jobs.cancel(jobs.list().get(0).id(), reason);
            return new InfobaseDeployer.DeployResult(true, 30_000L);
        });
        return new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());
    }

    @Test
    public void cancelAfterUpdate_saysInfobaseUpdated() throws Exception {
        Map<String, Object> out = deployStoppedAfterUpdate("cancel_job");

        assertEquals(Boolean.TRUE, out.get("deployed"));
        assertEquals("CANCELLED", out.get("status"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("база обновлена"));
        assertTrue(String.valueOf(out.get("error")), String.valueOf(out.get("error")).contains("база обновлена"));
        Map<String, Object> polled = jobs.find((String) out.get("jobId")).orElseThrow().toMap();
        assertEquals("CANCELLED", polled.get("status"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) polled.get("result")).get("deployed"));
        assertTrue(String.valueOf(polled.get("error")), String.valueOf(polled.get("error")).contains("база обновлена"));
    }

    /** Текст сбоя по лимиту не читается как «база не тронута». */
    @Test
    public void limitAfterUpdate_failedButSaysInfobaseUpdated() throws Exception {
        Map<String, Object> out = deployStoppedAfterUpdate("timeout");

        assertEquals(Boolean.TRUE, out.get("deployed"));
        assertEquals("FAILED", out.get("status"));
        String error = String.valueOf(out.get("error"));
        assertTrue(error, error.contains("лимит времени"));
        assertTrue(error, error.contains("база обновлена"));
    }

    /** Отмена не услышана: задание и замок живы, отказ называет задание и подсказывает перезапуск EDT. */
    @Test
    public void busyByStuckJob_refusalNamesJobAndRestartHint() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        java.time.Instant[] now = {java.time.Instant.parse("2026-11-07T10:00:00Z")};
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public java.time.Instant instant() { return now[0]; }
        };
        // Запуск без исполнения: задание навсегда RUNNING и держит замок, как зависшая синхронизация EDT.
        McpJobs stuck = new McpJobs((title, work, notStarted) -> () -> { }, clock);
        InfobaseJobs asyncJobs = new InfobaseJobs(() -> stuck, Duration.ofMillis(100));
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref),
            mock(InfobaseDeployer.class), null, p -> true, (p, r) -> null, asyncJobs);
        String id = (String) tool.call(args("waitSeconds", 0)).get("jobId");

        try {
            tool.call(args("waitSeconds", 0, "mode", "full"));
            fail("база занята");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(id));
            assertFalse("отмену не просили, подсказки нет: " + e.getMessage(), e.getMessage().contains("перезапустите"));
        }

        stuck.cancel(id, "cancel_job");
        now[0] = now[0].plusSeconds(61);
        try {
            tool.call(args("waitSeconds", 0, "mode", "full"));
            fail("замок всё ещё занят");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(id));
            assertTrue(e.getMessage(), e.getMessage().contains("перезапустите"));
        }
        Map<String, Object> lock = new GetInfobaseLockTool(registryWith(ref), () -> stuck).call(Map.of("infobase", "Demo"));
        assertEquals(Boolean.TRUE, lock.get("locked"));
        assertEquals(id, lock.get("jobId"));
        assertTrue(String.valueOf(lock.get("cancelHint")), String.valueOf(lock.get("cancelHint")).contains("перезапустите"));
        assertEquals("задание не убито", "RUNNING", stuck.find(id).orElseThrow().status().name());
    }

    /** Сбой не из {@code deployFailure} (рефлексия, EDT) по-прежнему классифицируется, а не теряет причину. */
    @Test
    public void runtimeFailure_classifiedAsDeployFailure() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenThrow(new IllegalStateException("сбой EDT X"));
        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("deploy failed"));
            assertTrue(e.getMessage(), e.getMessage().contains("сбой EDT X"));
        }
    }

    @Test
    public void returnsJobIdWhenStillRunning() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        InfobaseDeployer deployer = blockingDeployer(project, ref, release);
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        InfobaseJobs asyncJobs = new InfobaseJobs(() -> threaded, Duration.ofMillis(300));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, asyncJobs)
            .call(args("waitSeconds", 0));

        assertEquals("RUNNING", out.get("status"));
        assertEquals("get_job_status", out.get("poll"));
        assertEquals("deploy_project", out.get("tool"));
        assertEquals("MyConf", out.get("project"));
        assertEquals("Demo", out.get("infobase"));
        assertNull("итога ещё нет", out.get("deployed"));
        McpJob job = threaded.find((String) out.get("jobId")).orElseThrow();
        release.countDown();
        assertTrue(job.await(Duration.ofSeconds(10)));
        assertEquals(JobStatus.SUCCEEDED, job.status());
        assertEquals(Boolean.TRUE, job.result().get("deployed"));
    }

    @Test
    public void lockHeldUntilJobEnd() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        InfobaseDeployer deployer = blockingDeployer(project, ref, release);
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        InfobaseJobs asyncJobs = new InfobaseJobs(() -> threaded, Duration.ofMillis(300));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, asyncJobs)
            .call(args("waitSeconds", 0));

        String key = InfobaseLockKey.of(ref);
        try (InterProcessLock busy = InterProcessLock.acquire(key, "проба", Duration.ofMillis(100))) {
            fail("замок обязан держаться до конца задания, хотя ответ уже ушёл");
        } catch (LockTimeoutException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("deploy_project"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("project=MyConf"));
        }
        release.countDown();
        assertTrue(threaded.find((String) out.get("jobId")).orElseThrow().await(Duration.ofSeconds(10)));
        try (InterProcessLock free = InterProcessLock.acquire(key, "проба", Duration.ofMillis(300))) {
            assertTrue(free != null);
        }
    }

    @Test
    public void busyInfobase_refusesAfterLockWait() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        long t0 = System.nanoTime();
        try (InterProcessLock held = InterProcessLock.acquire(InfobaseLockKey.of(ref), "чужой держатель",
                Duration.ofMillis(300))) {
            new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());
            fail("занятая база: отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("чужой держатель"));
        }
        assertTrue("сперва ждём замок", java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) >= 250);
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any());
        assertTrue("задание не запускалось", jobs.list().isEmpty());
    }

    /** Повтор того же вызова: то же задание, без ожидания замка и без второго прогона. */
    @Test
    public void identicalCall_attachesToLiveJob_withoutWaitingForLock() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        InfobaseDeployer deployer = blockingDeployer(project, ref, release);
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        InfobaseJobs asyncJobs = new InfobaseJobs(() -> threaded, Duration.ofSeconds(30));
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, asyncJobs);

        Map<String, Object> first = tool.call(args("waitSeconds", 0));
        long t0 = System.nanoTime();
        Map<String, Object> second = tool.call(args("waitSeconds", 0, "timeoutSeconds", 120));
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertEquals(first.get("jobId"), second.get("jobId"));
        assertEquals(Boolean.TRUE, second.get("attachedToRunningJob"));
        assertEquals(threaded.find((String) first.get("jobId")).orElseThrow().startedAt().toString(),
            second.get("attachedJobStartedAt"));
        assertNull(first.get("attachedToRunningJob"));
        assertTrue("повтор не ждёт замок: " + elapsedMs, elapsedMs < 5_000);
        assertEquals(1, threaded.list().size());
        String warning = String.valueOf(second.get("warning"));
        assertTrue("повтор честно говорит, что нового запуска нет: " + warning, warning.contains((String) first.get("jobId")));
        release.countDown();
        assertTrue(threaded.find((String) first.get("jobId")).orElseThrow().await(Duration.ofSeconds(10)));
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.times(1)).deploy(any(), any(), any(DeployMode.class), any());

        Map<String, Object> third = tool.call(args("waitSeconds", 30));
        assertFalse("завершённое задание не подхватывается: это новый деплой", first.get("jobId").equals(third.get("jobId")));
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.times(2)).deploy(any(), any(), any(DeployMode.class), any());
    }

    /** Другой режим — другая операция: не подключается, а упирается в замок базы. */
    @Test
    public void differentMode_isNotAttached_refusedByLock() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        InfobaseDeployer deployer = blockingDeployer(project, ref, release);
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        InfobaseJobs asyncJobs = new InfobaseJobs(() -> threaded, Duration.ofMillis(300));
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, asyncJobs);

        Map<String, Object> first = tool.call(args("waitSeconds", 0));
        try {
            tool.call(args("waitSeconds", 0, "mode", "full"));
            fail("база занята другой операцией");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("mode=incremental"));
        } finally {
            release.countDown();
        }
        assertTrue(threaded.find((String) first.get("jobId")).orElseThrow().await(Duration.ofSeconds(10)));
    }

    /** Отменяемое задание доживает последние секунды: новый вызов к нему не подключается и получает отказ по замку. */
    @Test
    public void cancelRequestedJob_isNotAttached() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), any(DeployMode.class), any())).thenAnswer(inv -> {
            entered.countDown();
            release.await(30, java.util.concurrent.TimeUnit.SECONDS);
            return new InfobaseDeployer.DeployResult(true, 30_000L);
        });
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        InfobaseJobs asyncJobs = new InfobaseJobs(() -> threaded, Duration.ofMillis(300));
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, asyncJobs);

        Map<String, Object> first = tool.call(args("waitSeconds", 0));
        assertTrue("деплой идёт и замок занят", entered.await(10, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(threaded.cancel((String) first.get("jobId"), "проба").isPresent());
        try {
            tool.call(args("waitSeconds", 0));
            fail("база ещё занята отменяемым заданием");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("deploy_project"));
        } finally {
            release.countDown();
        }
        McpJob job = threaded.find((String) first.get("jobId")).orElseThrow();
        assertTrue(job.await(Duration.ofSeconds(10)));
        assertEquals(JobStatus.CANCELLED, job.status());
    }

    /** Отмена за время ожидания: отказ, а не успешный ответ. */
    @Test
    public void cancelledWithinWait_refused() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenThrow(new org.eclipse.core.runtime.OperationCanceledException());
        McpJobs local = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer,
                new InfobaseJobs(() -> local, Duration.ofMillis(300))).call(args());
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("операция отменена"));
        }
    }

    @Test
    public void call_timeoutSecondsOutOfRange_throws() throws ToolException {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.unique("Demo")).thenReturn(ref);

        DeployProjectTool tool = new DeployProjectTool(() -> root, registry, mock(InfobaseDeployer.class), infobaseJobs);
        for (int bad : new int[]{29, 3601}) {
            Map<String, Object> args = new HashMap<>();
            args.put("project", "MyConf"); args.put("infobase", "Demo"); args.put("timeoutSeconds", bad);
            try {
                tool.call(args);
                fail("expected ToolException for timeoutSeconds=" + bad);
            } catch (ToolException e) {
                assertTrue("expected '[30, 3600]' in message, was: " + e.getMessage(),
                    e.getMessage().contains("[30, 3600]"));
                assertTrue("expected the bad value in message, was: " + e.getMessage(),
                    e.getMessage().contains(String.valueOf(bad)));
            }
        }
    }

    @Test
    public void slowUpdate_noBug18Warning() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 60_000L, java.util.List.of(), java.util.List.of(),
                java.util.List.of(), 30_000L));

        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());

        assertNull(out.get("warning"));
    }

    private Map<String, Object> fastDeploy(java.util.List<String> changed, String equalityState) throws Exception {
        IProject project = openProject();
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 40_000L, changed, java.util.List.of(),
                java.util.List.of(), 949L));
        return new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null, p -> false,
            (p, r) -> equalityState, infobaseJobs).call(args());
    }

    /** Порог BUG-18 удалён: время ничего не доказывает, итог говорит applied. */
    @Test
    public void fastDeploy_noBug18Warning() throws Exception {
        Map<String, Object> out = fastDeploy(java.util.List.of("/P/Module.bsl"), "EQUAL");
        assertNull(String.valueOf(out.get("warning")), out.get("warning"));
    }

    // ---- T12: честный итог и предпроверка ----

    private Map<String, Object> deployWith(InfobaseDeployer.DeployResult result, java.util.List<Map<String, Object>> holders,
                                           SyncStateVerifier.Result state, DeployMode mode, boolean extension)
            throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(mode), any())).thenReturn(result);
        return new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null, p -> extension,
            (p, r) -> state, infobaseJobs, null, r -> holders, FullLoadFallback.none())
            .call(mode == DeployMode.FULL ? args("mode", "full") : args());
    }

    private static InfobaseDeployer.DeployResult dirty(Boolean before, Boolean after) {
        return new InfobaseDeployer.DeployResult(true, 40_000L, java.util.List.of(), java.util.List.of(),
            java.util.List.of(), 949L, before, after);
    }

    @Test
    public void dirtyThenClean_appliedTrue_noHoldersList() throws Exception {
        Map<String, Object> out = deployWith(dirty(true, false), java.util.List.of(), null, DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.TRUE, out.get("applied"));
        assertFalse(out.containsKey("reason"));
        assertEquals(java.util.List.of(), out.get("holders"));
    }

    private static InfobaseDeployer.DeployResult dirty(Boolean before, Boolean after, Boolean recordedChanged) {
        return new InfobaseDeployer.DeployResult(true, 40_000L, java.util.List.of(), java.util.List.of(),
            java.util.List.of(), 949L, before, after, recordedChanged);
    }

    @Test
    public void cleanBeforeAndAfter_noChanges() throws Exception {
        Map<String, Object> out = deployWith(dirty(false, false, false), java.util.List.of(), null, DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.FALSE, out.get("applied"));
        assertEquals("noChanges", out.get("reason"));
        assertEquals(Boolean.TRUE, out.get("deployed"));
    }

    /** D1: снимок не прочитан: «чисто» не даёт noChanges, ответ честно говорит, что неизвестно. */
    @Test
    public void cleanWithoutSnapshot_unverified() throws Exception {
        Map<String, Object> out = deployWith(dirty(false, false), java.util.List.of(), null, DeployMode.INCREMENTAL, true);
        assertEquals("unknown", out.get("applied"));
        assertEquals("unverified", out.get("reason"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("could not be read"));
    }

    /** D1: EDT отвечает «чисто», а снимок изменился (менеджер закрыт): правка дошла. */
    @Test
    public void cleanButRecordedChanged_applied() throws Exception {
        Map<String, Object> out = deployWith(dirty(false, false, true), java.util.List.of(), null, DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.TRUE, out.get("applied"));
        assertFalse(out.containsKey("reason"));
    }

    /** Снимок изменился, но расширение осталось грязным: загружено, и ответ называет остаток. */
    @Test
    public void recordedChangedStillDirty_appliedWithWarning() throws Exception {
        Map<String, Object> out = deployWith(dirty(true, true, true), java.util.List.of(), null, DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.TRUE, out.get("applied"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("still sees differences"));
    }

    @Test
    public void stillDirty_notApplied_warns() throws Exception {
        Map<String, Object> out = deployWith(dirty(true, true), java.util.List.of(), null, DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.FALSE, out.get("applied"));
        assertEquals("notApplied", out.get("reason"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("notApplied"));
    }

    /** Сам по себе EQUAL не подтверждает применение: без данных о грязности итог неизвестен. */
    @Test
    public void equalAlone_isUnknown_neverTrue() throws Exception {
        Map<String, Object> out = deployWith(dirty(null, null), java.util.List.of(),
            SyncStateVerifier.Result.unknown("EQUAL"), DeployMode.INCREMENTAL, true);
        assertEquals("unknown", out.get("applied"));
        assertEquals("EQUAL", ((Map<?, ?>) out.get("syncState")).get("equality"));
    }

    /** Открытый вопрос dep.A2: клиент держит базу, снимок мог обновиться, а применение не доказано. */
    @Test
    public void holders_downgradeTrueToUnknown() throws Exception {
        Map<String, Object> holder = new java.util.LinkedHashMap<>();
        holder.put("pid", 42L);
        Map<String, Object> out = deployWith(dirty(true, false), java.util.List.of(holder), null,
            DeployMode.INCREMENTAL, true);
        assertEquals("unknown", out.get("applied"));
        assertEquals(java.util.List.of(holder), out.get("holders"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("holders"));
    }

    /** Полная загрузка заливает и чистый проект: это не noChanges. */
    @Test
    public void fullLoad_cleanProject_isNotNoChanges() throws Exception {
        Map<String, Object> out = deployWith(dirty(false, false), java.util.List.of(), null, DeployMode.FULL, true);
        assertEquals("unknown", out.get("applied"));
        assertFalse(out.containsKey("reason"));
    }

    @Test
    public void platformCancel_appliedFalse() throws Exception {
        Map<String, Object> out = deployWith(new InfobaseDeployer.DeployResult(false, 30_000L), java.util.List.of(), null,
            DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.FALSE, out.get("deployed"));
        assertEquals(Boolean.FALSE, out.get("applied"));
        assertEquals("notApplied", out.get("reason"));
    }

    @Test
    public void syncStateWarning_inAnswer() throws Exception {
        Map<String, Object> out = deployWith(dirty(true, false), java.util.List.of(),
            new SyncStateVerifier.Result("EQUAL", false, 0, "снимок на диске другой"), DeployMode.INCREMENTAL, true);
        assertEquals(Boolean.FALSE, ((Map<?, ?>) out.get("syncState")).get("sameAsMemory"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("снимок на диске другой"));
    }

    /** Сбой списка держателей не роняет деплой и не подтверждает применение: «никто не держит» тут неизвестно. */
    @Test
    public void holdersFailure_warns() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenReturn(dirty(true, false));
        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, infobaseJobs, null, r -> { throw new IllegalStateException("CIM"); },
            FullLoadFallback.none()).call(args());
        assertEquals(Boolean.TRUE, out.get("deployed"));
        assertEquals("unknown", out.get("applied"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("CIM"));
    }

    // ---- раунд 1 ревью T12 ----

    @org.junit.Rule public org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    private static final String UUID_A = "31272f75-3a91-4ff2-831d-c63d3f72762c";
    private static final String UUID_B = "aaaaaaaa-3a91-4ff2-831d-c63d3f72762c";

    /** Открытый проект с настоящим Configuration.mdo в каталоге. */
    private IProject projectWithMdo() throws Exception {
        java.nio.file.Path root = tmp.newFolder().toPath();
        java.nio.file.Path mdo = root.resolve("src/Configuration/Configuration.mdo");
        java.nio.file.Files.createDirectories(mdo.getParent());
        java.nio.file.Files.write(mdo, ("<mdclass:Configuration xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" uuid=\""
            + UUID_A + "\"><name>P</name></mdclass:Configuration>").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        IProject project = openProject();
        when(project.getName()).thenReturn("MyConf");
        when(project.getLocation()).thenReturn(new org.eclipse.core.runtime.Path(root.toString()));
        return project;
    }

    private static DeployPrecheck configurationPrecheck(java.util.function.Supplier<EdtSyncSnapshot.Previous> previous) {
        return new DeployPrecheck(new DeployPrecheck.Sources() {
            @Override public Boolean isExtension(IProject project) { return false; }
            @Override public java.util.List<String> refresh(IProject project, java.util.List<String> warnings) {
                return java.util.List.of();
            }
            @Override public String awaitModel(IProject project) { return null; }
            @Override public String awaitFlow(InfobaseReference infobase, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max) { return null; }
            @Override public EdtSyncSnapshot.Previous previous(IProject project, InfobaseReference infobase) {
                return previous.get();
            }
            @Override public java.util.List<CheckMarker> markers(IProject project) { return java.util.List.of(); }
        });
    }

    private DeployProjectTool configurationTool(IProject project, InfobaseReference ref, InfobaseDeployer deployer,
                                                java.util.function.Supplier<EdtSyncSnapshot.Previous> previous) throws ToolException {
        return new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null, p -> false,
            (p, r) -> null, infobaseJobs, configurationPrecheck(previous), r -> java.util.List.of(),
            FullLoadFallback.none());
    }

    @Test public void lossRefusedBeforeLockAndAcceptIsForOneCall() throws Exception {
        var project = projectWithMdo();
        var ref = namedRef();
        var deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any(), any())).thenReturn(dirty(true,false));
        var checks = org.mockito.Mockito.spy(configurationPrecheck(() -> EdtSyncSnapshot.Previous.recorded(UUID_A)));
        var loss = new DataLossPlan.Loss("Catalog.X.Attribute.Y", DataLossPlan.Kind.DROPPED_PART);
        org.mockito.Mockito.doReturn(new DataLossPlan.Check("compared", java.util.List.of(loss),"UUID")).when(checks).dataLoss(project,ref);
        var tool = new DeployProjectTool(() -> rootWith(project),registryWith(ref),deployer,null,p -> false,
            (p,r) -> null,infobaseJobs,checks,r -> java.util.List.of(),FullLoadFallback.none());
        var refused = tool.call(args("skipPrecheck",true));
        assertEquals(true,refused.get("nothingStarted"));
        assertFalse(refused.containsKey("jobId"));
        assertTrue(jobs.list().isEmpty());
        org.mockito.Mockito.verify(deployer,org.mockito.Mockito.never()).deploy(any(),any(),any(DeployMode.class),any(),any());
        var accepted = tool.call(args("acceptDataLoss",true));
        assertEquals(true,accepted.get("deployed"));
        assertEquals(refused.get("dataLoss"),accepted.get("dataLoss"));
        assertEquals(true,tool.call(args()).get("nothingStarted"));
    }

    @Test public void baseDeploymentChecksDependentExtensionEvenWithAnotherMissingBaseline() throws Exception {
        var base = projectWithMdo();
        var ext = mock(IProject.class);
        when(ext.getName()).thenReturn("Ext");
        var missing = mock(IProject.class);
        when(missing.getName()).thenReturn("Missing");
        var ref = namedRef();
        var checks = org.mockito.Mockito.spy(configurationPrecheck(() -> EdtSyncSnapshot.Previous.recorded(UUID_A)));
        var loss = new DataLossPlan.Loss("Catalog.Test.Attribute.Obsolete", DataLossPlan.Kind.DROPPED_PART);
        var empty = new DataLossPlan.Check("compared", java.util.List.of(), "");
        org.mockito.Mockito.doReturn(empty).when(checks).dataLoss(base, ref);
        org.mockito.Mockito.doReturn(new DataLossPlan.Check("compared", java.util.List.of(loss), "")).when(checks).dataLoss(ext, ref);
        org.mockito.Mockito.doReturn(DataLossPlan.Check.unavailable("Нет снимка")).when(checks).dataLoss(missing, ref);
        var result = checks.dataLossFor(java.util.List.of(base, ext, missing), ref);
        assertTrue(result.refused(false));
        assertEquals("notCompared", result.status());
        assertEquals("Ext", result.losses().get(0).project());
        assertEquals(loss.fqn(), result.losses().get(0).fqn());
        assertTrue(result.note().contains("Missing"));
    }

    @Test public void absentLossSourceWarnsWithoutPreventingStartup() throws Exception {
        var project = projectWithMdo();
        var ref = namedRef();
        var deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any(), any())).thenReturn(dirty(true,false));
        var out = configurationTool(project,ref,deployer,() -> EdtSyncSnapshot.Previous.recorded(UUID_A)).call(args());
        assertEquals("notCompared",out.get("dataLossCheck"));
        assertEquals(true,out.get("deployed"));
        assertTrue(out.containsKey("dataLossNote"));
    }

    /** Полная загрузка через сам инструмент: отказ без задания, allowFullLoad пропускает, skipPrecheck нет. */
    @Test
    public void fullLoadRefusal_throughTool() throws Exception {
        IProject project = projectWithMdo();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any(), any())).thenReturn(dirty(true, false));
        DeployProjectTool tool = configurationTool(project, ref, deployer, () -> EdtSyncSnapshot.Previous.recorded(UUID_B));
        for (Object[] extra : new Object[][] {{}, {"skipPrecheck", true}}) {
            try {
                tool.call(args(extra));
                fail("полная загрузка основной конфигурации");
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("FULL load"));
                assertTrue(e.getMessage(), e.getMessage().contains(UUID_B));
            }
        }
        assertTrue("задание не запускалось", jobs.list().isEmpty());
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any(), any());

        Map<String, Object> out = tool.call(args("allowFullLoad", true));
        assertEquals("full", ((Map<?, ?>) out.get("precheck")).get("loadMode"));
    }

    @Test
    public void undeterminedLoadMode_refusedThroughTool() throws Exception {
        IProject project = projectWithMdo();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        try {
            configurationTool(project, ref, deployer, () -> EdtSyncSnapshot.Previous.failed("EDT загружается")).call(args());
            fail("режим не определён");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("режим загрузки не определён"));
            assertTrue(e.getMessage(), e.getMessage().contains("allowFullLoad"));
        }
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any(), any());
    }

    /** UUID снимка сменился за время ожиданий: под замком тот же отказ, обновления нет. */
    @Test
    public void loadModeChangedUnderLock_refused_noUpdate() throws Exception {
        IProject project = projectWithMdo();
        InfobaseReference ref = namedRef();
        com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager sync =
            mock(com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager.class);
        InfobaseDeployer deployer = new InfobaseDeployer(sync,
            mock(com._1c.g5.v8.dt.core.platform.IBmModelManager.class), null);
        int[] asked = new int[1];
        DeployProjectTool tool = configurationTool(project, ref, deployer, () -> EdtSyncSnapshot.Previous.recorded(
            asked[0]++ == 0 ? UUID_A : UUID_B));
        try {
            tool.call(args());
            fail("под замком режим уже полный");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("FULL load"));
            assertTrue(e.getMessage(), e.getMessage().contains("Обновление не выполнено"));
            assertTrue(e.getMessage(), e.getMessage().contains("база осталась подключённой"));
        }
        assertEquals("в вызове и под замком", 2, asked[0]);
        org.mockito.Mockito.verify(sync, org.mockito.Mockito.never()).updateInfobase(any(), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean(), any());
        assertEquals(1, jobs.list().size());
        assertEquals(JobStatus.FAILED, jobs.list().get(0).status());
    }

    /** Рефреш предпроверки уже забрал правку мимо EDT: она в ответе, и «было чисто» не значит noChanges. */
    @Test
    public void precheckRefreshChanges_inAnswer_notNoChanges() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any(), any())).thenReturn(dirty(false, false));
        DeployPrecheck withChange = new DeployPrecheck(new DeployPrecheck.Sources() {
            @Override public Boolean isExtension(IProject p) { return true; }
            @Override public java.util.List<String> refresh(IProject p, java.util.List<String> warnings) {
                return java.util.List.of("/P/src/Module.bsl");
            }
            @Override public String awaitModel(IProject p) { return null; }
            @Override public String awaitFlow(InfobaseReference i, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max) { return null; }
            @Override public EdtSyncSnapshot.Previous previous(IProject p, InfobaseReference i) {
                return EdtSyncSnapshot.Previous.unavailable("нет API");
            }
            @Override public java.util.List<CheckMarker> markers(IProject p) { return java.util.List.of(); }
        });
        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, infobaseJobs, withChange, r -> java.util.List.of(), FullLoadFallback.none()).call(args());
        assertEquals(java.util.List.of("/P/src/Module.bsl"), out.get("changedResources"));
        assertEquals("unknown", out.get("applied"));
        assertFalse(out.containsKey("reason"));
    }

    /** Отмена пришла, а база не менялась: «база обновлена» было бы неправдой. */
    @Test
    public void stopWithNoChanges_notClaimedApplied() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenAnswer(inv -> {
            jobs.cancel(jobs.list().get(0).id(), "cancel_job");
            return dirty(false, false, false);
        });
        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs).call(args());
            fail("отменённое задание без применения: отказ");
        } catch (ToolException e) {
            assertFalse(e.getMessage(), e.getMessage().contains("база обновлена"));
        }
        McpJob job = jobs.list().get(0);
        assertEquals(JobStatus.CANCELLED, job.status());
        assertEquals(Boolean.FALSE, job.result().get("applied"));
        assertEquals("noChanges", job.result().get("reason"));
        assertFalse(job.result().containsKey("appliedDespiteStop"));
    }

    /** Бюджет вызова исчерпан подготовкой: сразу jobId, хотя просили ждать. */
    @Test
    public void callBudgetSpent_answersJobIdAtOnce() throws Exception {
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        long t0 = System.nanoTime();
        Map<String, Object> out = new InfobaseJobs(() -> threaded, Duration.ofMillis(300)).startAndWait("deploy_project",
            "t", ref, "s", Duration.ofSeconds(60), null, ctx -> release.await(30, java.util.concurrent.TimeUnit.SECONDS),
            Map.of(), Duration.ofSeconds(30), t0 - InfobaseJobs.CALL_BUDGET.plusSeconds(1).toNanos());
        long ms = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        release.countDown();
        assertEquals("get_job_status", out.get("poll"));
        assertTrue("ответ без ожидания: " + ms, ms < 5_000);
    }

    /** Остаток меньше запрошенного: ждём остаток, а не waitSeconds. */
    @Test
    public void callBudgetRemainder_limitsWait() throws Exception {
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        long t0 = System.nanoTime();
        Map<String, Object> out = new InfobaseJobs(() -> threaded, Duration.ofMillis(300)).startAndWait("deploy_project",
            "t", ref, "s", Duration.ofSeconds(60), null, ctx -> release.await(30, java.util.concurrent.TimeUnit.SECONDS),
            Map.of(), Duration.ofSeconds(30), t0 - InfobaseJobs.CALL_BUDGET.minusSeconds(1).toNanos());
        long ms = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        release.countDown();
        assertEquals("get_job_status", out.get("poll"));
        assertTrue("остаток около секунды: " + ms, ms < 10_000);
    }

    /** Одинаковый вызов не висит на чужой предпроверке: у каждого своя, задание запускает успевший. */
    @Test
    public void identicalCall_doesNotWaitForForeignPrecheck() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch inPrecheck = new CountDownLatch(1);
        CountDownLatch releasePrecheck = new CountDownLatch(1);
        CountDownLatch releaseDeploy = new CountDownLatch(1);
        int[] calls = new int[1];
        DeployPrecheck slowFirst = new DeployPrecheck(new DeployPrecheck.Sources() {
            @Override public Boolean isExtension(IProject p) { return true; }
            @Override public java.util.List<String> refresh(IProject p, java.util.List<String> warnings) {
                return java.util.List.of();
            }
            @Override public String awaitModel(IProject p) {
                boolean first;
                synchronized (calls) {
                    first = calls[0]++ == 0;
                }
                if (first) {
                    inPrecheck.countDown();
                    try {
                        releasePrecheck.await(30, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return null;
            }
            @Override public String awaitFlow(InfobaseReference i, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max) { return null; }
            @Override public EdtSyncSnapshot.Previous previous(IProject p, InfobaseReference i) {
                return EdtSyncSnapshot.Previous.unavailable("нет API");
            }
            @Override public java.util.List<CheckMarker> markers(IProject p) { return java.util.List.of(); }
        });
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), any(DeployMode.class), any(), any())).thenAnswer(inv -> {
            releaseDeploy.await(30, java.util.concurrent.TimeUnit.SECONDS);
            return dirty(true, false);
        });
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null, p -> true,
            (p, r) -> null, new InfobaseJobs(() -> threaded, Duration.ofMillis(300)), slowFirst, r -> java.util.List.of(),
            FullLoadFallback.none());
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<Map<String, Object>> first = pool.submit(() -> tool.call(args("waitSeconds", 0)));
            assertTrue(inPrecheck.await(10, java.util.concurrent.TimeUnit.SECONDS));
            Map<String, Object> second = pool.submit(() -> tool.call(args("waitSeconds", 0)))
                .get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("RUNNING", second.get("status"));
            releasePrecheck.countDown();
            Map<String, Object> firstAnswer = first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(second.get("jobId"), firstAnswer.get("jobId"));
            assertEquals(Boolean.TRUE, firstAnswer.get("attachedToRunningJob"));
        } finally {
            releasePrecheck.countDown();
            releaseDeploy.countDown();
            pool.shutdownNow();
        }
    }

    private static DeployPrecheck precheck(java.util.function.Consumer<java.util.List<CheckMarker>> markers,
                                           boolean extension, int[] runs) {
        return new DeployPrecheck(new DeployPrecheck.Sources() {
            @Override public Boolean isExtension(IProject project) { return extension; }
            @Override public java.util.List<String> refresh(IProject project, java.util.List<String> warnings) {
                return java.util.List.of();
            }
            @Override public String awaitModel(IProject project) { return null; }
            @Override public String awaitFlow(InfobaseReference infobase, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max) { return null; }
            @Override public EdtSyncSnapshot.Previous previous(IProject project, InfobaseReference infobase) {
                return EdtSyncSnapshot.Previous.unavailable("нет API");
            }
            @Override public java.util.List<CheckMarker> markers(IProject project) {
                runs[0]++;
                java.util.List<CheckMarker> out = new java.util.ArrayList<>();
                markers.accept(out);
                return out;
            }
        });
    }

    private static final CheckMarker BLOCKER = new CheckMarker("id", "P", "src/m.bsl", 3, "info", "BslEditor", "other",
        "Переменная 'Т' не определена [Сервер]", null, "TRIVIAL", "undefined-variable", false, null, false);

    @Test
    public void precheckRefusal_noJobNoDeploy() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, infobaseJobs, precheck(m -> m.add(BLOCKER), true, new int[1]),
            r -> java.util.List.of(), FullLoadFallback.none());
        try {
            tool.call(args());
            fail("блокер расширения: отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не определена"));
            assertTrue(e.getMessage(), e.getMessage().contains("skipPrecheck"));
        }
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any(), any());
        assertTrue("задание не запускалось", jobs.list().isEmpty());
    }

    @Test
    public void skipPrecheck_deploysAndReports() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any(), any())).thenReturn(dirty(true, false));
        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, infobaseJobs, precheck(m -> m.add(BLOCKER), true, new int[1]),
            r -> java.util.List.of(), FullLoadFallback.none()).call(args("skipPrecheck", true));
        assertEquals(Boolean.TRUE, out.get("deployed"));
        Map<?, ?> report = (Map<?, ?>) out.get("precheck");
        assertEquals("unknown", report.get("loadMode"));
        assertEquals(1, report.get("compileBlockers"));
        assertTrue(String.valueOf(report.get("warnings")), String.valueOf(report.get("warnings")).contains("skipPrecheck"));
        assertEquals("тот же отчёт в итоге задания", report,
            jobs.find((String) out.get("jobId")).orElseThrow().result().get("precheck"));
    }

    @Test
    public void activeFlowStopsDeploymentEvenWhenSkippingMarkerChecks() throws Exception {
        var project = openProject();
        var ref = namedRef();
        var checks = precheck(m -> {}, true, new int[1]);
        var busy = org.mockito.Mockito.spy(checks);
        org.mockito.Mockito.doReturn("EDT сейчас синхронизирует эту базу")
            .when(busy).awaitNoActiveFlow(eq(ref), any(), eq(0));
        var deployer = mock(InfobaseDeployer.class);
        var tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, infobaseJobs, busy, r -> java.util.List.of(), FullLoadFallback.none());
        try {
            tool.call(args("skipPrecheck", true, "waitIfBusySeconds", 0));
            fail("Деплой при занятой базе");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("синхронизирует"));
        }
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any(), any());
    }

    @Test
    public void schema_hasSkipPrecheck() throws ToolException {
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(openProject()), registryWith(namedRef()),
            mock(InfobaseDeployer.class), infobaseJobs);
        assertTrue(((Map<?, ?>) tool.inputSchema().get("properties")).containsKey("skipPrecheck"));
    }

    /**
     * Подключённый вызов не запускал деплой: applied чужого задания не значит, что дошла свежая правка. Предпроверка при
     * подключении не повторяется, предупреждение и поля T11 на месте.
     */
    @Test
    public void attachedCall_appliedNotClaimed_fieldsKept() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        CountDownLatch release = new CountDownLatch(1);
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), any(DeployMode.class), any(), any())).thenAnswer(inv -> {
            release.await(30, java.util.concurrent.TimeUnit.SECONDS);
            return dirty(true, false);
        });
        McpJobs threaded = new McpJobs(threads(), Clock.systemUTC());
        int[] runs = new int[1];
        DeployProjectTool tool = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null,
            p -> true, (p, r) -> null, new InfobaseJobs(() -> threaded, Duration.ofMillis(300)),
            precheck(m -> { }, true, runs), r -> java.util.List.of(), FullLoadFallback.none());

        Map<String, Object> first = tool.call(args("waitSeconds", 0));
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(1_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            release.countDown();
        });
        releaser.setDaemon(true);
        releaser.start();
        Map<String, Object> second = tool.call(args("waitSeconds", 30));

        assertEquals(first.get("jobId"), second.get("jobId"));
        assertEquals(Boolean.TRUE, second.get("attachedToRunningJob"));
        assertTrue(second.containsKey("attachedJobStartedAt"));
        assertEquals("unknown", second.get("applied"));
        assertEquals(Boolean.TRUE, second.get("attachedJobApplied"));
        assertEquals("итог самого задания не меняется", Boolean.TRUE, second.get("deployed"));
        String warning = String.valueOf(second.get("warning"));
        assertTrue(warning, warning.contains("attached to job"));
        assertTrue(warning, warning.contains("attachedJobApplied"));
        assertEquals("предпроверка не повторяется", 1, runs[0]);
        assertEquals(Boolean.TRUE, threaded.find((String) first.get("jobId")).orElseThrow().result().get("applied"));
    }

    /** Остановка после обновления: честный итог T11 рядом с applied. */
    @Test
    public void appliedDespiteStop_keptWithApplied() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenAnswer(inv -> {
            jobs.cancel(jobs.list().get(0).id(), "cancel_job");
            return dirty(true, false);
        });
        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, infobaseJobs)
            .call(args());
        assertEquals(Boolean.TRUE, out.get("appliedDespiteStop"));
        assertEquals(Boolean.TRUE, out.get("applied"));
        assertEquals("CANCELLED", out.get("status"));
        assertEquals(949L, ((Number) out.get("updateMs")).longValue());
    }

    private static final class MemoryStore implements FullLoadFallback.Store {
        final java.util.List<String> sets = new java.util.ArrayList<>();
        String value = "true";

        @Override public String get() { return value; }

        @Override public void set(String newValue) {
            value = newValue;
            sets.add(newValue);
        }
    }

    private Map<String, Object> deployWithFallback(MemoryStore store, InfobaseDeployer deployer, IProject project,
                                                   InfobaseReference ref, boolean extension, Object... extra)
            throws Exception {
        return new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, null, p -> extension,
            (p, r) -> null, infobaseJobs, null, r -> java.util.List.of(), new FullLoadFallback(store)).call(args(extra));
    }

    @Test
    public void fallbackSettingRestored_afterConfigurationDeploy() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        MemoryStore store = new MemoryStore();
        String[] during = new String[1];
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenAnswer(inv -> {
            during[0] = store.value;
            return dirty(true, false);
        });
        deployWithFallback(store, deployer, project, ref, false);
        assertEquals("откат в полную загрузку выключен на время деплоя", "false", during[0]);
        assertEquals("true", store.value);
    }

    @Test
    public void fallbackSettingRestored_whenDeployFails() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        MemoryStore store = new MemoryStore();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenThrow(new ToolException("deploy failed: X"));
        try {
            deployWithFallback(store, deployer, project, ref, false);
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertEquals("true", store.value);
        }
    }

    @Test
    public void fallbackSetting_untouched_forExtensionAndAllowFullLoad() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        MemoryStore store = new MemoryStore();
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any())).thenReturn(dirty(true, false));
        deployWithFallback(store, deployer, project, ref, true);
        deployWithFallback(store, deployer, project, ref, false, "allowFullLoad", true);
        assertEquals(java.util.List.of(), store.sets);
    }

    /** Ассоциацию сменили между вызовом и замком: под замком это отказ, деплоя нет. */
    @Test
    public void associationChangedBeforeLock_refusedUnderLock() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        when(ref.getName()).thenReturn("Demo");
        InfobaseReference other = mock(InfobaseReference.class);
        when(other.getName()).thenReturn("Другая");
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation demo =
            mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation.class);
        org.mockito.Mockito.doReturn(java.util.List.of(ref)).when(demo).getInfobases();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation moved =
            mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation.class);
        org.mockito.Mockito.doReturn(java.util.List.of(other)).when(moved).getInfobases();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc =
            mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        when(assoc.getAssociation(project)).thenReturn(Optional.of(demo)).thenReturn(Optional.of(moved));
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        try {
            new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, assoc, p -> true, (p, r) -> null,
                infobaseJobs).call(args());
            fail("под замком база уже чужая");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Другая"));
        }
        org.mockito.Mockito.verify(deployer, org.mockito.Mockito.never()).deploy(any(), any(), any(DeployMode.class), any());
    }

    /** Потерянная связь проекта с базой: предупреждение остаётся, предпроверка и деплой не блокируются. */
    @Test
    public void lostAssociation_warnsAndDeploys() throws Exception {
        IProject project = openProject();
        InfobaseReference ref = namedRef();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc =
            mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        when(assoc.getAssociation(project)).thenReturn(Optional.empty());
        InfobaseDeployer deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any(), any())).thenReturn(dirty(true, false));
        Map<String, Object> out = new DeployProjectTool(() -> rootWith(project), registryWith(ref), deployer, assoc,
            p -> true, (p, r) -> null, infobaseJobs, precheck(m -> { }, true, new int[1]), r -> java.util.List.of(),
            FullLoadFallback.none()).call(args());
        String warning = String.valueOf(out.get("warning"));
        assertTrue(warning, warning.contains("не связан"));
        assertEquals("одно предупреждение, а не два одинаковых", warning.indexOf("не связан"), warning.lastIndexOf("не связан"));
        assertEquals(Boolean.TRUE, out.get("deployed"));
    }
}
