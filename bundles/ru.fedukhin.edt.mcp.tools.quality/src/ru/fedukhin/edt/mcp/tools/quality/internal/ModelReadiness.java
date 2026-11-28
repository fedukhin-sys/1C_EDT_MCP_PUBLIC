package ru.fedukhin.edt.mcp.tools.quality.internal;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;

import java.time.Duration;

import java.util.HashMap;
import java.util.Map;

/**
 * Готовность BM-модели проекта: от неё зависит, можно ли доверять списку маркеров.
 *
 * <p>Пустой список маркеров при неготовой модели не значит «чисто»: проверки ещё не отработали
 * (первые минуты после старта EDT, свежая правка, залоченная модель). Готовность -
 * {@code !isLocked && isAllComputed && !isDisposed}; {@code isModelSyncActive} залипает и
 * не используется. Ожидание синхронизации модели идёт в отдельном потоке с пределом: сама
 * {@code waitModelSynchronization} предела не имеет и в первые минуты после старта висит.
 */
public class ModelReadiness {

    /** Предел ожидания задания импорта: как у самой {@code waitModelSynchronization}. Вызывающий ждёт со своим пределом. */
    private static final long IMPORT_LIMIT_MS = 900_000L;

    private final IBmModelManager             bmModelManager;
    private final IDerivedDataManagerProvider derivedDataProvider;

    public ModelReadiness(IBmModelManager bmModelManager, IDerivedDataManagerProvider derivedDataProvider) {
        this.bmModelManager      = bmModelManager;
        this.derivedDataProvider = derivedDataProvider;
    }

    /** {@code true}, если BM-модель проекта загружена ({@code getModel} не {@code null}). */
    public boolean hasModel(IProject project) {
        try {
            return bmModelManager != null && bmModelManager.getModel(project) != null;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * Подтягивает workspace-кэш к диску с пределом {@code timeoutMs}: у {@code refreshLocal} собственного срока нет,
     * поэтому монитор со сроком (локальный, без зависимости от бандла {@code tools.md}).
     *
     * @return {@code false}, если не уложились в предел; иная ошибка ресурса - best-effort, {@code true}
     */
    public boolean refresh(IProject project, long timeoutMs) {
        try {
            project.refreshLocal(IResource.DEPTH_INFINITE,
                Bounded.deadlineMonitor(Duration.ofMillis(Math.max(1L, timeoutMs))));
            return true;
        } catch (OperationCanceledException e) {
            return false;
        } catch (CoreException | RuntimeException e) {
            // Не удалось обновить кэш: дальше работаем с тем, что есть, маркеры пометятся stale по времени файла.
            return true;
        }
    }

    /** Итог ожидания синхронизации: штатно, не уложилось в предел, сбой сервиса. */
    public enum SyncStatus { DONE, TIMEOUT, FAILED }

    /**
     * @param status итог
     * @param reason причина для {@code TIMEOUT}/{@code FAILED}, иначе {@code null}
     */
    public record SyncOutcome(SyncStatus status, String reason) {
        public boolean done() { return status == SyncStatus.DONE; }
    }

    /** Живое ожидание синхронизации одного проекта: одно на проект, остальные присоединяются. */
    private static final class Waiter {
        final Thread thread;
        volatile SyncOutcome result;
        Waiter(Thread thread) { this.thread = thread; }
    }

    private final Map<IProject, Waiter> waiters = new HashMap<>();

    private synchronized Waiter joinOrStart(IProject project) {
        Waiter existing = waiters.get(project);
        if (existing != null && existing.thread.isAlive()) return existing;
        Waiter[] holder = new Waiter[1];
        Thread t = new Thread(() -> {
            SyncOutcome outcome;
            try {
                // Задание импорта уже поставлено, но ещё не начато: без этого waitModelSynchronization вернулся бы сразу.
                // Импорт завис при пустых вычислениях (см. EdtImportJobs): waitModelSynchronization висела бы до 15 минут.
                EdtImportJobs.Outcome imported = EdtImportJobs.await(project.getName(), IMPORT_LIMIT_MS, () -> allComputed(project));
                if (imported != EdtImportJobs.Outcome.STALLED) bmModelManager.waitModelSynchronization(project);
                // Проверки ставятся по событиям BM: пока события не разосланы, очередь вычислений пуста и «всё готово» ложно.
                bmModelManager.waitAllEnqueuedEventsSent();
                outcome = new SyncOutcome(SyncStatus.DONE, null);
            } catch (Throwable e) {
                outcome = new SyncOutcome(SyncStatus.FAILED, e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            }
            holder[0].result = outcome;
            synchronized (ModelReadiness.this) {
                waiters.remove(project, holder[0]);
            }
        }, "edt-mcp-model-sync");
        t.setDaemon(true);
        holder[0] = new Waiter(t);
        waiters.put(project, holder[0]);
        t.start();
        return holder[0];
    }

    /**
     * Ждёт синхронизации модели не дольше {@code timeoutMs}, не удерживая вызывающий поток дольше
     * предела. Ожидание одно на проект: повторный вызов присоединяется к живому со своим пределом.
     * Таймаут и сбой различаются в {@link SyncOutcome}.
     */
    public SyncOutcome awaitSynchronization(IProject project, long timeoutMs) {
        if (bmModelManager == null) return new SyncOutcome(SyncStatus.FAILED, "IBmModelManager is unavailable");
        Waiter w = joinOrStart(project);
        try {
            if (timeoutMs > 0) w.thread.join(timeoutMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return new SyncOutcome(SyncStatus.TIMEOUT, "interrupted");
        }
        SyncOutcome r = w.result;
        if (r != null) return r;
        return new SyncOutcome(SyncStatus.TIMEOUT, "model synchronization did not finish in " + timeoutMs + " ms");
    }

    private boolean allComputed(IProject project) {
        try {
            IDerivedDataManager dd = derivedDataProvider == null ? null : derivedDataProvider.get(project);
            return dd != null && dd.isAllComputed();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Число живых ожиданий синхронизации (для тестов). */
    public synchronized int activeWaiters() { return waiters.size(); }

    /** {@code !isLocked && isAllComputed && !isDisposed}; при любом сбое - {@code false}. */
    public boolean isReady(IProject project) {
        try {
            if (bmModelManager == null || derivedDataProvider == null) return false;
            IBmModel model = bmModelManager.getModel(project);
            if (model == null || model.isDisposed() || bmModelManager.isLocked(project)) return false;
            IDerivedDataManager dd = derivedDataProvider.get(project);
            return dd != null && dd.isAllComputed();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * Обновляет кэш, ждёт синхронизации модели и всех вычислений, всё в пределах {@code timeoutMs}.
     *
     * @return {@code true}, если вычисления завершились до предела
     */
    public boolean awaitReady(IProject project, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean refreshed = refresh(project, timeoutMs);
        boolean settled = awaitSettled(project, Math.max(1L, deadline - System.currentTimeMillis()));
        return refreshed && settled;
    }

    /** Как {@link #awaitReady}, но без {@code refreshLocal}. */
    public boolean awaitSettled(IProject project, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        SyncOutcome sync = awaitSynchronization(project, timeoutMs);
        boolean computed = awaitComputations(project, Math.max(1L, deadline - System.currentTimeMillis()));
        return sync.done() && computed;
    }

    /** {@code IDerivedDataManager.waitAllComputations} с пределом; прерывание - {@code false}. */
    public boolean awaitComputations(IProject project, long timeoutMs) {
        try {
            IDerivedDataManager dd = derivedDataProvider == null ? null : derivedDataProvider.get(project);
            if (dd == null) return false;
            return dd.waitAllComputations(timeoutMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
