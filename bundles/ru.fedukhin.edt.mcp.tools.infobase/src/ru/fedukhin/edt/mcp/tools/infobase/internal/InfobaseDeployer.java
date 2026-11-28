package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateCallback;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSynchronizationException;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Predicate;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.ToolException;

@Singleton
public class InfobaseDeployer {

    /**
     * @param changedResources ресурсы, которые {@code refreshLocal} увидел изменёнными до деплоя (не больше
     *     {@link #MAX_CHANGED_RESOURCES}); пусто при правках только изнутри EDT
     * @param relatedProjects имена связанных проектов (родитель расширения / расширения конфигурации), которые
     *     обновлялись и ожидались вместе с основным
     * @param warnings то, что не помешало деплою, но делает его итог менее надёжным (модель не дождалась и т.п.)
     * @param updateMs время самого {@code updateInfobase}/{@code reloadInfobase}; {@code durationMs} включает ещё
     *     {@code refreshLocal} и ожидание модели
     * @param dirtyBefore проект и то, что заливается вместе с ним, расходились со снимком перед обновлением;
     *     {@code null} — неизвестно (нет API v2, нет записанного состояния, сбой)
     * @param dirtyAfter то же после обновления
     * @param recordedChanged записанный снимок синхронизации проекта или того, что заливается вместе с ним, изменился за
     *     обновление; {@code null} — снимок до или после не прочитан
     */
    public record DeployResult(boolean ok, long durationMs, List<String> changedResources,
                               List<String> relatedProjects, List<String> warnings, long updateMs,
                               Boolean dirtyBefore, Boolean dirtyAfter, Boolean recordedChanged,
                               List<IProject> updatedExtensions) {
        public DeployResult(boolean ok, long durationMs, List<String> changedResources,
                            List<String> relatedProjects, List<String> warnings, long updateMs,
                            Boolean dirtyBefore, Boolean dirtyAfter, Boolean recordedChanged) {
            this(ok, durationMs, changedResources, relatedProjects, warnings, updateMs,
                dirtyBefore, dirtyAfter, recordedChanged, List.of());
        }

        public DeployResult(boolean ok, long durationMs, List<String> changedResources,
                            List<String> relatedProjects, List<String> warnings, long updateMs,
                            Boolean dirtyBefore, Boolean dirtyAfter) {
            this(ok, durationMs, changedResources, relatedProjects, warnings, updateMs, dirtyBefore, dirtyAfter, null);
        }

        public DeployResult(boolean ok, long durationMs) {
            this(ok, durationMs, List.of(), List.of(), List.of());
        }

        public DeployResult(boolean ok, long durationMs, List<String> changedResources,
                            List<String> relatedProjects, List<String> warnings, long updateMs) {
            this(ok, durationMs, changedResources, relatedProjects, warnings, updateMs, null, null);
        }

        public DeployResult(boolean ok, long durationMs, List<String> changedResources,
                            List<String> relatedProjects, List<String> warnings) {
            this(ok, durationMs, changedResources, relatedProjects, warnings, durationMs);
        }
    }

    /** Предел {@code refreshLocal} одного проекта: файловая система не должна подвешивать деплой. */
    static final long REFRESH_LIMIT_MS = 60_000L;
    public static final int MAX_CHANGED_RESOURCES = ProjectRefresh.MAX_CHANGED;

    private final IInfobaseSynchronizationManager sync;
    private final IBmModelManager models;
    private final IV8ProjectManager projects;
    /** Сдвиг счётчика потоков синхронизации; {@code null} в тестах без сервиса v2. */
    private final SyncV2 syncV2;
    /** Повторяются только транзитные сбои EDT: «ИБ уже подключена» и гонка каталога потоков. */
    private static final Predicate<Throwable> TRANSIENT =
        TransientRetry.ALREADY_CONNECTED.or(TransientRetry.FLOW_RACE);

    @Inject
    public InfobaseDeployer(IInfobaseSynchronizationManager sync, IBmModelManager models, IV8ProjectManager projects,
                            SyncV2 syncV2) {
        this.sync = sync;
        this.models = models;
        this.projects = projects;
        this.syncV2 = syncV2;
    }

    public InfobaseDeployer(IInfobaseSynchronizationManager sync, IBmModelManager models, IV8ProjectManager projects) {
        this(sync, models, projects, null);
    }

    /**
     * Вызывается в теле задания {@code deploy_project}: монитор задания отменяют {@code cancel_job} и его лимит
     * времени, замок базы держится до конца задания.
     *
     * <p>Порядок: {@code refreshLocal} проекта и связанных с ним, ожидание модели BM, подключение базы, затем
     * {@code updateInfobase} или {@code reloadInfobase} по режиму. Без первых двух шагов правка файла мимо EDT
     * (A17) не попадает в модель, и деплой отвечает успехом за сотни миллисекунд, ничего не загрузив. Вокруг обновления
     * читается {@code isProjectDirty}: из него {@link DeployOutcome} делает честный итог.
     */
    public DeployResult deploy(IProject project, InfobaseReference ref, DeployMode mode,
                                IProgressMonitor monitor) throws ToolException {
        return deploy(project, ref, mode, monitor, null);
    }

    /** Последняя проверка перед самим обновлением; отказ останавливает деплой. */
    @FunctionalInterface
    public interface BeforeUpdate {
        void check(List<IProject> loaded) throws ToolException;
    }

    /** @param beforeUpdate вызывается после подключения базы, прямо перед обновлением; {@code null} — нечего проверять */
    public DeployResult deploy(IProject project, InfobaseReference ref, DeployMode mode, IProgressMonitor monitor,
                               BeforeUpdate beforeUpdate) throws ToolException {
        long t0 = System.currentTimeMillis();
        checkCanceled(monitor);
        List<IProject> scope = new ArrayList<>();
        scope.add(project);
        for (IProject related : relatedProjects(project)) {
            if (related != null && !scope.contains(related)) scope.add(related);
        }
        List<String> changed = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (IProject p : scope) {
            checkCanceled(monitor);
            for (String path : refresh(p, monitor, warnings)) {
                if (changed.size() < MAX_CHANGED_RESOURCES) changed.add(path);
            }
        }
        for (IProject p : scope) {
            checkCanceled(monitor);
            String reason = ModelWait.waitForModel(models, p);
            if (reason != null) {
                warnings.add("ожидание модели проекта '" + p.getName() + "' не завершилось штатно: " + reason
                    + "; изменения последних секунд могли не попасть в деплой");
            }
        }
        // Рефреш не уложился, модель не дождались или рефреш нашёл правки: «было чисто» тогда не доказывает noChanges.
        boolean cleanNotProven = !warnings.isEmpty() || !changed.isEmpty();
        // Ожидание модели отмену не слушает (до 15 минут): поток просыпается уже после таймаута, когда замок
        // базы снят и мог начаться повторный деплой.
        checkCanceled(monitor);
        if (syncV2 != null) {
            // Две EDT делят %APPDATA%/.1cedt/ib-sync/flows: разводим номера потоков по PID (B5).
            syncV2.ensureFlowCounterShifted().ifPresent(reason -> warnings.add(
                "не удалось развести номера потоков синхронизации между экземплярами EDT: " + reason));
        }
        checkCanceled(monitor);
        Boolean connected = invokeIsConnected(project, ref);
        if (connected == null || !connected) {
            try {
                retryTransient(() -> {
                    checkCanceled(monitor);
                    sync.connectInfobase(project, ref, monitor);
                    return null;
                });
            } catch (Exception e) {
                onConnectFailure(e, connected);
            }
        }
        checkCanceled(monitor);
        List<IProject> loaded;
        try {
            loaded = loadedProjects(project);
        } catch (RuntimeException | LinkageError e) {
            // Состав неизвестен: правка могла быть в расширении, которого мы не спросили.
            if (beforeUpdate != null) {
                throw new ToolException("EDT не предоставила список загружаемых проектов для проверки потери данных", e);
            }
            loaded = List.of(project);
            cleanNotProven = true;
        }
        Boolean dirtyBefore = dirtyBeforeUpdate(project, loaded, ref);
        if (cleanNotProven && Boolean.FALSE.equals(dirtyBefore)) dirtyBefore = null;
        if (beforeUpdate != null) beforeUpdate.check(List.copyOf(loaded));
        checkCanceled(monitor);
        Map<String, EdtSyncSnapshot.Recorded> recordedBefore = recordedState(project, scope, loaded, ref);
        // Для первого деплоя держатель EDT может существовать без снимка (UNDEFINED).
        // Только подтверждённое отсутствие отличается от ошибки чтения.
        boolean initialSnapshot = recordedBefore == null && loaded.size() > 1 && syncV2 != null
            && syncV2.previousConfiguration(project, ref).snapshotAbsent();
        Map<String, EdtSyncSnapshot.Recorded> previousExtensions = initialSnapshot ? Map.of() : recordedBefore;
        long updateStart = System.currentTimeMillis();
        boolean ok = invokeUpdateInfobase(project, ref, mode, monitor);
        long updateMs = System.currentTimeMillis() - updateStart;
        Boolean dirtyAfter = anyDirty(loaded, ref);
        var recordedAfter = recordedState(project, scope, loaded, ref);
        Boolean recordedChanged = recordedChanged(recordedBefore, recordedAfter, loaded);
        List<IProject> updatedExtensions = List.of();
        if (loaded.size() > 1 && ok) {
            if (previousExtensions == null || recordedAfter == null) {
                warnings.add("EDT не вернула снимки зависимых расширений: их параметры защиты не проверены");
            } else {
                updatedExtensions = loaded.stream().filter(p -> !p.equals(project))
                    .filter(p -> recordedAfter.get(p.getName()) != null
                        && !sameFiles(previousExtensions.get(p.getName()), recordedAfter.get(p.getName())))
                    .toList();
            }
        }
        List<String> related = new ArrayList<>();
        for (int i = 1; i < scope.size(); i++) related.add(scope.get(i).getName());
        return new DeployResult(ok, System.currentTimeMillis() - t0, changed, related, warnings, updateMs,
            dirtyBefore, dirtyAfter, recordedChanged, updatedExtensions);
    }

    /**
     * Записанный снимок синхронизации по имени проекта; {@code null} — не прочитан. Снимок один на проект конфигурации и
     * его расширения: у расширения он лежит под родителем ({@code scope}).
     */
    protected Map<String, EdtSyncSnapshot.Recorded> recordedState(IProject project, List<IProject> scope,
                                                                  List<IProject> loaded, InfobaseReference ref) {
        if (syncV2 == null) return null;
        try {
            IProject root = scope.size() > 1 ? scope.get(1) : project;
            List<String> names = new ArrayList<>();
            for (IProject p : loaded) {
                if (!p.equals(root)) names.add(p.getName());
            }
            return syncV2.readSnapshot(root, ref, names, false).memory();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Изменился ли снимок хотя бы одного из заливаемых проектов; {@code null} — снимок не прочитан. */
    static Boolean recordedChanged(Map<String, EdtSyncSnapshot.Recorded> before,
                                   Map<String, EdtSyncSnapshot.Recorded> after, List<IProject> loaded) {
        if (before == null || after == null) return null;
        for (IProject p : loaded) {
            if (!sameFiles(before.get(p.getName()), after.get(p.getName()))) return Boolean.TRUE;
        }
        return Boolean.FALSE;
    }

    private static boolean sameFiles(EdtSyncSnapshot.Recorded a, EdtSyncSnapshot.Recorded b) {
        if (a == null || b == null) return a == b;
        if (a.files().size() != b.files().size()) return false;
        for (Map.Entry<String, byte[]> e : a.files().entrySet()) {
            if (!b.files().containsKey(e.getKey()) || !Arrays.equals(e.getValue(), b.files().get(e.getKey()))) return false;
        }
        return true;
    }

    /**
     * Что {@code updateInfobase} заливает одним вызовом: сам проект и, у конфигурации, её расширения (dep.A1). Правка
     * только в расширении при чистой конфигурации — это всё равно правка, а не {@code noChanges}.
     */
    protected List<IProject> loadedProjects(IProject project) {
        return projectsToUpdate(project, projects);
    }

    public static List<IProject> projectsToUpdate(IProject project, IV8ProjectManager projects) {
        List<IProject> out = new ArrayList<>();
        out.add(project);
        if (projects == null) return out;
        if (!(projects.getProject(project) instanceof IExtensionProject)) {
            for (IProject extension : SyncStateProbe.dependentOf(project, projects.getProjects(IExtensionProject.class))) {
                if (!out.contains(extension)) out.add(extension);
            }
        }
        return out;
    }

    /**
     * {@code isProjectDirty} без держателя состояния всегда отвечает «грязный», а после перезапуска EDT держателя ещё
     * нет. Такой ответ о правках ничего не говорит: неизвестно, иначе холостой деплой выглядел бы примененным.
     */
    private Boolean dirtyBeforeUpdate(IProject project, List<IProject> loaded, InfobaseReference ref) {
        Boolean dirty = anyDirty(loaded, ref);
        return Boolean.TRUE.equals(dirty) && !hasRecordedState(project, ref) ? null : dirty;
    }

    /** Хотя бы один проект грязный — {@code true}; иначе неизвестный ответ делает неизвестным и итог. */
    private Boolean anyDirty(List<IProject> loaded, InfobaseReference ref) {
        boolean unknown = false;
        for (IProject p : loaded) {
            Boolean dirty = isDirty(p, ref);
            if (Boolean.TRUE.equals(dirty)) return true;
            if (dirty == null) unknown = true;
        }
        return unknown ? null : Boolean.FALSE;
    }

    /** @return {@code null} — неизвестно: API v2 нет или вызов сбоит */
    protected Boolean isDirty(IProject project, InfobaseReference ref) {
        return syncV2 == null ? null : syncV2.projectDirty(project, ref).dirty();
    }

    /** Есть ли у EDT записанное состояние пары в памяти. */
    protected boolean hasRecordedState(IProject project, InfobaseReference ref) {
        return syncV2 != null && syncV2.readSnapshot(project, ref, List.of(), false).memory() != null;
    }

    /** Отменённый деплой не идёт в базу. */
    private static void checkCanceled(IProgressMonitor monitor) {
        if (monitor != null && monitor.isCanceled()) {
            throw new OperationCanceledException();
        }
    }

    /**
     * Сбой подключения. «Уже подключена» — цель шага достигнута, идём к обновлению: {@code isConnected}
     * мог ответить {@code false} раньше, чем другой поток или повтор подключили базу.
     */
    private static void onConnectFailure(Exception e, Boolean connected) throws ToolException {
        if (TransientRetry.ALREADY_CONNECTED.test(e)) {
            return;
        }
        if (e instanceof ToolException te) {
            throw te;
        }
        if (e instanceof RuntimeException re) {
            throw re;
        }
        if (connected == null && e instanceof InfobaseSynchronizationException) {
            // Старый EDT: узнать, подключена ли ИБ, нечем, поэтому connectInfobase зовётся
            // вслепую и на уже подключённой базе законно ругается. Реальную проблему,
            // если она есть, покажет следующий шаг — updateInfobase.
            return;
        }
        throw deployFailure(null, e);
    }

    /**
     * Проекты, которые надо обновить и дождаться вместе с основным: для расширения — родительская конфигурация
     * (расширение загружается поверх неё, и её устаревшая модель даёт no-op), для конфигурации — пусто.
     */
    protected List<IProject> relatedProjects(IProject project) {
        if (projects == null) return List.of();
        try {
            IV8Project v8 = projects.getProject(project);
            if (v8 instanceof IExtensionProject extension) {
                IProject parent = extension.getParentProject();
                if (parent != null && parent.exists() && parent.isOpen()) return List.of(parent);
            }
        } catch (RuntimeException | LinkageError e) {
            // связанные проекты — улучшение точности; без них деплой остаётся прежним
        }
        return List.of();
    }

    /**
     * {@code refreshLocal} проекта с пределом {@link #REFRESH_LIMIT_MS}.
     *
     * @return пути ресурсов, которые рефреш увидел изменёнными
     */
    protected List<String> refresh(IProject project, IProgressMonitor monitor, List<String> warnings)
            throws ToolException {
        try {
            return ProjectRefresh.run(project, monitor, REFRESH_LIMIT_MS, warnings);
        } catch (CoreException e) {
            throw new ToolException("deploy failed: refreshLocal проекта '" + project.getName() + "': "
                + e.getMessage(), e);
        }
    }

    /**
     * Вызывает {@code IInfobaseSynchronizationManager.updateInfobase} через рефлексию.
     *
     * <p>Возвращаемый тип этого метода менялся между версиями 1C:EDT:
     * {@code boolean} (dt.platform.services.core ≤ 19.x) → {@code IStatus} (core 21.0.0+, EDT 2026.x).
     * Прямой вызов, скомпилированный против одной версии, падает на другой с
     * {@code NoSuchMethodError} (JVM резолвит метод вместе с возвращаемым типом). Рефлексия
     * ищет метод только по имени и типам параметров (они стабильны), поэтому один байткод
     * работает на обеих ветках EDT. Результат интерпретируется в {@link #interpretUpdateResult}.
     */
    /**
     * Вызывает {@code IInfobaseSynchronizationManager.isConnected} через рефлексию.
     *
     * <p>Метод появился только в dt.platform.services.core 21 (EDT 2026.x): на EDT ≤2025.1
     * (core 18/19) прямой вызов давал {@code NoSuchMethodError} ещё до updateInfobase, то есть
     * deploy_project был неработоспособен на всей ветке 2023.x, хотя плагин заявлен dual-version.
     *
     * @return {@code true}/{@code false} — ответ платформы; {@code null} — метода нет (старый EDT)
     */
    protected Boolean invokeIsConnected(IProject project, InfobaseReference ref) throws ToolException {
        try {
            Method m = IInfobaseSynchronizationManager.class.getMethod("isConnected",
                IProject.class, InfobaseReference.class);
            return (Boolean) m.invoke(sync, project, ref);
        } catch (NoSuchMethodError | NoSuchMethodException e) {
            return null;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw deployFailure(null, cause);
        } catch (IllegalAccessException e) {
            throw new ToolException("deploy failed: cannot call isConnected: " + e.getMessage(), e);
        }
    }

    /** Метод менеджера синхронизации по имени и стабильным типам параметров; точка подмены для тестов. */
    protected Method syncMethod(String name) throws NoSuchMethodException {
        return IInfobaseSynchronizationManager.class.getMethod(name,
            IProject.class, InfobaseReference.class, IInfobaseUpdateCallback.class,
            boolean.class, IProgressMonitor.class);
    }

    /**
     * {@code updateInfobase} (INCREMENTAL) или {@code reloadInfobase} (FULL). Четвёртый аргумент
     * {@code keepConnected} всегда {@code false}: раньше сюда подставлялся {@code force}, которому платформа
     * такого смысла не давала.
     */
    private boolean invokeUpdateInfobase(IProject project, InfobaseReference ref, DeployMode mode,
                                         IProgressMonitor monitor) throws ToolException {
        IInfobaseUpdateCallback callback = NoopUpdateCallback.create();
        String methodName = mode == DeployMode.FULL ? "reloadInfobase" : "updateInfobase";
        try {
            return retryTransient(() -> {
                checkCanceled(monitor);
                Method m = syncMethod(methodName);
                Object res = m.invoke(sync, project, ref, callback, false, monitor);
                return interpretUpdateResult(res);
            });
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof InfobaseSynchronizationException) {
                // Старый EDT сигнализирует конфликт checked-исключением.
                throw deployFailure(null, cause);
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error er) {
                throw er;
            }
            throw deployFailure(null, cause == null ? e : cause);
        } catch (NoSuchMethodException e) {
            if (mode == DeployMode.FULL) {
                throw new ToolException("deploy failed: режим mode=full (reloadInfobase) недоступен "
                    + "на этой версии EDT: метода нет. Используйте mode=incremental", e);
            }
            throw new ToolException("deploy failed: несовместимый EDT API " + methodName + ": "
                + e.getMessage(), e);
        } catch (IllegalAccessException e) {
            throw new ToolException("deploy failed: несовместимый EDT API " + methodName + ": "
                + e.getMessage(), e);
        } catch (ToolException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw deployFailure(null, e);
        }
    }

    /**
     * Один повтор после транзитного сбоя. Исключение из рефлексивного вызова приходит как
     * {@link InvocationTargetException}: предикат смотрит цепочку причин, так что оно распознаётся.
     * Текст {@link ToolException} от {@code deployFailure} тоже несёт признак сбоя в корневой причине.
     */
    private static <T> T retryTransient(Callable<T> action) throws Exception {
        return TransientRetry.once(action, TRANSIENT);
    }

    /**
     * Ошибка деплоя с видом и корневой причиной вместо верхнего сообщения обёртки EDT. Исходный
     * (верхний) текст не теряется: он добавляется строкой, если корень его не содержит.
     */
    public static ToolException deployFailure(IStatus status, Throwable thrown) {
        DeployErrorClassifier.Classified c = DeployErrorClassifier.classify(status, thrown);
        String top = status != null ? status.getMessage() : (thrown == null ? null : thrown.getMessage());
        String message = c.toMessage();
        if (top != null && !top.isBlank() && !c.rootCause().contains(EdtErrorChain.maskSecrets(top))) {
            message += "\nИсходный текст: " +EdtErrorChain.maskSecrets(top);
        }
        return new ToolException(message, thrown);
    }

    /** Отмена в исключении статуса, в его причинах, в статусе {@link CoreException} или вложенных статусах. */
    static OperationCanceledException cancellationIn(IStatus status) {
        if (status == null) return null;
        for (Throwable t = status.getException(); t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof OperationCanceledException cancel) return cancel;
            if (t instanceof CoreException core && core.getStatus() != status) {
                OperationCanceledException inner = cancellationIn(core.getStatus());
                if (inner != null) return inner;
            }
        }
        for (IStatus child : status.getChildren()) {
            OperationCanceledException inner = cancellationIn(child);
            if (inner != null) return inner;
        }
        return null;
    }

    /**
     * Приводит результат {@code updateInfobase} к {@code boolean ok}, поддерживая обе версии API:
     * <ul>
     *   <li>{@link Boolean} (старый EDT) — возвращается как есть;</li>
     *   <li>{@link IStatus} (EDT 2026.x) — {@code ERROR} поднимается как {@link ToolException}
     *       (иначе провал синхронизации проглатывается молча), {@code CANCEL} → {@code false},
     *       {@code OK}/{@code INFO}/{@code WARNING} → {@code true}.</li>
     * </ul>
     */
    private static boolean interpretUpdateResult(Object res) throws ToolException {
        if (res instanceof Boolean b) {
            return b;
        }
        if (res instanceof IStatus s) {
            int sev = s.getSeverity();
            // EDT оборачивает отмену монитора в ERROR с OperationCanceledException: это штатный исход, а не сбой.
            OperationCanceledException cancel = sev == IStatus.ERROR ? cancellationIn(s) : null;
            if (cancel != null) throw cancel;
            if (sev == IStatus.ERROR) {
                throw deployFailure(s, null);
            }
            return sev != IStatus.CANCEL;
        }
        // Неизвестный тип результата, но исключения не было — считаем deploy успешным.
        return true;
    }
}
