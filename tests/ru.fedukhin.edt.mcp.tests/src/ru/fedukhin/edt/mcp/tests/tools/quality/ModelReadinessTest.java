package ru.fedukhin.edt.mcp.tests.tools.quality;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import org.eclipse.core.resources.IProject;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Тесты {@link ModelReadiness}: одно ожидание на проект и условия {@code isReady}. */
public class ModelReadinessTest {

    private final IProject project = mock(IProject.class);
    private final IBmModelManager bm = mock(IBmModelManager.class);
    private final IBmModel model = mock(IBmModel.class);
    private final IDerivedDataManager dd = mock(IDerivedDataManager.class);
    private final IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);

    private ModelReadiness ready() {
        when(bm.getModel(project)).thenReturn(model);
        when(bm.isLocked(project)).thenReturn(false);
        when(model.isDisposed()).thenReturn(false);
        when(provider.get(project)).thenReturn(dd);
        when(dd.isAllComputed()).thenReturn(true);
        return new ModelReadiness(bm, provider);
    }

    @Test public void hungWait_manyCallsShareOneThread() throws Exception {
        AtomicInteger started = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch waiterRunning = new CountDownLatch(1);
        doAnswer(inv -> { started.incrementAndGet(); waiterRunning.countDown(); release.await(); return null; })
                .when(bm).waitModelSynchronization(any(IProject.class));
        ModelReadiness r = new ModelReadiness(bm, provider);

        for (int i = 0; i < 5; i++) {
            ModelReadiness.SyncOutcome o = r.awaitSynchronization(project, 50);
            assertEquals(ModelReadiness.SyncStatus.TIMEOUT, o.status());
        }
        assertEquals(1, r.activeWaiters());
        // Пять вызовов - один поток ожидания. Считаем до отпускания: после него поток может успеть завершиться,
        // и честный следующий вызов тогда запустит новое ожидание (раньше тест на это полагался по времени).
        assertTrue("ожидание должно начаться", waiterRunning.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1, started.get());
        release.countDown();
        assertTrue(r.awaitSynchronization(project, 5_000).done());
        assertEquals("entry is dropped when the thread ends", 0, r.activeWaiters());
    }

    @Test public void failedWait_isFailedNotTimeout() {
        doAnswer(inv -> { throw new LinkageError("gone"); }).when(bm).waitModelSynchronization(any(IProject.class));
        ModelReadiness.SyncOutcome o = new ModelReadiness(bm, provider).awaitSynchronization(project, 5_000);
        assertEquals(ModelReadiness.SyncStatus.FAILED, o.status());
        assertTrue(o.reason(), o.reason().contains("LinkageError"));
    }

    @Test public void isReady_allConditions() {
        assertTrue(ready().isReady(project));
    }

    @Test public void isReady_lockedModel() {
        ModelReadiness r = ready();
        when(bm.isLocked(project)).thenReturn(true);
        assertFalse(r.isReady(project));
    }

    @Test public void isReady_notAllComputed() {
        ModelReadiness r = ready();
        when(dd.isAllComputed()).thenReturn(false);
        assertFalse(r.isReady(project));
    }

    @Test public void isReady_disposedModel() {
        ModelReadiness r = ready();
        when(model.isDisposed()).thenReturn(true);
        assertFalse(r.isReady(project));
    }

    @Test public void isReady_nullModel() {
        ModelReadiness r = ready();
        when(bm.getModel(project)).thenReturn(null);
        assertFalse(r.isReady(project));
    }

    @Test public void isReady_linkageError() {
        ModelReadiness r = ready();
        when(bm.isLocked(project)).thenThrow(new LinkageError("old EDT"));
        assertFalse(r.isReady(project));
    }

    /** refreshLocal идёт с монитором со сроком: слушающий монитор операция обрывается, итог - false. */
    @Test public void refresh_isBoundedByDeadlineMonitor() throws Exception {
        doAnswer(inv -> {
            org.eclipse.core.runtime.IProgressMonitor monitor = inv.getArgument(1);
            long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (!monitor.isCanceled() && System.nanoTime() < end) {
                java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
            }
            if (monitor.isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
            return null;
        }).when(project).refreshLocal(org.mockito.ArgumentMatchers.anyInt(), any());
        ModelReadiness r = new ModelReadiness(bm, provider);
        long start = System.nanoTime();
        assertFalse(r.refresh(project, 100));
        assertTrue("предел соблюдён", System.nanoTime() - start < java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
    }

    @Test public void awaitReady_fitsIntoLimitWhenRefreshHangs() throws Exception {
        doAnswer(inv -> {
            org.eclipse.core.runtime.IProgressMonitor monitor = inv.getArgument(1);
            long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (!monitor.isCanceled() && System.nanoTime() < end) {
                java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
            }
            throw new org.eclipse.core.runtime.OperationCanceledException();
        }).when(project).refreshLocal(org.mockito.ArgumentMatchers.anyInt(), any());
        ModelReadiness r = ready();
        long start = System.nanoTime();
        assertFalse(r.awaitReady(project, 300));
        assertTrue(System.nanoTime() - start < java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
    }
}
