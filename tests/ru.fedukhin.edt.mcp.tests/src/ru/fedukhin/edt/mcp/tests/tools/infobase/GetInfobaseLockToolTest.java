package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.tools.infobase.GetInfobaseLockTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

public class GetInfobaseLockToolTest {

    private final InfobaseReference ref = mock(InfobaseReference.class);
    private final InfobaseRegistry registry = mock(InfobaseRegistry.class);

    public GetInfobaseLockToolTest() {
        when(ref.getName()).thenReturn("t-" + UUID.randomUUID());
        when(registry.findByName("Demo")).thenReturn(Optional.of(ref));
    }

    private Map<String, Object> call() throws ToolException {
        return new GetInfobaseLockTool(registry).call(Map.of("infobase", "Demo"));
    }

    @Test
    public void freeLock_reportsNoHolder() throws Exception {
        Map<String, Object> out = call();

        assertEquals("Demo", out.get("infobase"));
        assertEquals(Boolean.FALSE, out.get("locked"));
        assertNull(out.get("holder"));
        assertEquals(InfobaseLockKey.of(ref), out.get("key"));
    }

    @Test
    public void heldLock_reportsHolderAndThisProcess() throws Exception {
        try (InterProcessLock held = InterProcessLock.acquire(InfobaseLockKey.of(ref), "deploy_project project=X pid=1",
                Duration.ofMillis(300))) {
            Map<String, Object> out = call();

            assertEquals(Boolean.TRUE, out.get("locked"));
            assertEquals("deploy_project project=X pid=1", out.get("holder"));
            assertEquals(Boolean.TRUE, out.get("heldByThisProcess"));
        }
    }

    /** В файле замка текст держателя остаётся и после снятия: это не значит, что база занята. */
    @Test
    public void releasedLock_staleHolderTextNotReported() throws Exception {
        String key = InfobaseLockKey.of(ref);
        try (InterProcessLock held = InterProcessLock.acquire(key, "старый держатель", Duration.ofMillis(300))) {
            assertTrue(held != null);
        }
        assertTrue("предпосылка теста: файл хранит текст", InterProcessLock.holderOf(key).isPresent());

        Map<String, Object> out = call();

        assertEquals(Boolean.FALSE, out.get("locked"));
        assertNull(out.get("holder"));
    }

    /** Осмотр замок не занимает: следующий захват проходит сразу. */
    @Test
    public void inspecting_doesNotKeepLock() throws Exception {
        call();
        try (InterProcessLock again = InterProcessLock.acquire(InfobaseLockKey.of(ref), "проба", Duration.ZERO)) {
            assertTrue(again != null);
        }
    }

    @Test
    public void unknownInfobase_refused() {
        when(registry.findByName("None")).thenReturn(Optional.empty());
        try {
            new GetInfobaseLockTool(registry).call(Map.of("infobase", "None"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("None"));
        }
    }

    @Test
    public void doesNotClaimInfobaseData() {
        assertFalse(new GetInfobaseLockTool(registry).returnsInfobaseData());
    }
}
