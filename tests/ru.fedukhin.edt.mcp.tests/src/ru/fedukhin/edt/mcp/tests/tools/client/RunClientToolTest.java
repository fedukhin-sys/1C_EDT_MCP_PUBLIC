package ru.fedukhin.edt.mcp.tests.tools.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.client.RunClientTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import ru.fedukhin.edt.mcp.tools.client.internal.ClientLauncher;
import ru.fedukhin.edt.mcp.tools.client.internal.ClientProcessRegistry;
import ru.fedukhin.edt.mcp.tools.client.internal.InfobaseLookup;

public class RunClientToolTest {

    private String savedHome;

    /** Замки баз - в каталоге теста, не в домашнем каталоге пользователя. */
    @Before
    public void up() throws Exception {
        savedHome = System.getProperty(McpHome.SYS_PROP);
        System.setProperty(McpHome.SYS_PROP, Files.createTempDirectory("edt-mcp-runclient-").toString());
    }

    @After
    public void down() {
        if (savedHome == null) System.clearProperty(McpHome.SYS_PROP);
        else System.setProperty(McpHome.SYS_PROP, savedHome);
    }

    private static RunClientTool tool(InfobaseLookup lookup, ClientLauncher launcher, McpJobs jobs) throws Exception {
        Constructor<RunClientTool> ctor = RunClientTool.class.getDeclaredConstructor(InfobaseLookup.class,
            ClientLauncher.class, ClientProcessRegistry.class, Supplier.class);
        ctor.setAccessible(true);
        return ctor.newInstance(lookup, launcher, new ClientProcessRegistry(), (Supplier<McpJobs>) () -> jobs);
    }

    private static InfobaseReference infobase() {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        return ref;
    }

    private static Process aliveProcess() {
        Process p = mock(Process.class);
        when(p.pid()).thenReturn(7L);
        when(p.isAlive()).thenReturn(true);
        return p;
    }

    private static McpJobs idleJobs() {
        return new McpJobs((t, w, n) -> () -> { }, Clock.systemUTC());
    }

    private static InfobaseLookup lookupOf(InfobaseReference ref) {
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Demo")).thenReturn(Optional.of(ref));
        return lookup;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> call(RunClientTool tool, Map<String, Object> args) throws Exception {
        return (Map<String, Object>) tool.call(args);
    }

    @Test
    public void infobaseBusy_refusedNamingJob() throws Exception {
        InfobaseReference ref = infobase();
        ClientLauncher launcher = mock(ClientLauncher.class);
        McpJobs jobs = idleJobs();
        String key = InfobaseLockKey.of(ref);
        try (InterProcessLock held = InterProcessLock.acquire(key, "deploy_project Demo pid=1",
                Duration.ofSeconds(1))) {
            String jobId = jobs.start("deploy_project", "проба", null, ctx -> { }, null, key).id();
            Map<String, Object> args = new HashMap<>();
            args.put("infobase", "Demo");
            try {
                call(tool(lookupOf(ref), launcher, jobs), args);
                fail("занятая база обязана отказывать");
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(jobId));
                assertTrue(e.getMessage(), e.getMessage().contains("allowBusyInfobase"));
            }
        }
        verify(launcher, org.mockito.Mockito.never()).launch(any(), any(), any(), any(), any(), any());
    }

    @Test public void acceptsExternalFileAndStartupParam() throws Exception {
        var path = Files.createTempFile(java.nio.file.Path.of(System.getProperty(McpHome.SYS_PROP)), "Приемка ", ".epf");
        var ref = infobase();
        var launcher = mock(ClientLauncher.class);
        var process = aliveProcess();
        when(launcher.launch(ref, "thin", null, null, path, "тест с пробелами")).thenReturn(process);
        var out = call(tool(lookupOf(ref), launcher, idleJobs()),
            Map.of("infobase", "Demo", "executeFile", path.toString(), "startupParam", "тест с пробелами"));
        assertEquals(7L, out.get("pid"));
    }

    @Test public void refusesMissingExternalFile() throws Exception {
        var launcher = mock(ClientLauncher.class);
        var tool = tool(lookupOf(infobase()), launcher, idleJobs());
        org.junit.Assert.assertThrows(ToolException.class,
            () -> call(tool, Map.of("infobase", "Demo", "executeFile", "missing.epf")));
        verify(launcher, org.mockito.Mockito.never()).launch(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void free_launches() throws Exception {
        InfobaseReference ref = infobase();
        Process p = aliveProcess();
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thin"), eq(null), eq(null), eq(null), eq(null))).thenReturn(p);
        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        Map<String, Object> out = call(tool(lookupOf(ref), launcher, idleJobs()), args);
        assertEquals(7L, ((Number) out.get("pid")).longValue());
        assertNull(out.get("warning"));
    }

    @Test
    public void allowBusy_launchesWithWarning() throws Exception {
        InfobaseReference ref = infobase();
        Process p = aliveProcess();
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thin"), eq(null), eq(null), eq(null), eq(null))).thenReturn(p);
        try (InterProcessLock held = InterProcessLock.acquire(InfobaseLockKey.of(ref), "restore pid=1",
                Duration.ofSeconds(1))) {
            Map<String, Object> args = new HashMap<>();
            args.put("infobase", "Demo");
            args.put("allowBusyInfobase", true);
            Map<String, Object> out = call(tool(lookupOf(ref), launcher, idleJobs()), args);
            assertEquals(7L, ((Number) out.get("pid")).longValue());
            assertTrue(String.valueOf(out.get("warning")).contains("занята"));
        }
    }

    @Test
    public void allowBusy_stringFalseIsRejected() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        args.put("allowBusyInfobase", "false");
        try {
            call(tool(lookupOf(infobase()), mock(ClientLauncher.class), idleJobs()), args);
            fail("строка вместо boolean");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("allowBusyInfobase"));
        }
    }

    @Test
    public void call_happy_returnsSessionFields() throws Exception {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Demo")).thenReturn(Optional.of(ref));

        Process p = mock(Process.class);
        when(p.pid()).thenReturn(99L);
        when(p.isAlive()).thenReturn(true);
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thin"), eq("u"), eq("pw"), eq(null), eq(null))).thenReturn(p);

        ClientProcessRegistry registry = new ClientProcessRegistry();

        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        args.put("user", "u");
        args.put("password", "pw");
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) new RunClientTool(lookup, launcher, registry).call(args);

        assertNotNull(out.get("sessionId"));
        UUID.fromString((String) out.get("sessionId"));   // valid UUID
        assertEquals(99L, ((Number) out.get("pid")).longValue());
        assertEquals("thin", out.get("clientType"));
        assertEquals("Demo", out.get("infobase"));
        assertNotNull(out.get("startedAt"));
        Instant.parse((String) out.get("startedAt"));     // valid ISO
    }

    @Test
    public void call_clientTypeOmitted_defaultsThinAndForwarded() throws Exception {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Demo")).thenReturn(Optional.of(ref));

        Process p = mock(Process.class);
        when(p.pid()).thenReturn(1L);
        when(p.isAlive()).thenReturn(true);
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thin"), eq(null), eq(null), eq(null), eq(null))).thenReturn(p);

        ClientProcessRegistry registry = new ClientProcessRegistry();

        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) new RunClientTool(lookup, launcher, registry).call(args);

        assertEquals("thin", out.get("clientType"));
        verify(launcher).launch(eq(ref), eq("thin"), eq(null), eq(null), eq(null), eq(null));
    }

    @Test
    public void call_clientTypeThick_passedThrough() throws Exception {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Demo")).thenReturn(Optional.of(ref));

        Process p = mock(Process.class);
        when(p.pid()).thenReturn(2L);
        when(p.isAlive()).thenReturn(true);
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thick"), eq(null), eq(null), eq(null), eq(null))).thenReturn(p);

        ClientProcessRegistry registry = new ClientProcessRegistry();

        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        args.put("clientType", "thick");
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) new RunClientTool(lookup, launcher, registry).call(args);

        assertEquals("thick", out.get("clientType"));
    }

    /**
     * 1cv8 при ошибке (нет прав, битая ИБ, отказ аутентификации) тихо умирает с exit=1
     * и без stderr — без probe'а инструмент рапортовал бы success на мёртвом процессе.
     */
    @Test
    public void call_processDiedImmediately_reportsAliveFalseAndExitCode() throws Exception {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Demo")).thenReturn(Optional.of(ref));

        Process p = mock(Process.class);
        when(p.pid()).thenReturn(42L);
        when(p.waitFor(anyLong(), any(TimeUnit.class))).thenReturn(true);   // успел завершиться
        when(p.exitValue()).thenReturn(1);
        when(p.isAlive()).thenReturn(false);
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thin"), eq(null), eq(null), eq(null), eq(null))).thenReturn(p);

        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) new RunClientTool(
            lookup, launcher, new ClientProcessRegistry()).call(args);

        assertEquals(Boolean.FALSE, out.get("alive"));
        assertEquals(1, ((Number) out.get("exitCode")).intValue());
        assertNotNull("мёртвый клиент должен сопровождаться warning", out.get("warning"));
    }

    @Test
    public void call_processStillAlive_reportsAliveTrueWithoutExitCode() throws Exception {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Demo")).thenReturn(Optional.of(ref));

        Process p = mock(Process.class);
        when(p.pid()).thenReturn(7L);
        when(p.waitFor(anyLong(), any(TimeUnit.class))).thenReturn(false);  // всё ещё работает
        when(p.isAlive()).thenReturn(true);
        ClientLauncher launcher = mock(ClientLauncher.class);
        when(launcher.launch(eq(ref), eq("thin"), eq(null), eq(null), eq(null), eq(null))).thenReturn(p);

        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Demo");
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) new RunClientTool(
            lookup, launcher, new ClientProcessRegistry()).call(args);

        assertEquals(Boolean.TRUE, out.get("alive"));
        assertNull("живой клиент не имеет exitCode", out.get("exitCode"));
        assertNull("живой клиент не требует warning", out.get("warning"));
    }

    @Test
    public void call_infobaseNotFound_throws() {
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByName("Missing")).thenReturn(Optional.empty());

        Map<String, Object> args = new HashMap<>();
        args.put("infobase", "Missing");
        try {
            new RunClientTool(lookup, mock(ClientLauncher.class), new ClientProcessRegistry()).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }
}
