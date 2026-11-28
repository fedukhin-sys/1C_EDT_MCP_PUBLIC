package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.PreviousStatus;
import ru.fedukhin.edt.mcp.tools.infobase.internal.FullLoadFallback;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseHolders;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncStateVerifier;

/** Части предпроверки и итога деплоя: UUID снимка, держатели базы, сверка снимка, настройка отката. */
public class DeployPrecheckSupportTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private final InfobaseReference ref = mock(InfobaseReference.class);

    private static IProject project(String name) {
        IProject p = mock(IProject.class);
        when(p.getName()).thenReturn(name);
        return p;
    }

    private SyncV2Fakes.FakeHolder holderWith(SyncV2Fakes.FakeState state) throws Exception {
        Path dir = tmp.newFolder().toPath();
        return SyncV2Fakes.holder(new SyncV2Fakes.FakeStore(dir.resolve("c.xml"), dir.resolve("ext")), state);
    }

    private static SyncV2Fakes.FakeState state(String uuid) {
        return new SyncV2Fakes.FakeState(1L, uuid, Map.of(), Map.of(), "gen");
    }

    // ---- UUID снимка ----

    @Test
    public void previous_holderInMemory_recorded() throws Exception {
        SyncV2Fakes.SnapshotDelegate delegate = new SyncV2Fakes.SnapshotDelegate(holderWith(state("U")));
        EdtSyncSnapshot.Previous previous = EdtSyncSnapshot.previous(delegate, project("Conf"), ref);
        assertEquals(PreviousStatus.RECORDED, previous.status());
        assertEquals("U", previous.uuid());
        assertFalse("держатель не создаётся", delegate.calls.contains("findOrCreateProjectInfobaseSynchronizationStateHolder"));
    }

    @Test
    public void previous_extension_readsOwnState() throws Exception {
        SyncV2Fakes.FakeState main = state("MAIN");
        main.getExtensionSyncStates().put("Ext", state("EXT"));
        SyncV2Fakes.SnapshotDelegate delegate = new SyncV2Fakes.SnapshotDelegate(holderWith(main));
        delegate.storeProject = project("Conf");
        assertEquals("EXT", EdtSyncSnapshot.previous(delegate, project("Ext"), ref).uuid());
        assertEquals("новое расширение: своей записи нет", PreviousStatus.NONE,
            EdtSyncSnapshot.previous(delegate, project("Новое"), ref).status());
    }

    /** После перезапуска EDT держателя ещё нет: снимок с диска, иначе ложный отказ на каждом первом деплое. */
    @Test
    public void previous_noHolder_readsDisk() throws Exception {
        SyncV2Fakes.SnapshotDelegate delegate = new SyncV2Fakes.SnapshotDelegate(null);
        delegate.storeLocation = tmp.newFolder().toPath();
        InfobaseSynchronizationStateStore.persisted = state("DISK");
        assertEquals("DISK", EdtSyncSnapshot.previous(delegate, project("Conf"), ref).uuid());
        assertFalse(delegate.calls.contains("findOrCreateProjectInfobaseSynchronizationStateHolder"));
    }

    /** Новый uuid базы: каталога снимка нет, EDT пойдёт в полную загрузку. */
    @Test
    public void previous_noHolderNoDirectory_none() throws Exception {
        SyncV2Fakes.SnapshotDelegate delegate = new SyncV2Fakes.SnapshotDelegate(null);
        delegate.storeLocation = tmp.getRoot().toPath().resolve("нет");
        var previous = EdtSyncSnapshot.previous(delegate, project("Conf"), ref);
        assertEquals(PreviousStatus.NONE, previous.status());
        assertTrue(previous.snapshotAbsent());
    }

    @Test
    public void previous_blankUuid_none() throws Exception {
        var prior = EdtSyncSnapshot.previous(new SyncV2Fakes.SnapshotDelegate(holderWith(state(""))), project("Conf"), ref);
        assertFalse(prior.snapshotAbsent());
        assertEquals(PreviousStatus.NONE, EdtSyncSnapshot.previous(
            new SyncV2Fakes.SnapshotDelegate(holderWith(state(""))), project("Conf"), ref).status());
    }

    /** Ветка EDT без внутреннего API: режим неизвестен, а не «полная загрузка». */
    @Test
    public void previous_noInternalApi_unavailable() {
        EdtSyncSnapshot.Previous previous = EdtSyncSnapshot.previous(new Object(), project("Conf"), ref);
        assertEquals(PreviousStatus.UNAVAILABLE, previous.status());
        assertTrue(previous.reason(), previous.reason().contains("calculateStoreProject"));
    }

    /** Снимок не читается: API есть, сбой временный, это не «старая ветка». */
    @Test
    public void previous_readFailure_failed() throws Exception {
        SyncV2Fakes.FakeHolder holder = holderWith(state("U"));
        SyncV2Fakes.SnapshotDelegate delegate = new SyncV2Fakes.SnapshotDelegate(null) {
        };
        delegate.storeLocation = tmp.newFolder().toPath();
        InfobaseSynchronizationStateStore.persisted = new Object() {
            @Override public int hashCode() {
                return 1;
            }
        };
        assertEquals("состояние без геттеров другой версии: нет метода, значит API нет", PreviousStatus.UNAVAILABLE,
            EdtSyncSnapshot.previous(delegate, project("Conf"), ref).status());
        InfobaseSynchronizationStateStore.failure = new IllegalStateException("битый индекс");
        try {
            EdtSyncSnapshot.Previous previous = EdtSyncSnapshot.previous(delegate, project("Conf"), ref);
            assertEquals(PreviousStatus.FAILED, previous.status());
            assertTrue(previous.reason(), previous.reason().contains("битый индекс"));
        } finally {
            InfobaseSynchronizationStateStore.failure = null;
        }
        assertEquals("U", EdtSyncSnapshot.previous(new SyncV2Fakes.SnapshotDelegate(holder), project("Conf"), ref).uuid());
    }

    @Test
    public void syncV2_transientFailure_failed_missing_unavailable() {
        IllegalStateException loading = new IllegalStateException("EDT загружается");
        assertEquals(PreviousStatus.FAILED, new ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2(() -> {
            throw loading;
        }).previousConfiguration(project("Conf"), ref).status());
        assertEquals(PreviousStatus.UNAVAILABLE, new ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2(() -> null)
            .previousConfiguration(project("Conf"), ref).status());
    }

    /** Только нет класса API значит старую ветку; сбой инициализации и прочие LinkageError — сбой, а не отсутствие. */
    @Test
    public void syncV2_linkageErrors() {
        assertEquals(PreviousStatus.UNAVAILABLE, new ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2(() -> {
            throw new NoClassDefFoundError("нет класса");
        }).previousConfiguration(project("Conf"), ref).status());
        for (LinkageError error : List.of(new ExceptionInInitializerError("сбой инициализации"),
                new IncompatibleClassChangeError("несовместимо"), new NoSuchMethodError("нет метода"))) {
            EdtSyncSnapshot.Previous previous = new ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2(() -> {
                throw error;
            }).previousConfiguration(project("Conf"), ref);
            assertEquals(error.toString(), PreviousStatus.FAILED, previous.status());
            assertTrue(previous.reason(), previous.reason().contains("пока недоступен"));
        }
    }

    @Test
    public void recorded_carriesConfigurationUuid() throws Exception {
        SyncV2Fakes.SnapshotDelegate delegate = new SyncV2Fakes.SnapshotDelegate(holderWith(state("U")));
        assertEquals("U", EdtSyncSnapshot.read(delegate, project("Conf"), ref, List.of(), false)
            .memory().get("Conf").configurationUuid());
    }

    // ---- держатели ----

    private static Map<String, Object> process(long pid, String image, String infobase, boolean agent) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("pid", pid);
        e.put("image", image);
        e.put("infobase", infobase);
        e.put("startedAt", null);
        e.put("foreign", true);
        if (agent) e.put("agentMode", true);
        return e;
    }

    @Test
    public void holders_fileBase_filtersOtherAgentAndDebugServer() {
        List<Map<String, Object>> out = InfobaseHolders.filter(List.of(
            process(1, "1cv8c.exe", "E:\\Bases\\Demo\\", false),
            process(2, "1cv8c.exe", "E:\\Bases\\Other", false),
            process(3, "1cv8.exe", "E:\\Bases\\Demo", true),
            process(4, "dbgs.exe", null, false),
            process(5, "1cv8c.exe", null, false)),
            InfobaseHolders.target("File=\"E:\\bases\\demo\";"));
        List<Object> pids = new ArrayList<>();
        for (Map<String, Object> holder : out) pids.add(holder.get("pid"));
        assertEquals("своя база и база неизвестна", List.of(1L, 5L), pids);
        assertFalse("служебное поле сканера не в ответе", out.get(0).containsKey("foreign"));
    }

    @Test
    public void holders_serverBase() {
        assertEquals("srv:1541\\demo", InfobaseHolders.target("Srvr=\"srv:1541\";Ref=\"Demo\";"));
        assertEquals(1, InfobaseHolders.filter(List.of(process(1, "1cv8c.exe", "SRV:1541\\Demo", false),
            process(2, "1cv8c.exe", "srv:1541\\Другая", false)), "srv:1541\\demo").size());
    }

    @Test
    public void holders_addressUnknown_countsAllClients() {
        assertNull(InfobaseHolders.target(null));
        assertNull(InfobaseHolders.target("нечто"));
        assertEquals(1, InfobaseHolders.filter(List.of(process(1, "1cv8c.exe", "E:\\Bases\\Any", false)), null).size());
    }

    // ---- запрос к CIM ----

    /** Как зависший powershell: вывод не идёт, пайп открыт, процесс жив, пока его не уничтожат. */
    private static final class HungProcess extends Process {
        final java.io.PipedInputStream silent;
        volatile boolean destroyed;

        HungProcess() throws java.io.IOException {
            silent = new java.io.PipedInputStream(new java.io.PipedOutputStream());
        }

        @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
        @Override public java.io.InputStream getInputStream() { return silent; }
        @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException {
            Thread.sleep(unit.toMillis(timeout));
            return false;
        }
        @Override public int exitValue() { throw new IllegalThreadStateException(); }
        @Override public boolean isAlive() { return !destroyed; }
        @Override public void destroy() { destroyed = true; }
        @Override public Process destroyForcibly() {
            destroyed = true;
            return this;
        }
    }

    private static final class FinishedProcess extends Process {
        private final String output;
        private final int exit;

        FinishedProcess(String output, int exit) {
            this.output = output;
            this.exit = exit;
        }

        @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
        @Override public java.io.InputStream getInputStream() {
            return new java.io.ByteArrayInputStream(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
        @Override public int waitFor() { return exit; }
        @Override public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) { return true; }
        @Override public int exitValue() { return exit; }
        @Override public boolean isAlive() { return false; }
        @Override public void destroy() { }
    }

    @Test
    public void commandLines_hungProcess_destroyedByLimit() throws Exception {
        HungProcess hung = new HungProcess();
        long t0 = System.nanoTime();
        Map<Long, String> out = ru.fedukhin.edt.mcp.core.ipc.ForeignProcessScanner.readCommandLines(() -> hung, 200L);
        long ms = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue("сбой — пусто: " + out, out.isEmpty());
        assertTrue("процесс уничтожен", hung.destroyed);
        assertTrue("вернулись по пределу, а не по чтению пайпа: " + ms, ms < 5_000);
    }

    @Test
    public void commandLines_readAndFailure() {
        assertEquals(Map.of(12L, "1cv8c.exe /F\"E:\\B\""), ru.fedukhin.edt.mcp.core.ipc.ForeignProcessScanner
            .readCommandLines(() -> new FinishedProcess("12\t1cv8c.exe /F\"E:\\B\"\nмусор\n", 0), 1_000L));
        assertTrue("ненулевой код: частичному выводу не верим", ru.fedukhin.edt.mcp.core.ipc.ForeignProcessScanner
            .readCommandLines(() -> new FinishedProcess("12\tx\n", 1), 1_000L).isEmpty());
        assertTrue("процесс не запустился", ru.fedukhin.edt.mcp.core.ipc.ForeignProcessScanner.readCommandLines(() -> {
            throw new java.io.IOException("нет powershell");
        }, 1_000L).isEmpty());
    }

    // ---- сверка снимка ----

    private static EdtSyncSnapshot.Recorded recorded(byte[] signature) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("src/a.bsl", signature);
        return new EdtSyncSnapshot.Recorded(files, 1L);
    }

    @Test
    public void verifier_sameAsMemory() {
        SyncStateVerifier.Result r = SyncStateVerifier.summarize("P", "EQUAL", new EdtSyncSnapshot.Read(
            Map.of("P", recorded(new byte[] {1})), null, Map.of("P", recorded(new byte[] {1})), null));
        assertEquals("EQUAL", r.equality());
        assertEquals(Boolean.TRUE, r.sameAsMemory());
        assertNull(r.warning());
        assertEquals("EQUAL", r.toMap().get("equality"));
        assertEquals(Boolean.TRUE, r.toMap().get("sameAsMemory"));
    }

    @Test
    public void verifier_diskDiffers_warns() {
        SyncStateVerifier.Result r = SyncStateVerifier.summarize("P", "EQUAL", new EdtSyncSnapshot.Read(
            Map.of("P", recorded(new byte[] {1})), null, Map.of("P", recorded(new byte[] {2})), null));
        assertEquals(Boolean.FALSE, r.sameAsMemory());
        assertTrue(r.warning(), r.warning().contains("на диске"));
    }

    @Test
    public void verifier_emptySignatures_warns() {
        SyncStateVerifier.Result r = SyncStateVerifier.summarize("P", "NOT_EQUAL", new EdtSyncSnapshot.Read(
            Map.of("P", recorded(null)), null, Map.of("P", recorded(null)), null));
        assertEquals(1, r.emptySignatures());
        assertEquals(1, r.toMap().get("emptySignatures"));
        assertTrue(r.warning(), r.warning().contains("без подписи"));
    }

    @Test
    public void verifier_snapshotNotRead_unknown() {
        SyncStateVerifier.Result r = SyncStateVerifier.summarize("P", null,
            new EdtSyncSnapshot.Read(null, "нет", null, "нет"));
        assertNull(r.sameAsMemory());
        assertNull(r.warning());
    }

    // ---- настройка отката ----

    private static class MemoryStore implements FullLoadFallback.Store {
        String value;

        @Override public String get() {
            return value;
        }

        @Override public void set(String newValue) {
            value = newValue;
        }
    }

    @Test
    public void fallback_disablesAndRestoresAbsentValue() {
        MemoryStore store = new MemoryStore();
        FullLoadFallback.Restore restore = new FullLoadFallback(store).disable();
        assertEquals("false", store.value);
        restore.run();
        assertNull(store.value);
    }

    /** Запись не удалась: деплой не считается держателем, и следующий снова выключит настройку. */
    @Test
    public void fallback_failedWrite_notCounted() {
        MemoryStore store = new MemoryStore() {
            boolean fail = true;

            @Override public void set(String newValue) {
                if (fail) {
                    fail = false;
                    throw new IllegalStateException("настройки недоступны");
                }
                super.set(newValue);
            }
        };
        store.value = "true";
        FullLoadFallback fallback = new FullLoadFallback(store);
        try {
            fallback.disable();
            org.junit.Assert.fail("ожидался сбой записи");
        } catch (IllegalStateException e) {
            assertEquals("true", store.value);
        }
        fallback.disable().run();
        assertEquals("true", store.value);
    }

    /** Два одновременных деплоя: вернуть настройку может только последний, иначе она останется выключенной. */
    @Test
    public void fallback_nested_restoresOnLastOnly() {
        MemoryStore store = new MemoryStore();
        store.value = "true";
        FullLoadFallback fallback = new FullLoadFallback(store);
        FullLoadFallback.Restore first = fallback.disable();
        FullLoadFallback.Restore second = fallback.disable();
        first.run();
        first.run();
        assertEquals("повторный вызов не считается вторым возвратом", "false", store.value);
        second.run();
        assertEquals("true", store.value);
    }
}
