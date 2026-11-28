package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.wiring.ServiceAccess;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;

/**
 * Ожидание того, что мутация BM реально доехала до диска.
 *
 * <p>{@code BmPersistentExecutor.execute} возвращается ДО того, как {@code .mdo} записан:
 * глобальный контекст редактирования сериализует модель асинхронно. Инструмент, который сразу
 * после мутации читает файл (или отдаёт управление клиенту, а тот зовёт следующий инструмент),
 * видит старое содержимое — это и есть класс гонок BUG-03.
 *
 * <p>Логика жила только в {@code create_md_object}; rename/set_md_property возвращались сразу,
 * поэтому немедленное чтение после них отдавало прежнее имя или значение.
 */
public final class BmSyncWaiter {

    /** Потолок ожидания файла — как в create_md_object. */
    public static final long DEFAULT_MAX_MILLIS = 3000;

    private BmSyncWaiter() {}

    /** Предел ожидания модели: выше худшего законного ожидания (инвариант «модель 900 с»). */
    public static final Duration MODEL_LIMIT = Duration.ofSeconds(900);

    /** Предел {@code refreshLocal}: файловая система не должна подвешивать вызов. */
    public static final Duration REFRESH_LIMIT = Duration.ofSeconds(300);

    /**
     * Дожидается синхронизации модели и подтягивает workspace-кэш к диску.
     *
     * @return {@code true}, если модель дождались; {@code false} — не дождались за {@link #MODEL_LIMIT} или не
     *     смогли посмотреть (сервис недоступен, ошибка): вызывающий обязан сказать об этом клиенту, молчаливый
     *     «успех» посылает его читать файл, которого ещё нет
     */
    public static boolean awaitModel(IBmModelManager bmModelManager, IProject project) {
        return awaitModel(bmModelManager, project, MODEL_LIMIT);
    }

    /** То же с заданным пределом (тесты). */
    public static boolean awaitModel(IBmModelManager bmModelManager, IProject project, Duration limit) {
        boolean synced = waitModel(bmModelManager, project, limit) == null;
        refresh(project);
        return synced;
    }

    /**
     * Единая точка ожидания модели для инструментов: ждёт с пределом {@link #MODEL_LIMIT}, подтягивает кэш workspace и
     * при неудаче добавляет в ответ вызова предупреждение с причиной. Вызывать только с потока вызова инструмента
     * ({@link ToolWarnings}).
     *
     * @return {@code true}, если модель дождались
     */
    public static boolean awaitModelOrWarn(IBmModelManager bmModelManager, IProject project) {
        String failure = waitModel(bmModelManager, project, MODEL_LIMIT);
        refresh(project);
        if (failure != null) warnNotSynced(failure);
        return failure == null;
    }

    /** То же без завершающего {@code refreshLocal}: для DOM-правок, где файл уже записан самим инструментом. */
    public static boolean awaitModelOrWarnNoRefresh(IBmModelManager bmModelManager, IProject project) {
        return awaitModelOrWarnNoRefresh(bmModelManager, project, MODEL_LIMIT);
    }

    /** То же с заданным пределом (тесты). */
    public static boolean awaitModelOrWarnNoRefresh(IBmModelManager bmModelManager, IProject project,
                                                    Duration limit) {
        String failure = waitModel(bmModelManager, project, limit);
        if (failure != null) warnNotSynced(failure);
        return failure == null;
    }

    private static void warnNotSynced(String failure) {
        ToolWarnings.add("модель EDT не подтвердила синхронизацию: " + (failure == null ? "причина неизвестна" : failure)
            + ". Изменение могло ещё не доехать до модели или диска: перечитайте объект штатным инструментом "
            + "(get_md_object, get_form) и не читайте файлы напрямую, пока не убедитесь");
    }

    /** Живое ожидание модели одного проекта: одно на проект, повторные вызовы присоединяются. */
    private record WaitKey(IProject project, IBmModelManager manager) { }

    private static final class Pending {
        final CompletableFuture<Void> done = new CompletableFuture<>();
    }

    private static final Map<WaitKey, Pending> PENDING = new HashMap<>();

    /** Число живых ожиданий модели (для тестов). */
    public static int pendingWaits() {
        synchronized (PENDING) {
            return PENDING.size();
        }
    }

    private static Pending joinOrStart(IBmModelManager bmModelManager, IProject project) {
        WaitKey key = new WaitKey(project, bmModelManager);
        Pending pending;
        synchronized (PENDING) {
            pending = PENDING.get(key);
            if (pending != null && !pending.done.isDone()) return pending;
            pending = new Pending();
            PENDING.put(key, pending);
        }
        Pending mine = pending;
        Thread thread = new Thread(() -> {
            try {
                // Импорт уже поставлен, но не начат: без этого ожидание модели вернулось бы сразу.
                // Импорт завис при пустых вычислениях (см. EdtImportJobs): waitModelSynchronization висела бы до 15 минут.
                if (awaitImport(project, MODEL_LIMIT.toMillis()) != EdtImportJobs.Outcome.STALLED) {
                    bmModelManager.waitModelSynchronization(project);
                }
                mine.done.complete(null);
            } catch (Throwable e) {
                mine.done.completeExceptionally(e);
            } finally {
                synchronized (PENDING) {
                    PENDING.remove(key, mine);
                }
            }
        }, "edt-mcp-bounded-ожидание-модели-" + project.getName());
        thread.setDaemon(true);
        thread.start();
        return pending;
    }

    /** Задания импорта проекта с пределом; см. {@link EdtImportJobs}. */
    public static EdtImportJobs.Outcome awaitImport(IProject project, long limitMs) throws InterruptedException {
        return EdtImportJobs.await(project.getName(), limitMs, () -> allComputed(project));
    }

    /** Нет службы или она сбоит: зависанием не считаем, ждём до предела. */
    private static boolean allComputed(IProject project) {
        try {
            return ServiceAccess.get(IDerivedDataManagerProvider.class).get(project).isAllComputed();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** @return {@code null}, если дождались; иначе причина */
    private static String waitModel(IBmModelManager bmModelManager, IProject project, Duration limit) {
        if (bmModelManager == null) return null;
        String failure = null;
        try {
            joinOrStart(bmModelManager, project).done.get(Math.max(1L, limit.toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            failure = "не дождались за " + limit.toSeconds() + " с";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "ожидание прервано";
        } catch (ExecutionException e) {
            failure = "не удалось проверить (" + e.getCause() + ")";
        } catch (RuntimeException | LinkageError e) {
            failure = "не удалось проверить (" + e + ")";
        }
        return failure;
    }

    /**
     * Ждёт появления файла с экспоненциальным backoff (50/100/200/400/800/1600 мс).
     *
     * @return {@code true}, если файл появился до истечения {@code maxMillis}
     */
    public static boolean awaitFile(IProject project, String relPath, long maxMillis) {
        long deadline = System.currentTimeMillis() + maxMillis;
        long sleep = 50L;
        while (true) {
            refresh(project);
            IFile f = project.getFile(relPath);
            if (f != null && f.exists()) return true;
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) return false;
            if (!sleep(Math.min(sleep, remaining))) return false;
            sleep = Math.min(sleep * 2, 1600L);
        }
    }

    /**
     * Ждёт, пока файл не только появится, но и перестанет расти.
     *
     * <p>Размер проверяется на двух тиках подряд: сериализатор EDT создаёт файл до того, как
     * допишет его, и чтение «свежесозданного» .mdo может застать половину XML.
     *
     * @return {@code true}, если файл появился и его размер стабилен
     */
    public static boolean awaitStableFile(IProject project, String relPath, long maxMillis) {
        long deadline = System.currentTimeMillis() + maxMillis;
        if (!awaitFile(project, relPath, maxMillis)) return false;
        long previousSize = -1;
        while (true) {
            long size = sizeOf(project, relPath);
            if (size >= 0 && size == previousSize) return true;
            previousSize = size;
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) return size >= 0;
            if (!sleep(Math.min(50L, remaining))) return size >= 0;
            refresh(project);
        }
    }

    private static long sizeOf(IProject project, String relPath) {
        IFile f = project.getFile(relPath);
        if (f == null || f.getLocation() == null) return -1;
        return f.getLocation().toFile().length();
    }

    /**
     * {@code refreshLocal} проекта с пределом {@link #REFRESH_LIMIT}. Не уложились — предупреждение вызова: файл на
     * диске мог не попасть в модель.
     */
    public static void refresh(IResource project) {
        refresh(project, REFRESH_LIMIT);
    }

    /** То же с заданным пределом (тесты). */
    public static boolean refresh(IResource project, Duration limit) {
        IProgressMonitor limited = Bounded.deadlineMonitor(limit);
        try {
            project.refreshLocal(IResource.DEPTH_INFINITE, limited);
            return true;
        } catch (OperationCanceledException e) {
            ToolWarnings.add("refreshLocal ресурса " + project.getName() + " не уложился в " + limit.toSeconds()
                + " с: файлы на диске могли не попасть в модель EDT");
            return false;
        } catch (CoreException ignored) {
            return true; /* best-effort: ошибка ресурса не доказывает отставание */
        }
    }

    /** @return {@code false}, если поток прервали — тогда ждать дальше нельзя */
    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
