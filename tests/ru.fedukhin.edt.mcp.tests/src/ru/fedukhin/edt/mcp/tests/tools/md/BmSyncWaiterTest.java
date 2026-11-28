package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;
import org.mockito.InOrder;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

public class BmSyncWaiterTest {

    @Test
    public void waitTimesOut_returnsNotSynced() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        IProject project = mock(IProject.class);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(inv -> {
            release.await();
            return null;
        }).when(models).waitModelSynchronization(project);

        try {
            boolean synced = BmSyncWaiter.awaitModel(models, project, Duration.ofMillis(200));
            assertFalse("зависшее ожидание не должно выглядеть успехом", synced);
        } finally {
            release.countDown();
        }
    }

    /** N вызовов на зависшую модель дают один поток, а не N. */
    @Test
    public void repeatedCallsOnHungModelShareOneThread() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        IProject project = mock(IProject.class);
        AtomicInteger started = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(inv -> {
            started.incrementAndGet();
            release.await();
            return null;
        }).when(models).waitModelSynchronization(project);

        try {
            for (int i = 0; i < 5; i++) {
                assertFalse(BmSyncWaiter.awaitModelOrWarnNoRefresh(models, project, Duration.ofMillis(100)));
            }
            assertEquals("одно ожидание на проект", 1, started.get());
            assertEquals(1, BmSyncWaiter.pendingWaits());
        } finally {
            release.countDown();
        }
        // после освобождения зависшего ожидания (присоединение или новый короткий поток) вызов успешен
        assertTrue(BmSyncWaiter.awaitModelOrWarnNoRefresh(models, project, Duration.ofSeconds(5)));
    }

    @Test
    public void waitFails_returnsNotSynced() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        IProject project = mock(IProject.class);
        doThrow(new IllegalStateException("сервис недоступен")).when(models).waitModelSynchronization(project);

        assertFalse(BmSyncWaiter.awaitModel(models, project, Duration.ofSeconds(5)));
    }

    @Test
    public void noManager_isNotAFailure() {
        assertTrue(BmSyncWaiter.awaitModel(null, mock(IProject.class), Duration.ofSeconds(5)));
    }

    @Test
    public void readFileImmediatelyAfterReturn() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        IProject project = mock(IProject.class);

        assertTrue(BmSyncWaiter.awaitModel(models, project, Duration.ofSeconds(5)));

        // к возврату модель уже дождались и кэш workspace подтянут к диску: следующее чтение видит файл
        InOrder order = inOrder(models, project);
        order.verify(models).waitModelSynchronization(project);
        order.verify(project).refreshLocal(anyInt(), any(IProgressMonitor.class));
    }

    @Test
    public void refreshBeyondLimit_warnsCaller() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P");
        doAnswer(inv -> {
            IProgressMonitor m = inv.getArgument(1);
            Thread.sleep(50);
            if (m.isCanceled()) throw new OperationCanceledException();
            return null;
        }).when(project).refreshLocal(anyInt(), any(IProgressMonitor.class));

        ToolWarnings.begin();
        boolean ok;
        List<String> warnings;
        try {
            ok = BmSyncWaiter.refresh(project, Duration.ofMillis(1));
        } finally {
            warnings = ToolWarnings.end();
        }

        assertFalse(ok);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).contains("не уложился"));
    }

    @Test
    public void awaitModelOrWarn_notSynced_addsOneWarningWithReason_noRefresh() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        IProject project = mock(IProject.class);
        doThrow(new IllegalStateException("сервис недоступен")).when(models).waitModelSynchronization(project);

        ToolWarnings.begin();
        boolean ok;
        List<String> warnings;
        try {
            ok = BmSyncWaiter.awaitModelOrWarnNoRefresh(models, project, Duration.ofSeconds(5));
        } finally {
            warnings = ToolWarnings.end();
        }

        assertFalse(ok);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).contains("сервис недоступен"));
        org.mockito.Mockito.verify(project, org.mockito.Mockito.never()).refreshLocal(anyInt(),
            any(IProgressMonitor.class));
    }

    @Test
    public void awaitModelOrWarn_synced_noWarning() {
        ToolWarnings.begin();
        List<String> warnings;
        try {
            assertTrue(BmSyncWaiter.awaitModelOrWarnNoRefresh(mock(IBmModelManager.class), mock(IProject.class),
                Duration.ofSeconds(5)));
        } finally {
            warnings = ToolWarnings.end();
        }
        assertTrue(warnings.isEmpty());
    }
}
