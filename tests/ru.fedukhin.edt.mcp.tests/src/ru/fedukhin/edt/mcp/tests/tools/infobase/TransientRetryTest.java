package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.file.NoSuchFileException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.infobase.internal.TransientRetry;

public class TransientRetryTest {

    @Test
    public void retriesOnceThenSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        String r = TransientRetry.once(() -> {
            if (calls.incrementAndGet() == 1) throw new IllegalArgumentException("Infobase X is already connected");
            return "ok";
        }, TransientRetry.ALREADY_CONNECTED, 1L);
        assertEquals("ok", r);
        assertEquals(2, calls.get());
    }

    @Test
    public void secondFailure_propagates() {
        AtomicInteger calls = new AtomicInteger();
        try {
            TransientRetry.once(() -> {
                calls.incrementAndGet();
                throw new IllegalArgumentException("Infobase X is already connected");
            }, TransientRetry.ALREADY_CONNECTED, 1L);
            fail("ожидался второй сбой");
        } catch (Exception e) {
            assertTrue(e instanceof IllegalArgumentException);
        }
        assertEquals(2, calls.get());
    }

    @Test
    public void otherError_notRetried() {
        AtomicInteger calls = new AtomicInteger();
        try {
            TransientRetry.once(() -> {
                calls.incrementAndGet();
                throw new IllegalStateException("другое");
            }, TransientRetry.ALREADY_CONNECTED, 1L);
            fail("ожидалось исключение");
        } catch (Exception e) {
            assertTrue(e instanceof IllegalStateException);
        }
        assertEquals(1, calls.get());
    }

    @Test
    public void predicates_lookThroughCauseChain() {
        assertTrue(TransientRetry.ALREADY_CONNECTED.test(
            new RuntimeException("обёртка", new IllegalArgumentException("Infobase X is already connected"))));
        assertTrue(TransientRetry.FLOW_RACE.test(new RuntimeException("обёртка",
            new NoSuchFileException("C:\\ws\\.metadata\\ib-sync\\flows\\17"))));
        assertFalse(TransientRetry.FLOW_RACE.test(new RuntimeException("is already connected")));
        assertFalse(TransientRetry.ALREADY_CONNECTED.test(new RuntimeException("прочее")));
    }
}
