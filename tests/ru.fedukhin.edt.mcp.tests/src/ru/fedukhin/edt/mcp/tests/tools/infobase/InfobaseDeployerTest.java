package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateCallback;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSynchronizationException;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.mockito.InOrder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseDeployer;

/**
 * Стабы заданы через нетипизированный {@code doReturn(...).when(mock).updateInfobase(...)}, а не
 * {@code when(...).thenReturn(...)}: возвращаемый тип {@code updateInfobase} различается между
 * версиями EDT (boolean → IStatus), и нетипизированный стаб не привязывает исходник теста к
 * конкретному типу. Сами значения (OK/ERROR/CANCEL-статусы) соответствуют EDT 2026.x, против
 * которого идёт сборка. {@code InfobaseDeployer} вызывает {@code updateInfobase} через рефлексию,
 * поэтому вызов на mock резолвится штатно.
 */
public class InfobaseDeployerTest {

    @Test
    public void deploy_alreadyConnected_skipsConnectAndCallsUpdate() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(
            eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null);
        InfobaseDeployer.DeployResult result = d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue(result.ok());
        assertTrue(result.durationMs() >= 0);
        verify(sync, never()).connectInfobase(any(), any(), any());
        verify(sync).updateInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));
    }

    @Test
    public void deploy_notConnected_connectsThenUpdates() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(false);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(
            eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null);
        InfobaseDeployer.DeployResult result = d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue(result.ok());
        verify(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));
        verify(sync).updateInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));
    }

    /**
     * На EDT ≤2025.1 (dt.platform.services.core 18/19) метода {@code isConnected} в интерфейсе нет
     * вовсе — прямой вызов давал NoSuchMethodError ещё до updateInfobase, то есть deploy_project
     * не работал на всей ветке 2023.x. Отсутствие метода в юнит-тесте не сымитировать (компилируемся
     * против core 23), поэтому проверяется сама ветка фолбэка: узнать состояние нечем.
     */
    @Test
    public void deploy_oldEdtWithoutIsConnected_connectsBlindlyAndUpdates() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(
            eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected Boolean invokeIsConnected(IProject p, InfobaseReference r) {
                return null; // старый EDT: метода нет
            }
        };
        InfobaseDeployer.DeployResult result = d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue(result.ok());
        verify(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));
    }

    /** На старом EDT «уже подключена» прилетает исключением — деплой обязан продолжиться. */
    @Test
    public void deploy_oldEdtAlreadyConnected_ignoresConnectFailureAndUpdates() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        doThrow(new InfobaseSynchronizationException(Status.error("уже подключена")))
            .when(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(
            eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected Boolean invokeIsConnected(IProject p, InfobaseReference r) {
                return null;
            }
        };
        InfobaseDeployer.DeployResult result = d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue("на старом EDT отказ connectInfobase не должен валить деплой", result.ok());
        verify(sync).updateInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class),
            eq(false), any(IProgressMonitor.class));
    }

    /** На новом EDT состояние известно — настоящий отказ подключения обязан подниматься. */
    @Test
    public void deploy_newEdtConnectFails_throws() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(false);
        doThrow(new InfobaseSynchronizationException(Status.error("нет доступа")))
            .when(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null);
        try {
            d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
            fail("настоящий отказ подключения обязан подниматься");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("нет доступа"));
        }
    }

    @Test
    public void deploy_errorStatus_throwsToolException() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        doReturn(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests", "conflict X"))
            .when(sync).updateInfobase(
                eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null);
        try {
            d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("conflict X"));
        }
    }

    @Test
    public void statusWithNestedCause_reportsRootCause() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        doReturn(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests", "Ошибка получения списка изменений",
            new RuntimeException("Файл объекта не существует")))
            .when(sync).updateInfobase(
                eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null);
        try {
            d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(),
                e.getMessage().startsWith("deploy failed (OBJECT_FILE_MISSING): Файл объекта не существует"));
            assertTrue(e.getMessage(), e.getMessage().contains("Ошибка получения списка изменений"));
            assertTrue(e.getMessage(), e.getMessage().contains("Подсказка:"));
        }
    }

    @Test
    public void connectFailureWithNestedCause_reportsRootCause() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(false);
        doThrow(new InfobaseSynchronizationException(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests",
            "Ошибка подключения", new RuntimeException("Ошибка блокировки ИБ"))))
            .when(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));

        try {
            new InfobaseDeployer(sync, mock(IBmModelManager.class), null).deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(),
                e.getMessage().startsWith("deploy failed (IB_LOCKED): Ошибка блокировки ИБ"));
        }
    }

    @Test
    public void deploy_cancelStatus_okFalse() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        doReturn(new Status(IStatus.CANCEL, "ru.fedukhin.edt.mcp.tests", "cancelled"))
            .when(sync).updateInfobase(
                eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null);
        InfobaseDeployer.DeployResult result = d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
        assertFalse(result.ok());
    }

    /** D6: EDT отдаёт отмену монитора статусом ERROR с OperationCanceledException: это отмена, а не сбой деплоя. */
    @Test(expected = org.eclipse.core.runtime.OperationCanceledException.class)
    public void deploy_errorStatusWithCancel_isCancellation() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        doReturn(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests", "Загрузка",
            new org.eclipse.core.runtime.OperationCanceledException()))
            .when(sync).updateInfobase(
                eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
    }

    /** D6: живой третий случай: отмена глубже, в MultiStatus и причине. */
    @Test(expected = org.eclipse.core.runtime.OperationCanceledException.class)
    public void deploy_nestedCancelInStatus_isCancellation() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        org.eclipse.core.runtime.MultiStatus multi = new org.eclipse.core.runtime.MultiStatus("t", 0, "Загрузка", null);
        multi.add(new Status(IStatus.ERROR, "t", "шаг", new RuntimeException("обёртка",
            new org.eclipse.core.runtime.OperationCanceledException())));
        doReturn(multi).when(sync).updateInfobase(
            eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));

        new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
    }

    /** D1: снимок пары читается до и после обновления; расхождение видно, даже когда isProjectDirty молчит. */
    @Test
    public void recordedSnapshotComparedAroundUpdate() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P");
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        java.util.Iterator<java.util.Map<String, ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Recorded>> states =
            java.util.List.of(recorded("P", (byte) 1), recorded("P", (byte) 2)).iterator();
        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected Boolean isDirty(IProject p, InfobaseReference r) {
                return false;
            }

            @Override protected java.util.Map<String, ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Recorded> recordedState(
                    IProject p, java.util.List<IProject> scope, java.util.List<IProject> loaded, InfobaseReference r) {
                return states.next();
            }
        };
        assertEquals(Boolean.TRUE, deployThrough(d, project, ref).recordedChanged());
    }

    @Test
    public void recordedSnapshotSame_noChange() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P");
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected java.util.Map<String, ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Recorded> recordedState(
                    IProject p, java.util.List<IProject> scope, java.util.List<IProject> loaded, InfobaseReference r) {
                return recorded("P", (byte) 1);
            }
        };
        assertEquals(Boolean.FALSE, deployThrough(d, project, ref).recordedChanged());
    }

    @Test
    public void parentDeployIdentifiesOnlyChangedDependentExtensions() throws Exception {
        IProject main = mock(IProject.class);
        IProject changed = mock(IProject.class);
        IProject untouched = mock(IProject.class);
        when(main.getName()).thenReturn("P");
        when(changed.getName()).thenReturn("A");
        when(untouched.getName()).thenReturn("B");
        var ref = mock(InfobaseReference.class);
        var sync = connectedSync(main, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        var before = new java.util.HashMap<>(recorded("B", (byte) 7));
        var after = new java.util.HashMap<>(before);
        after.putAll(recorded("A", (byte) 1));
        var snapshots = java.util.List.of(before, after).iterator();
        var deployer = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected java.util.List<IProject> loadedProjects(IProject p) {
                return java.util.List.of(main, changed, untouched);
            }
            @Override protected java.util.Map<String, ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Recorded>
                    recordedState(IProject p, java.util.List<IProject> scope, java.util.List<IProject> loaded,
                                  InfobaseReference r) {
                return snapshots.next();
            }
        };
        assertEquals(java.util.List.of(changed), deployThrough(deployer, main, ref).updatedExtensions());
    }

    @Test
    public void recordedSnapshotUnreadable_unknown() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        assertEquals(null, deployThrough(new InfobaseDeployer(sync, mock(IBmModelManager.class), null), project, ref)
            .recordedChanged());
    }

    private static java.util.Map<String, ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Recorded> recorded(
            String project, byte signature) {
        return java.util.Map.of(project, new ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Recorded(
            java.util.Map.of("src/a.bsl", new byte[] {signature}), 1L));
    }

    private static IInfobaseSynchronizationManager connectedSync(IProject project, InfobaseReference ref) throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        when(sync.isConnected(project, ref)).thenReturn(true);
        return sync;
    }

    /** Четвёртый аргумент {@code keepConnected} всегда false: прежний {@code force} туда больше не течёт. */
    @Test
    public void keepConnected_isFalse() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        for (DeployMode mode : DeployMode.values()) {
            IInfobaseSynchronizationManager sync = connectedSync(project, ref);
            doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());
            doReturn(Status.OK_STATUS).when(sync).reloadInfobase(any(), any(), any(), eq(false), any());
            new InfobaseDeployer(sync, mock(IBmModelManager.class), null).deploy(project, ref, mode, new NullProgressMonitor());
            verify(sync, never()).updateInfobase(any(), any(), any(), eq(true), any());
            verify(sync, never()).reloadInfobase(any(), any(), any(), eq(true), any());
        }
    }

    @Test
    public void fullMode_callsReloadInfobase_notUpdate() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).reloadInfobase(any(), any(), any(), eq(false), any());

        InfobaseDeployer.DeployResult r = new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.FULL, new NullProgressMonitor());

        assertTrue(r.ok());
        verify(sync).reloadInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));
        verify(sync, never()).updateInfobase(any(), any(), any(), anyBoolean(), any());
    }

    @Test
    public void fullMode_missingReloadMethod_reportsUnsupported() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected Method syncMethod(String name) throws NoSuchMethodException {
                if (name.equals("reloadInfobase")) throw new NoSuchMethodException(name);
                return super.syncMethod(name);
            }
        };
        try {
            d.deploy(project, ref, DeployMode.FULL, new NullProgressMonitor());
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("недоступен на этой версии EDT"));
        }
    }

    @Test
    public void waitsForModelBeforeUpdate() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());
        IBmModelManager models = mock(IBmModelManager.class);

        new InfobaseDeployer(sync, models, null).deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        InOrder order = inOrder(models, sync);
        order.verify(models).waitModelSynchronization(project);
        order.verify(sync).updateInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));
    }

    /** A17: правка мимо EDT не видна модели, пока не сделан refreshLocal; порядок: refresh, ожидание, update. */
    @Test
    public void refreshBeforeWaitAndUpdate() throws Exception {
        IProject project = mock(IProject.class);
        IProject parent = mock(IProject.class);
        when(parent.getName()).thenReturn("Base");
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());
        IBmModelManager models = mock(IBmModelManager.class);
        List<IProject> refreshed = new ArrayList<>();
        InfobaseDeployer d = new InfobaseDeployer(sync, models, null) {
            @Override protected List<IProject> relatedProjects(IProject p) { return List.of(parent); }
            @Override protected List<String> refresh(IProject p, IProgressMonitor monitor, List<String> w) {
                refreshed.add(p);
                return p == project ? List.of("/P/src/A.bsl") : List.of();
            }
        };

        InfobaseDeployer.DeployResult r = d.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertEquals(List.of(project, parent), refreshed);
        assertEquals(List.of("/P/src/A.bsl"), r.changedResources());
        assertEquals(List.of("Base"), r.relatedProjects());
        InOrder order = inOrder(models, sync);
        order.verify(models).waitModelSynchronization(project);
        order.verify(sync).updateInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));
        verify(models).waitModelSynchronization(parent);
    }

    /** Истечение предела refreshLocal не должно давать ложный успех (A17): признак в warnings. */
    @Test
    public void refreshTimeout_isReportedAsWarning() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Ext");
        doThrow(new org.eclipse.core.runtime.OperationCanceledException()).when(project)
            .refreshLocal(anyInt(), any(IProgressMonitor.class));
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());

        InfobaseDeployer.DeployResult r = new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue(r.warnings().toString(), r.warnings().stream()
            .anyMatch(w -> w.contains("refreshLocal проекта Ext не уложился в 60 с")));
    }

    @Test
    public void modelWaitFailure_isReportedAsWarning_notSwallowed() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());
        IBmModelManager models = mock(IBmModelManager.class);
        doThrow(new IllegalStateException("BM занят")).when(models).waitModelSynchronization(project);

        InfobaseDeployer.DeployResult r = new InfobaseDeployer(sync, models, null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue(r.ok());
        assertTrue(r.warnings().toString(), r.warnings().stream().anyMatch(w -> w.contains("BM занят")));
    }

    /** B4: первое обращение к базе в свежем сеансе падает «already connected», повтор проходит. */
    @Test
    public void alreadyConnected_retriedOnce() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests", "Ошибка синхронизации",
            new IllegalArgumentException("Infobase X is already connected")))
            .doReturn(Status.OK_STATUS)
            .when(sync).updateInfobase(any(), any(), any(), eq(false), any());

        InfobaseDeployer.DeployResult r = new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue(r.ok());
        verify(sync, times(2)).updateInfobase(any(), any(), any(), eq(false), any());
    }

    /** «Уже подключена» на шаге подключения — цель шага достигнута: и после повтора идём к обновлению. */
    @Test
    public void alreadyConnected_onConnect_treatedAsSuccess() throws Exception {
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(sync.isConnected(project, ref)).thenReturn(false);
        doThrow(new InfobaseSynchronizationException(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests",
            "Ошибка подключения", new IllegalArgumentException("Infobase X is already connected"))))
            .when(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());

        assertTrue(new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor()).ok());
        verify(sync, times(2)).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));
        verify(sync).updateInfobase(eq(project), eq(ref), any(IInfobaseUpdateCallback.class), eq(false), any(IProgressMonitor.class));
    }

    /** B5: два EDT делят каталог ib-sync/flows; сбой «нет файла» в нём — гонка, повтор проходит. */
    @Test
    public void flowsNoSuchFile_retriedOnce() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doThrow(new IllegalStateException("flow",
            new java.nio.file.NoSuchFileException("C:\\ws\\.metadata\\ib-sync\\flows\\17")))
            .doReturn(Status.OK_STATUS)
            .when(sync).updateInfobase(any(), any(), any(), eq(false), any());

        assertTrue(new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor()).ok());
        verify(sync, times(2)).updateInfobase(any(), any(), any(), eq(false), any());
    }

    @Test
    public void otherError_notRetried() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(new Status(IStatus.ERROR, "ru.fedukhin.edt.mcp.tests", "conflict X"))
            .when(sync).updateInfobase(any(), any(), any(), eq(false), any());
        try {
            new InfobaseDeployer(sync, mock(IBmModelManager.class), null)
                .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
            fail("ожидался отказ");
        } catch (ToolException expected) {
            // одна попытка
        }
        verify(sync, times(1)).updateInfobase(any(), any(), any(), eq(false), any());
    }

    // ---- F1: порог BUG-18 считается по самому обновлению, а не по подготовке ----

    /** Долгая подготовка (модель BM) не должна прятать мгновенный холостой updateInfobase. */
    @Test
    public void updateMs_excludesPreparation() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), eq(false), any());
        IBmModelManager models = mock(IBmModelManager.class);
        org.mockito.Mockito.doAnswer(inv -> {
            Thread.sleep(300);
            return null;
        }).when(models).waitModelSynchronization(project);

        InfobaseDeployer.DeployResult r = new InfobaseDeployer(sync, models, null)
            .deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());

        assertTrue("durationMs включает подготовку: " + r.durationMs(), r.durationMs() >= 300);
        assertTrue("updateMs только вокруг updateInfobase: " + r.updateMs(), r.updateMs() < 200);
    }

    // ---- F4: отменённый деплой не идёт в базу ----

    private static void assertCanceled(InfobaseDeployer d, IProject project, InfobaseReference ref,
                                       IProgressMonitor monitor) throws Exception {
        try {
            d.deploy(project, ref, DeployMode.INCREMENTAL, monitor);
            fail("ожидалась отмена");
        } catch (org.eclipse.core.runtime.OperationCanceledException expected) {
            // поток брошен по таймауту: результат никому не нужен, важно не лезть в базу
        }
    }

    @Test
    public void canceledDuringModelWait_doesNotTouchInfobase() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        when(sync.isConnected(project, ref)).thenReturn(false);
        NullProgressMonitor monitor = new NullProgressMonitor();
        IBmModelManager models = mock(IBmModelManager.class);
        org.mockito.Mockito.doAnswer(inv -> {
            monitor.setCanceled(true);
            return null;
        }).when(models).waitModelSynchronization(project);

        assertCanceled(new InfobaseDeployer(sync, models, null), project, ref, monitor);

        verify(sync, never()).connectInfobase(any(), any(), any());
        verify(sync, never()).updateInfobase(any(), any(), any(), anyBoolean(), any());
    }

    @Test
    public void canceledDuringConnect_doesNotUpdate() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        when(sync.isConnected(project, ref)).thenReturn(false);
        NullProgressMonitor monitor = new NullProgressMonitor();
        org.mockito.Mockito.doAnswer(inv -> {
            monitor.setCanceled(true);
            return null;
        }).when(sync).connectInfobase(eq(project), eq(ref), any(IProgressMonitor.class));

        assertCanceled(new InfobaseDeployer(sync, mock(IBmModelManager.class), null), project, ref, monitor);

        verify(sync, never()).updateInfobase(any(), any(), any(), anyBoolean(), any());
    }

    /** Отмена между проектами: родитель расширения уже не обновляется и модели не ждёт. */
    @Test
    public void canceledDuringRefresh_stopsBeforeNextProjectAndModelWait() throws Exception {
        IProject project = mock(IProject.class);
        IProject parent = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        IBmModelManager models = mock(IBmModelManager.class);
        NullProgressMonitor monitor = new NullProgressMonitor();
        List<IProject> refreshed = new ArrayList<>();
        InfobaseDeployer d = new InfobaseDeployer(sync, models, null) {
            @Override protected List<IProject> relatedProjects(IProject p) { return List.of(parent); }
            @Override protected List<String> refresh(IProject p, IProgressMonitor m, List<String> w) {
                refreshed.add(p);
                monitor.setCanceled(true);
                return List.of();
            }
        };

        assertCanceled(d, project, ref, monitor);

        assertEquals(List.of(project), refreshed);
        verify(models, never()).waitModelSynchronization(any());
        verify(sync, never()).updateInfobase(any(), any(), any(), anyBoolean(), any());
    }

    /** Повтор транзитного сбоя тоже проверяет отмену: за секунду паузы деплой мог быть брошен. */
    @Test
    public void canceledBeforeRetry_doesNotRetryUpdate() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = connectedSync(project, ref);
        NullProgressMonitor monitor = new NullProgressMonitor();
        org.mockito.Mockito.doAnswer(inv -> {
            monitor.setCanceled(true);
            throw new IllegalStateException("flow",
                new java.nio.file.NoSuchFileException("C:\\ws\\.metadata\\ib-sync\\flows\\17"));
        }).when(sync).updateInfobase(any(), any(), any(), eq(false), any());

        assertCanceled(new InfobaseDeployer(sync, mock(IBmModelManager.class), null), project, ref, monitor);

        verify(sync, times(1)).updateInfobase(any(), any(), any(), eq(false), any());
    }
    /** Подмена isProjectDirty: {@code answers} по порядку вызовов для одного проекта. */
    private static InfobaseDeployer dirtySeam(IInfobaseSynchronizationManager sync, boolean recorded, Boolean... answers) {
        java.util.Iterator<Boolean> it = java.util.Arrays.asList(answers).iterator();
        return new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected Boolean isDirty(IProject project, InfobaseReference ref) {
                return it.next();
            }

            @Override protected boolean hasRecordedState(IProject project, InfobaseReference ref) {
                return recorded;
            }
        };
    }

    private InfobaseDeployer.DeployResult deployThrough(InfobaseDeployer deployer, IProject project,
                                                        InfobaseReference ref) throws Exception {
        return deployer.deploy(project, ref, DeployMode.INCREMENTAL, new NullProgressMonitor());
    }

    @Test
    public void dirtyReadAroundUpdate() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        InfobaseDeployer.DeployResult r = deployThrough(dirtySeam(sync, true, true, false), project, ref);
        assertEquals(Boolean.TRUE, r.dirtyBefore());
        assertEquals(Boolean.FALSE, r.dirtyAfter());
    }

    /** Без записанного состояния isProjectDirty всегда «грязный»: это не значит, что были правки. */
    @Test
    public void noRecordedState_dirtyBeforeUnknown() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        InfobaseDeployer.DeployResult r = deployThrough(dirtySeam(sync, false, true, false), project, ref);
        assertEquals(null, r.dirtyBefore());
        assertEquals(Boolean.FALSE, r.dirtyAfter());
    }

    @Test
    public void withoutSyncV2_dirtyUnknown() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        InfobaseDeployer.DeployResult r = deployThrough(new InfobaseDeployer(sync, mock(IBmModelManager.class), null), project, ref);
        assertEquals(null, r.dirtyBefore());
        assertEquals(null, r.dirtyAfter());
    }

    private static org.eclipse.core.resources.IResourceChangeListener[] firesDelta(IProject project, String file)
            throws Exception {
        org.eclipse.core.runtime.Path projectPath = new org.eclipse.core.runtime.Path("/P");
        org.eclipse.core.runtime.Path filePath = new org.eclipse.core.runtime.Path(file);
        org.eclipse.core.resources.IResource resource = mock(org.eclipse.core.resources.IResource.class);
        when(resource.getType()).thenReturn(org.eclipse.core.resources.IResource.FILE);
        org.eclipse.core.resources.IResourceDelta fileDelta = mock(org.eclipse.core.resources.IResourceDelta.class);
        when(fileDelta.getResource()).thenReturn(resource);
        when(fileDelta.getFullPath()).thenReturn(filePath);
        org.eclipse.core.resources.IResourceDelta own = mock(org.eclipse.core.resources.IResourceDelta.class);
        org.mockito.Mockito.doAnswer(inv -> {
            ((org.eclipse.core.resources.IResourceDeltaVisitor) inv.getArgument(0)).visit(fileDelta);
            return null;
        }).when(own).accept(any(org.eclipse.core.resources.IResourceDeltaVisitor.class));
        org.eclipse.core.resources.IResourceDelta all = mock(org.eclipse.core.resources.IResourceDelta.class);
        when(all.findMember(projectPath)).thenReturn(own);
        org.eclipse.core.resources.IResourceChangeEvent event = mock(org.eclipse.core.resources.IResourceChangeEvent.class);
        when(event.getDelta()).thenReturn(all);
        org.eclipse.core.resources.IResourceChangeListener[] listener = new org.eclipse.core.resources.IResourceChangeListener[1];
        org.eclipse.core.resources.IWorkspace workspace = mock(org.eclipse.core.resources.IWorkspace.class);
        org.mockito.Mockito.doAnswer(inv -> {
            listener[0] = inv.getArgument(0);
            return null;
        }).when(workspace).addResourceChangeListener(any(), anyInt());
        when(project.getWorkspace()).thenReturn(workspace);
        when(project.getFullPath()).thenReturn(projectPath);
        org.mockito.Mockito.doAnswer(inv -> {
            listener[0].resourceChanged(event);
            return null;
        }).when(project).refreshLocal(anyInt(), any(IProgressMonitor.class));
        return listener;
    }

    /** Правка мимо EDT: настоящий рефреш деплоера видит её в changedResources, и «было чисто» больше не доказано. */
    @Test
    public void realRefresh_editOutsideEdt_inChangedResources_cleanNotProven() throws Exception {
        IProject project = mock(IProject.class);
        firesDelta(project, "/P/src/Module.bsl");
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        InfobaseDeployer.DeployResult r = deployThrough(dirtySeam(sync, true, false, false), project, ref);
        assertEquals(List.of("/P/src/Module.bsl"), r.changedResources());
        assertEquals("было чисто не доказано", null, r.dirtyBefore());
        assertEquals(Boolean.FALSE, r.dirtyAfter());
    }

    /** Тот же сбор изменений и у рефреша предпроверки. */
    @Test
    public void projectRefresh_collectsChanges_andReportsLimit() throws Exception {
        IProject project = mock(IProject.class);
        firesDelta(project, "/P/src/Module.bsl");
        List<String> warnings = new ArrayList<>();
        assertEquals(List.of("/P/src/Module.bsl"), ru.fedukhin.edt.mcp.tools.infobase.internal.ProjectRefresh
            .run(project, null, 1_000L, warnings));
        assertEquals(List.of(), warnings);

        IProject slow = mock(IProject.class);
        when(slow.getName()).thenReturn("Ext");
        doThrow(new org.eclipse.core.runtime.OperationCanceledException()).when(slow)
            .refreshLocal(anyInt(), any(IProgressMonitor.class));
        assertEquals(List.of(), ru.fedukhin.edt.mcp.tools.infobase.internal.ProjectRefresh
            .run(slow, null, 1_000L, warnings));
        assertTrue(warnings.toString(), warnings.toString().contains("Ext"));
    }

    @Test
    public void refreshNotFinished_cleanNotProven() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Ext");
        doThrow(new org.eclipse.core.runtime.OperationCanceledException()).when(project)
            .refreshLocal(anyInt(), any(IProgressMonitor.class));
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        assertEquals(null, deployThrough(dirtySeam(sync, true, false, false), project, ref).dirtyBefore());
    }

    @Test
    public void modelNotAwaited_cleanNotProven() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Ext");
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        IBmModelManager models = mock(IBmModelManager.class);
        doThrow(new IllegalStateException("модель занята")).when(models).waitModelSynchronization(project);
        java.util.Iterator<Boolean> dirty = List.of(false, false).iterator();
        InfobaseDeployer d = new InfobaseDeployer(sync, models, null) {
            @Override protected Boolean isDirty(IProject p, InfobaseReference r) {
                return dirty.next();
            }
        };
        assertEquals(null, deployThrough(d, project, ref).dirtyBefore());
    }

    @Test
    public void loadedProjectsFailure_cleanNotProven() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        java.util.Iterator<Boolean> dirty = List.of(false, false).iterator();
        InfobaseDeployer d = new InfobaseDeployer(sync, mock(IBmModelManager.class), null) {
            @Override protected List<IProject> loadedProjects(IProject p) {
                throw new IllegalStateException("EDT не отдала расширения");
            }

            @Override protected Boolean isDirty(IProject p, InfobaseReference r) {
                return dirty.next();
            }
        };
        assertEquals(null, deployThrough(d, project, ref).dirtyBefore());
    }

    /** Чисто и всё доказано: false остаётся, это и есть noChanges. */
    @Test
    public void cleanProven_staysFalse() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        doReturn(Status.OK_STATUS).when(sync).updateInfobase(any(), any(), any(), anyBoolean(), any());
        assertEquals(Boolean.FALSE, deployThrough(dirtySeam(sync, true, false, false), project, ref).dirtyBefore());
    }

    /** Последняя проверка отказала: обновления нет. */
    @Test
    public void beforeUpdateRefusal_noUpdate() throws Exception {
        IProject project = mock(IProject.class);
        InfobaseReference ref = mock(InfobaseReference.class);
        IInfobaseSynchronizationManager sync = mock(IInfobaseSynchronizationManager.class);
        try {
            new InfobaseDeployer(sync, mock(IBmModelManager.class), null).deploy(project, ref, DeployMode.INCREMENTAL,
                new NullProgressMonitor(), loaded -> {
                    assertEquals(List.of(project), loaded);
                    throw new ToolException("режим сменился");
                });
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertEquals("режим сменился", e.getMessage());
        }
        verify(sync, never()).updateInfobase(any(), any(), any(), anyBoolean(), any());
    }
}
