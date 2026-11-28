package ru.fedukhin.edt.mcp.tests.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.Bounded;

public class BoundedTest {

    private static Instant in(long millis) {
        return Instant.now().plusMillis(millis);
    }

    @Test
    public void returnsValue() throws Exception {
        assertEquals("ok", Bounded.call(() -> "ok", in(10_000), "проба"));
    }

    @Test
    public void timeout_namesOperation() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        try {
            Bounded.call(() -> { never.await(); return null; }, in(100), "ожидание модели X");
            fail("ожидался отказ по сроку");
        } catch (Bounded.TimedOut e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ожидание модели X"));
        }
    }

    @Test
    public void deadlinePassed_doesNotStart() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        try {
            Bounded.call(() -> { ran.set(true); return null; }, Instant.now().minusSeconds(1), "проба");
            fail("ожидался отказ по сроку");
        } catch (Bounded.TimedOut e) {
            assertFalse(e.started());
            assertTrue(e.getMessage(), e.getMessage().contains("ничего не тронуто"));
        }
        assertFalse("работа не должна стартовать после дедлайна", ran.get());
    }

    @Test
    public void startedThenTimeout_reportsUnknown() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        try {
            Bounded.call(() -> { inside.countDown(); never.await(); return null; }, in(300), "запись");
            fail("ожидался отказ по сроку");
        } catch (Bounded.TimedOut e) {
            assertTrue(e.started());
            assertTrue(e.getMessage(), e.getMessage().contains("исход неизвестен"));
            assertTrue(e.getMessage(), e.getMessage().contains("Вслепую не повторять"));
        }
        assertEquals(0, inside.getCount());
    }

    @Test
    public void interruptsWorker() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        try {
            Bounded.call(() -> {
                inside.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    interrupted.countDown();
                }
                return null;
            }, in(300), "проба");
            fail("ожидался отказ по сроку");
        } catch (Bounded.TimedOut expected) {
            // нужный исход
        }
        assertTrue("рабочий поток должен получить прерывание", interrupted.await(10, TimeUnit.SECONDS));
    }

    @Test
    public void interruptedCaller_notReportedAsTimeout() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        Thread caller = Thread.currentThread();
        Thread interrupter = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                return;
            }
            caller.interrupt();
        });
        interrupter.setDaemon(true);
        interrupter.start();
        try {
            Bounded.call(() -> { never.await(); return null; }, in(30_000), "проба");
            fail("ожидалось прерывание");
        } catch (InterruptedException expected) {
            assertTrue("флаг прерывания восстановлен", Thread.interrupted());
        } catch (Bounded.TimedOut e) {
            fail("прерывание вызывающего прочитано как «срок вышел»");
        }
    }

    @Test
    public void interruptFlagOnEntry_isRestored_andDoesNotBreakWork() throws Exception {
        Thread.currentThread().interrupt();
        try {
            assertEquals("ok", Bounded.call(() -> "ok", in(10_000), "проба"));
            assertTrue("флаг прерывания вернулся", Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void exceptionPropagates() {
        IOException boom = new IOException("сбой");
        AtomicReference<Exception> caught = new AtomicReference<>();
        try {
            Bounded.call(() -> { throw boom; }, in(10_000), "проба");
        } catch (Exception e) {
            caught.set(e);
        }
        assertSame(boom, caught.get());
    }

    @Test
    public void workerIsNamedDaemon() throws Exception {
        AtomicReference<Thread> t = new AtomicReference<>();
        Bounded.call(() -> { t.set(Thread.currentThread()); return null; }, in(10_000), "моя операция");
        assertTrue(t.get().isDaemon());
        assertTrue(t.get().getName(), t.get().getName().contains("моя-операция"));
    }

    /** Работа, которой не дали стартовать до срока, не стартует и позже: «не начато» остаётся верным. */
    @Test
    public void abandonedBeforeStart_neverRuns_andReportsNotStarted() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean ran = new AtomicBoolean();
        // Рабочий поток задерживается на чтении часов (медленный старт), а потом видит время до дедлайна.
        java.time.Clock slowWorkerClock = new java.time.Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() {
                if (Thread.currentThread().getName().startsWith("edt-mcp-bounded")) {
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return Instant.now().minusSeconds(3600);
                }
                return Instant.now();
            }
        };
        try {
            Bounded.call(() -> { ran.set(true); return null; }, in(200), "медленный старт", slowWorkerClock);
            fail("ожидался отказ по сроку");
        } catch (Bounded.TimedOut e) {
            assertFalse("работа не начата", e.started());
        }
        release.countDown();
        Thread.sleep(200); // даём рабочему потоку шанс (неверно) стартовать: ожидание ограничено, не цикл
        assertFalse("брошенная работа не должна стартовать", ran.get());
    }
}
