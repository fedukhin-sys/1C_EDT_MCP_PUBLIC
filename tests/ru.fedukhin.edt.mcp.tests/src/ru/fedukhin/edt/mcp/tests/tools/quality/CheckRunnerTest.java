package ru.fedukhin.edt.mcp.tests.tools.quality;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com.e1c.g5.v8.dt.check.ICheckScheduler;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.Test;
import org.mockito.InOrder;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckRunResult;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckRunner;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Тесты {@link CheckRunner}: scheduleClearance/scheduleValidation/waitAllComputations
 * последовательность; пропуск scheduleClearance при пустом наборе ids; пропуск scheduleClearance
 * при {@code clearFirst=false}; флаг completed=false при таймауте {@code waitAllComputations}.
 *
 * <p>API-сноска: {@code IDerivedDataManager} находится в пакете {@code com._1c.g5.v8.derived},
 * а провайдер — в {@code com._1c.g5.v8.dt.core.platform}; метод провайдера — {@code get(IProject)}.
 * {@code waitAllComputations(long)} объявляет {@code InterruptedException}.
 */
public class CheckRunnerTest {

    /** Менеджер BM с загруженной моделью: без неё {@code run} отказывает. */
    static IBmModelManager bmWithModel() {
        IBmModelManager bm = mock(IBmModelManager.class);
        when(bm.getModel(any(IProject.class))).thenReturn(mock(IBmModel.class));
        return bm;
    }

    @Test public void waitsForModelBeforeScheduling() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(true);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IProject project = mock(IProject.class);
        IBmModelManager bm = bmWithModel();

        new CheckRunner(scheduler, provider, reader, bm)
                .run(project, null, null, Collections.emptySet(), 30, true);

        InOrder order = inOrder(project, bm, scheduler, dd);
        order.verify(project).refreshLocal(eq(org.eclipse.core.resources.IResource.DEPTH_INFINITE), any());
        order.verify(bm).waitModelSynchronization(project);
        order.verify(scheduler).scheduleValidation(eq(project), any(), any(), any());
        order.verify(dd).waitAllComputations(anyLong());
    }

    @Test public void hungModelSynchronizationDoesNotHoldTheCaller() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(mock(IDerivedDataManager.class));
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IBmModelManager bm = bmWithModel();
        java.util.concurrent.CountDownLatch never = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(inv -> { never.await(); return null; })
                .when(bm).waitModelSynchronization(any(IProject.class));

        long t0 = System.currentTimeMillis();
        CheckRunResult result = new CheckRunner(scheduler, provider, reader, bm)
                .run(mock(IProject.class), null, null, Collections.emptySet(), 1, true);

        assertFalse(result.completed());
        assertTrue("run must give up near waitSeconds", System.currentTimeMillis() - t0 < 5_000);
        never.countDown();
    }

    @Test public void scheduleClearanceAndValidationCalledThenWait() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(true);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IProject project = mock(IProject.class);

        CheckRunner runner = new CheckRunner(scheduler, provider, reader, bmWithModel());
        CheckRunResult result = runner.run(project, null, null, Set.of("check.a"), 30, true);

        verify(scheduler, times(1)).scheduleClearance(eq(project), eq(Set.of("check.a")), any());
        verify(scheduler, times(1)).scheduleValidation(eq(project), eq(Set.of("check.a")),
                any(), any(IProgressMonitor.class));
        verify(dd, times(1)).waitAllComputations(longThat(ms -> ms > 0 && ms <= 30_000L));
        assertTrue(result.completed());
    }

    @Test public void clearFirstFalseSkipsClearance() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(true);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IProject project = mock(IProject.class);

        CheckRunner runner = new CheckRunner(scheduler, provider, reader, bmWithModel());
        runner.run(project, null, null, Set.of("check.a"), 30, false);

        verify(scheduler, never()).scheduleClearance(any(), any(), any());
        verify(scheduler, times(1)).scheduleValidation(any(), any(), any(), any());
    }

    @Test public void emptyCheckIdsPassedThroughForFullProjectRun() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(true);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IProject project = mock(IProject.class);

        CheckRunner runner = new CheckRunner(scheduler, provider, reader, bmWithModel());
        runner.run(project, null, null, Collections.emptySet(), 60, true);

        verify(scheduler, never()).scheduleClearance(any(), any(), any());   // no ids → no clearance
        verify(scheduler, times(1)).scheduleValidation(eq(project), eq(Collections.emptySet()),
                eq(Collections.emptyList()), any());
    }

    @Test public void pathScopeIsAlsoAppliedAsMarkerFilter() throws Exception {
        // check_run path=X сужал только область валидации, а маркеры вычитывал по всему
        // проекту: клиент просил проверить один файл, а получал маркеры всей конфигурации.
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(true);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IProject project = mock(IProject.class);

        CheckRunner runner = new CheckRunner(scheduler, provider, reader, bmWithModel());
        runner.run(project, List.of("/Demo/src/CommonModules/Расчёты/Module.bsl"),
                "src/CommonModules/Расчёты/Module.bsl", Collections.emptySet(), 30, true);

        verify(reader, times(1)).read(eq(project), eq("src/CommonModules/Расчёты/Module.bsl"),
                any(), any(), any());
    }

    @Test public void waitTimeoutReturnsCompletedFalse() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(false);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IProject project = mock(IProject.class);

        CheckRunner runner = new CheckRunner(scheduler, provider, reader, bmWithModel());
        CheckRunResult result = runner.run(project, null, null, Set.of("check.a"), 5, true);

        assertFalse(result.completed());
        assertEquals(5, result.waitedSeconds());
    }

    @Test public void syncFailure_stillWaitsForComputations_andReportsRealReason() throws Exception {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IDerivedDataManager dd = mock(IDerivedDataManager.class);
        when(dd.waitAllComputations(anyLong())).thenReturn(true);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        when(provider.get(any(IProject.class))).thenReturn(dd);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.read(any(), any(), any(), any(), any())).thenReturn(List.of());
        IBmModelManager bm = bmWithModel();
        org.mockito.Mockito.doThrow(new NoSuchMethodError("waitModelSynchronization"))
                .when(bm).waitModelSynchronization(any(IProject.class));

        CheckRunResult r = new CheckRunner(scheduler, provider, reader, bm)
                .run(mock(IProject.class), null, null, Collections.emptySet(), 30, true);

        verify(dd, times(1)).waitAllComputations(anyLong());
        assertFalse("a failed synchronization is not a completed run", r.completed());
        assertTrue(r.syncProblem(), r.syncProblem().contains("failed")
                && r.syncProblem().contains("NoSuchMethodError"));
    }
}
