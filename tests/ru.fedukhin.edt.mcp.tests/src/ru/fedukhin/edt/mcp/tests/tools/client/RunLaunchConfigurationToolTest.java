package ru.fedukhin.edt.mcp.tests.tools.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IProcess;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.client.RunLaunchConfigurationTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchConfigService;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchPreflight;

public class RunLaunchConfigurationToolTest {

    private Path home;
    private String savedHome;

    /** Замки баз - в каталоге теста, не в домашнем каталоге пользователя. */
    @Before
    public void up() throws Exception {
        savedHome = System.getProperty(McpHome.SYS_PROP);
        home = Files.createTempDirectory("edt-mcp-launch-");
        System.setProperty(McpHome.SYS_PROP, home.toString());
    }

    @After
    public void down() {
        if (savedHome == null) System.clearProperty(McpHome.SYS_PROP);
        else System.setProperty(McpHome.SYS_PROP, savedHome);
    }

    /** Package-private test seam (probeMs=0) — достаём рефлексией из соседнего пакета. */
    private static RunLaunchConfigurationTool tool(LaunchConfigService service) throws Exception {
        return tool(service, preflight("UPDATED", null));
    }

    private static RunLaunchConfigurationTool tool(LaunchConfigService service, LaunchPreflight preflight)
            throws Exception {
        McpJobs registry = new McpJobs(ru.fedukhin.edt.mcp.core.jobs.JobLauncher.synchronous(), Clock.systemUTC());
        return tool(service, preflight, () -> registry);
    }

    private static RunLaunchConfigurationTool tool(LaunchConfigService service, LaunchPreflight preflight,
                                                   Supplier<McpJobs> jobs) throws Exception {
        Constructor<RunLaunchConfigurationTool> ctor = RunLaunchConfigurationTool.class
            .getDeclaredConstructor(LaunchConfigService.class, LaunchPreflight.class, Supplier.class, long.class);
        ctor.setAccessible(true);
        return ctor.newInstance(service, preflight, jobs, 0L);
    }

    /** Подставная предпроверка: состояние приложения базы так, как его видит EDT. */
    private static LaunchPreflight preflight(String state, String error) {
        return preflight(state, error, false, infobase());
    }

    private static InfobaseReference infobase() {
        InfobaseReference ib = mock(InfobaseReference.class);
        when(ib.getName()).thenReturn("Демо");
        return ib;
    }

    private static LaunchPreflight preflight(String state, String error, boolean web, InfobaseReference ib) {
        LaunchPreflight preflight = mock(LaunchPreflight.class);
        when(preflight.inspect(org.mockito.ArgumentMatchers.any()))
            .thenReturn(new LaunchPreflight.Target("Проект", ib, web, state, error, "Проект"));
        return preflight;
    }

    @Test public void testSelectorUsesUnsavedCopyForExactTarget() throws Exception {
        var service = mock(LaunchConfigService.class);
        var cfg = mock(ILaunchConfiguration.class);
        var copy = mock(org.eclipse.debug.core.ILaunchConfigurationWorkingCopy.class);
        when(service.findByName("Профиль")).thenReturn(cfg);
        when(cfg.getWorkingCopy()).thenReturn(copy);
        var ib = infobase();
        var id = java.util.UUID.randomUUID();
        when(ib.getUuid()).thenReturn(id);
        var tool = tool(service, preflight("UPDATED", null, false, ib));
        when(service.diagnosticUser(copy, ib)).thenReturn("ПользовательИзНастроек");
        var profile = tool.prepareTest("Профиль", "Проект", id, "EDT_MCP_TESTS=...");
        assertEquals("ПользовательИзНастроек", profile.user());
        verify(copy).setAttribute(LaunchConfigService.ATTR_STARTUP_OPTION, "EDT_MCP_TESTS=...");
        verify(copy, never()).doSave();
        assertEquals(copy, profile.configuration());
        org.junit.Assert.assertThrows(ToolException.class, () -> tool.prepareTest("Профиль", "Чужой", id, "selector"));
        org.junit.Assert.assertThrows(ToolException.class, () -> tool.prepareTest("Профиль", "Проект", java.util.UUID.randomUUID(), "selector"));
        org.junit.Assert.assertThrows(ToolException.class, () -> tool(service, preflight("UNKNOWN", null, false, ib))
            .prepareTest("Профиль", "Проект", id, "selector"));
    }

    private static LaunchConfigService serviceReturning(String name, Optional<ILaunch> result)
            throws Exception {
        return serviceReturning(name, result, false);
    }

    private static LaunchConfigService serviceReturning(String name, Optional<ILaunch> result, boolean canceled)
            throws Exception {
        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getName()).thenReturn(name);
        LaunchConfigService service = mock(LaunchConfigService.class);
        when(service.findByName(name)).thenReturn(cfg);
        when(service.launch(eq(cfg), eq("run"), org.mockito.ArgumentMatchers.any())).thenReturn(new LaunchConfigService.Attempt(result.orElse(null), canceled));
        when(service.launch(eq(cfg), eq("debug"), org.mockito.ArgumentMatchers.any())).thenReturn(new LaunchConfigService.Attempt(result.orElse(null), canceled));
        return service;
    }

    private static IProcess aliveProcess(String label) {
        IProcess p = mock(IProcess.class);
        when(p.getLabel()).thenReturn(label);
        when(p.isTerminated()).thenReturn(false);
        return p;
    }

    /** Запуск с одним живым процессом; процесс создаётся ДО when() — вложенное стаббинг ломает Mockito. */
    private static ILaunch aliveLaunch() {
        IProcess alive = aliveProcess("1cv8c.exe");
        ILaunch launch = mock(ILaunch.class);
        when(launch.getProcesses()).thenReturn(new IProcess[] { alive });
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[0]);
        return launch;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> call(RunLaunchConfigurationTool tool, Map<String, Object> args)
            throws Exception {
        return (Map<String, Object>) tool.call(args);
    }

    @Test
    public void call_happy_reportsProcessesAlive() throws Exception {
        IProcess alive = aliveProcess("1cv8c.exe");   // мок ДО when(): вложенное стаббинг ломает Mockito
        ILaunch launch = mock(ILaunch.class);
        when(launch.getProcesses()).thenReturn(new IProcess[] { alive });
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[0]);
        LaunchConfigService service = serviceReturning("Upiter Тонкий клиент", Optional.of(launch));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Upiter Тонкий клиент");
        Map<String, Object> out = call(tool(service), args);

        assertEquals(Boolean.TRUE, out.get("completed"));
        assertEquals("run", out.get("mode"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> processes = (List<Map<String, Object>>) out.get("processes");
        assertEquals(1, processes.size());
        assertEquals("1cv8c.exe", processes.get(0).get("label"));
        assertEquals(Boolean.FALSE, processes.get(0).get("terminated"));
        assertEquals(0, ((Number) out.get("debugTargets")).intValue());
        assertNull("живой запуск не требует warning", out.get("warning"));
    }

    /** 1cv8 сообщает отказ только exit-кодом: мгновенно умерший процесс — это warning, не success. */
    @Test
    public void call_processDiedImmediately_warnsWithExitCode() throws Exception {
        IProcess dead = mock(IProcess.class);
        when(dead.getLabel()).thenReturn("1cv8c.exe");
        when(dead.isTerminated()).thenReturn(true);
        when(dead.getExitValue()).thenReturn(1);
        ILaunch launch = mock(ILaunch.class);
        when(launch.getProcesses()).thenReturn(new IProcess[] { dead });
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[0]);
        LaunchConfigService service = serviceReturning("Upiter Тонкий клиент", Optional.of(launch));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Upiter Тонкий клиент");
        Map<String, Object> out = call(tool(service), args);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> processes = (List<Map<String, Object>>) out.get("processes");
        assertEquals(1, ((Number) processes.get(0).get("exitCode")).intValue());
        assertNotNull("мёртвый клиент должен сопровождаться warning", out.get("warning"));
    }

    @Test
    public void call_debugMode_reportsDebugTargets() throws Exception {
        IProcess alive = aliveProcess("1cv8c.exe");
        IDebugTarget target = mock(IDebugTarget.class);
        ILaunch launch = mock(ILaunch.class);
        when(launch.getProcesses()).thenReturn(new IProcess[] { alive });
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[] { target });
        LaunchConfigService service = serviceReturning("Upiter Тонкий клиент", Optional.of(launch));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Upiter Тонкий клиент");
        args.put("mode", "debug");
        Map<String, Object> out = call(tool(service), args);

        assertEquals("debug", out.get("mode"));
        assertEquals(1, ((Number) out.get("debugTargets")).intValue());
    }

    /** Таймаут запуска — не ошибка: completed=false и пояснение, запуск продолжается в фоне. */
    @Test
    public void call_timeout_reportsNotCompleted() throws Exception {
        LaunchConfigService service = serviceReturning("Долгая", Optional.of(aliveLaunch()));
        var queued = new java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<org.eclipse.core.runtime.IProgressMonitor>>();
        var registry = new McpJobs((title, body, skipped) -> {
            queued.set(body);
            return skipped;
        }, Clock.systemUTC());
        var tool = tool(service, preflight("UPDATED", null), () -> registry);
        var args = Map.<String, Object>of("name", "Долгая", "waitSeconds", 0);
        var out = call(tool, args);
        assertEquals(Boolean.FALSE, out.get("completed"));
        assertTrue(out.containsKey("launched"));
        assertNull(out.get("launched"));
        assertNotNull(out.get("note"));
        assertEquals("get_job_status", out.get("poll"));
        var attached = call(tool, args);
        assertEquals(out.get("jobId"), attached.get("jobId"));
        assertEquals(Boolean.TRUE, attached.get("attachedToRunningJob"));
        queued.get().accept(new org.eclipse.core.runtime.NullProgressMonitor());
        var job = registry.find((String) out.get("jobId")).orElseThrow();
        assertEquals(Boolean.TRUE, job.result().get("completed"));
        assertEquals(Boolean.TRUE, job.result().get("launched"));
        verify(service).launch(org.mockito.ArgumentMatchers.any(), eq("run"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    public void notUpdated_refusedWithoutAllowProjectSync() throws Exception {
        LaunchConfigService service = serviceReturning("Грязный", Optional.empty());
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Грязный");
        try {
            tool(service, preflight("INCREMENTAL_UPDATE_REQUIRED", null)).call(args);
            fail("запуск, заливающий проект, обязан отказать");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ATTR_PROJECT_NAME"));
            assertTrue(e.getMessage(), e.getMessage().contains("run_client"));
            assertTrue(e.getMessage(), e.getMessage().contains("allowProjectSync"));
        }
        verify(service, never()).launch(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    public void updated_launches() throws Exception {
        ILaunch launch = aliveLaunch();
        LaunchConfigService service = serviceReturning("Чистый", Optional.of(launch));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Чистый");
        Map<String, Object> out = call(tool(service, preflight("UPDATED", null)), args);
        assertEquals(Boolean.TRUE, out.get("completed"));
        assertNull(out.get("warning"));
        assertNull(out.get("projectSync"));
    }

    /** Состояние не получено: неизвестность не выдаётся за чистый проект - отказ. */
    @Test
    public void retryWhileDelegateIgnoresCancelKeepsOriginalJob() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        ILaunch launch = aliveLaunch();
        var service = serviceReturning("Профиль", Optional.of(launch));
        var cfg = service.findByName("Профиль");
        when(service.launch(eq(cfg), eq("run"), org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            entered.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return new LaunchConfigService.Attempt(launch, false);
        });
        var jobs = new McpJobs((title, body, skipped) -> {
            java.util.concurrent.CompletableFuture.runAsync(() -> body.accept(new org.eclipse.core.runtime.NullProgressMonitor()));
            return () -> { };
        }, Clock.systemUTC());
        var tool = tool(service, preflight("UPDATED", null), () -> jobs);
        var args = Map.<String, Object>of("name", "Профиль", "waitSeconds", 0);
        String id = (String) call(tool, args).get("jobId");
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            jobs.cancel(id, "test");
            var retry = call(tool, args);
            assertEquals(id, retry.get("jobId"));
            assertEquals(true, retry.get("attachedToRunningJob"));
        } finally {
            release.countDown();
        }
        var job = jobs.find(id).orElseThrow();
        assertTrue(job.await(Duration.ofSeconds(5)));
        assertEquals(true, job.result().get("launched"));
        verify(service).launch(eq(cfg), eq("run"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    public void stateUnknown_refusedWithoutAllowProjectSync() throws Exception {
        LaunchConfigService service = serviceReturning("Неясный", Optional.empty());
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Неясный");
        try {
            tool(service, preflight(null, "сервис приложений EDT недоступен")).call(args);
            fail("неизвестное состояние обязано отказывать");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("run_client"));
            assertTrue(e.getMessage(), e.getMessage().contains("сервис приложений EDT недоступен"));
        }
        verify(service, never()).launch(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    public void stateUnknown_allowProjectSync_launches() throws Exception {
        ILaunch launch = aliveLaunch();
        LaunchConfigService service = serviceReturning("Неясный", Optional.of(launch));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Неясный");
        args.put("allowProjectSync", true);
        Map<String, Object> out = call(tool(service, preflight(null, "сервис приложений EDT недоступен")), args);
        assertEquals(Boolean.TRUE, out.get("completed"));
        assertEquals(Boolean.TRUE, out.get("stateUnknown"));
        assertTrue(String.valueOf(out.get("warning")).contains("сервис приложений EDT недоступен"));
    }

    @Test
    public void allowProjectSync_launches() throws Exception {
        ILaunch launch = aliveLaunch();
        LaunchConfigService service = serviceReturning("Грязный", Optional.of(launch));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Грязный");
        args.put("allowProjectSync", true);
        Map<String, Object> out = call(tool(service, preflight("FULL_UPDATE_REQUIRED", null)), args);
        assertEquals(Boolean.TRUE, out.get("completed"));
        assertEquals(Boolean.TRUE, out.get("projectSync"));
        assertTrue(String.valueOf(out.get("warning")).contains("FULL_UPDATE_REQUIRED"));
    }

    @Test
    public void allowProjectSync_stringFalseIsRejected() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("name", "X");
        args.put("allowProjectSync", "false");
        try {
            tool(mock(LaunchConfigService.class)).call(args);
            fail("строка вместо boolean должна отказывать (A26)");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("allowProjectSync"));
        }
    }

    @Test
    public void canceledMonitor_reportedAbandoned() throws Exception {
        LaunchConfigService service = serviceReturning("Отмена", Optional.of(aliveLaunch()), true);
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Отмена");
        Map<String, Object> out = call(tool(service), args);
        assertEquals("FAILED", out.get("status"));
        assertEquals(Boolean.TRUE, out.get("abandoned"));
        assertEquals(Boolean.FALSE, out.get("launched"));
        assertNotNull(out.get("warning"));
    }

    @Test
    public void noProcessesNoTargets_warns() throws Exception {
        ILaunch launch = mock(ILaunch.class);
        when(launch.getProcesses()).thenReturn(new IProcess[0]);
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[0]);
        LaunchConfigService service = serviceReturning("Пусто", Optional.of(launch));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Пусто");
        Map<String, Object> out = call(tool(service), args);
        assertEquals("FAILED", out.get("status"));
        assertEquals(Boolean.TRUE, out.get("abandoned"));
        assertEquals(Boolean.FALSE, out.get("launched"));
        assertNotNull(out.get("warning"));
    }

    /** DitriXNew: веб-клиент сам удаляет launch, процессов нет - это не брошенный запуск. */
    @Test
    public void webClientRemovedLaunch_notReportedAbandoned() throws Exception {
        ILaunch launch = mock(ILaunch.class);
        when(launch.getProcesses()).thenReturn(new IProcess[0]);
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[0]);
        LaunchConfigService service = serviceReturning("Веб", Optional.of(launch));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Веб");
        Map<String, Object> out = call(tool(service, preflight("UPDATED", null, true, infobase())), args);
        assertNull(out.get("abandoned"));
        assertTrue(out.containsKey("launched"));
        assertNull(out.get("launched"));
    }

    @Test
    public void aliveProcess_reportedLaunchedTrue() throws Exception {
        LaunchConfigService service = serviceReturning("Живой", Optional.of(aliveLaunch()));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Живой");
        assertEquals(Boolean.TRUE, call(tool(service), args).get("launched"));
    }

    @Test
    public void infobaseBusy_refusedNamingJob() throws Exception {
        InfobaseReference ib = infobase();
        String key = InfobaseLockKey.of(ib);
        McpJobs jobs = new McpJobs((title, body, skipped) -> {
            if (title.contains("run_launch_configuration")) body.accept(new org.eclipse.core.runtime.NullProgressMonitor());
            return skipped;
        }, Clock.systemUTC());
        LaunchConfigService service = serviceReturning("Занято", Optional.empty());
        try (InterProcessLock held = InterProcessLock.acquire(key, "deploy_project pid=1", Duration.ofSeconds(1))) {
            String jobId = jobs.start("deploy_project", "проба", null, ctx -> { }, null, key).id();
            Map<String, Object> args = new HashMap<>();
            args.put("name", "Занято");
            try {
                tool(service, preflight("UPDATED", null, false, ib), () -> jobs).call(args);
                fail("занятая база обязана отказывать");
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("занята"));
                assertTrue(e.getMessage(), e.getMessage().contains(jobId));
                assertTrue(e.getMessage(), e.getMessage().contains("allowBusyInfobase"));
            }
        }
        verify(service, never()).launch(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    public void allowBusyInfobase_launchesWithWarning() throws Exception {
        InfobaseReference ib = infobase();
        LaunchConfigService service = serviceReturning("Занято", Optional.of(aliveLaunch()));
        try (InterProcessLock held = InterProcessLock.acquire(InfobaseLockKey.of(ib), "restore pid=1",
                Duration.ofSeconds(1))) {
            Map<String, Object> args = new HashMap<>();
            args.put("name", "Занято");
            args.put("allowBusyInfobase", true);
            Map<String, Object> out = call(tool(service, preflight("UPDATED", null, false, ib)), args);
            assertEquals(Boolean.TRUE, out.get("launched"));
            assertTrue(String.valueOf(out.get("warning")).contains("занята"));
        }
    }

    @Test
    public void unknownInfobase_allowProjectSync_warnsBusyNotChecked() throws Exception {
        LaunchConfigService service = serviceReturning("Без базы", Optional.of(aliveLaunch()));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Без базы");
        args.put("allowProjectSync", true);
        Map<String, Object> out = call(tool(service, preflight(null, "базу не определить", false, null)), args);
        assertEquals(Boolean.TRUE, out.get("completed"));
        assertTrue(String.valueOf(out.get("warning")).contains("занятость базы не проверена"));
    }

    @Test
    public void unknownInfobase_refusalHasNoPlaceholder() throws Exception {
        LaunchConfigService service = serviceReturning("Без базы", Optional.empty());
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Без базы");
        try {
            tool(service, preflight(null, "базу не определить", false, null)).call(args);
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), !e.getMessage().contains("?"));
            assertTrue(e.getMessage(), e.getMessage().contains("run_client"));
        }
    }

    @Test
    public void call_invalidMode_throws() throws Exception {
        LaunchConfigService service = mock(LaunchConfigService.class);
        Map<String, Object> args = new HashMap<>();
        args.put("name", "X");
        args.put("mode", "profile");
        try {
            tool(service).call(args);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("profile"));
        }
    }

    @Test
    public void call_timeoutOutOfRange_throws() throws Exception {
        LaunchConfigService service = mock(LaunchConfigService.class);
        Map<String, Object> args = new HashMap<>();
        args.put("name", "X");
        args.put("timeoutSeconds", 5);
        try {
            tool(service).call(args);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("timeoutSeconds"));
        }
    }

    @Test
    public void call_missingName_throws() throws Exception {
        try {
            tool(mock(LaunchConfigService.class)).call(new HashMap<>());
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("name"));
        }
    }
}
