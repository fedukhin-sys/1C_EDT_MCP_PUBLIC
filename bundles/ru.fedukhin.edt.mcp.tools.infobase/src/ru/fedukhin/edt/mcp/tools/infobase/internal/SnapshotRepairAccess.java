package ru.fedukhin.edt.mcp.tools.infobase.internal;

import static ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncStateRecheck.declaredField;
import static ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncStateRecheck.declaredMethod;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.resource.IResourceStoreManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/** Доступ к снимку через хранилище, которое EDT выбрала для этой пары. */
final class SnapshotRepairAccess {
    private SnapshotRepairAccess() { }

    @FunctionalInterface interface Operation<T> {
        T run(Object holder, Object store, Path directory) throws Exception;
    }

    static <T> T withStore(Object delegate, IProject configuration, InfobaseReference ref,
            boolean write, Operation<T> action) throws ToolException {
        try {
            Class<?> type = delegate.getClass();
            Object owner = declaredMethod(type, "calculateStoreProject", IProject.class).invoke(delegate, configuration);
            if (!configuration.equals(owner)) throw new ToolException("Владелец снимка отличается от проекта конфигурации");
            var find = declaredMethod(type, "findProjectInfobaseSynchronizationStateHolder", IProject.class, InfobaseReference.class);
            Object monitor = declaredField(type, "lock").get(delegate);
            if (monitor == null) throw new ToolException("Недоступен замок хранилища EDT");
            var unlock = write ? declaredMethod(type, "unlockInfobaseState", InfobaseReference.class) : null;
            if (write) {
                declaredMethod(type, "initLockStatesIfAbsent", IProject.class, InfobaseReference.class).invoke(delegate, owner, ref);
                declaredMethod(type, "lockInfobaseState", InfobaseReference.class).invoke(delegate, ref);
            }
            Throwable failed = null;
            try {
                synchronized (monitor) {
                    Object found = find.invoke(delegate, owner, ref);
                    Object holder = found instanceof Optional<?> optional ? optional.orElse(null) : found;
                    if (holder == null) throw new ToolException("EDT ещё не открыла снимок этой базы");
                    Object store = declaredField(holder.getClass(), "synchronizationStore").get(holder);
                    if (store == null) throw new ToolException("Хранилище снимка недоступно");
                    Object main = store.getClass().getMethod("getMainPlatformResourceVersionsPath").invoke(store);
                    if (!(main instanceof Path file) || file.getParent() == null || ref.getUuid() == null
                            || !"ConfigDumpInfo.xml".equals(file.getFileName().toString())
                            || !ref.getUuid().toString().equalsIgnoreCase(file.getParent().getFileName().toString())) {
                        throw new ToolException("EDT вернула неожиданный путь снимка для выбранной базы");
                    }
                    return action.run(holder, store, file.getParent());
                }
            } catch (Exception | LinkageError e) {
                failed = e;
                throw e;
            } finally {
                if (write) {
                    String failure = EdtSyncStateRecheck.unlock(unlock, delegate, ref);
                    if (failure != null) {
                        if (failed != null) failed.addSuppressed(new IOException(failure));
                        else throw new ToolException(failure);
                    }
                }
            }
        } catch (ToolException e) {
            throw e;
        } catch (Exception | LinkageError e) {
            Throwable cause = e instanceof InvocationTargetException target && target.getCause() != null ? target.getCause() : e;
            throw new ToolException("Не удалось обработать снимок синхронизации: " + McpJobs.describe(cause), cause);
        }
    }

    static Map<String, Object> repair(Object delegate, IProject configuration, IProject project, InfobaseReference ref,
            SnapshotRepairMode mode, boolean dryRun, String runtime) throws ToolException {
        boolean extension = !configuration.equals(project);
        return withStore(delegate, configuration, ref, !dryRun, (holder, store, directory) -> {
            if (mode == SnapshotRepairMode.DOWNGRADE_FORMAT) {
                return SnapshotFormatRepair.run(directory, extension ? project.getName() : null, runtime, dryRun);
            }
            if (mode == SnapshotRepairMode.FULL_RESYNC) {
                var report = new LinkedHashMap<String, Object>();
                report.put("direction", "infobaseToProject");
                report.put("wouldReload", true);
                if (!dryRun) report.put("backupPath", SnapshotBackup.checkpoint(directory).toString());
                return report;
            }
            var field = declaredField(holder.getClass(), "state");
            var members = EdtSyncStateRecheck.Members.of(field, store);
            Object original = field.get(holder);
            Object target = original == null || original == members.undefined() ? null
                : extension ? members.extensionsOf(original).get(project.getName()) : original;
            if (target == null || target == members.undefined()) throw new ToolException("В снимке нет состояния выбранного проекта");
            var projects = (IDtProjectManager) declaredField(delegate.getClass(), "dtProjectManager").get(delegate);
            var dt = projects.getDtProject(project);
            if (dt == null) throw new ToolException("Модель проекта не загружена");
            var resources = (IResourceStoreManager) declaredField(delegate.getClass(), "resourceStoreManager").get(delegate);
            var current = resources.getEffectiveResourceMetadata(dt);
            if (current == null || current.isEmpty()) throw new ToolException("EDT не предоставила подписи ресурсов проекта");
            var recorded = EdtSyncSnapshot.signatures((Map<?, ?>)members.resourceMetadata().invoke(target));
            var actual = EdtSyncSnapshot.signatures(current);
            var before = SignatureDiff.compare(actual, recorded, 20);
            Object generation = members.generationId().invoke(target);
            Object disk = store.getClass().getMethod("readState").invoke(store);
            Object diskTarget = disk == null || disk == members.undefined() ? null
                : extension ? members.extensionsOf(disk).get(project.getName()) : disk;
            boolean diskKnown = diskTarget != null && diskTarget != members.undefined();
            var diskFiles = diskKnown
                ? EdtSyncSnapshot.signatures((Map<?, ?>)members.resourceMetadata().invoke(diskTarget))
                : Map.<String, byte[]>of();
            var diskDiff = SignatureDiff.compare(actual, diskFiles, 20);
            Object diskGeneration = diskKnown ? members.generationId().invoke(diskTarget) : null;
            boolean memoryHasGeneration = generation instanceof String text && !text.isBlank();
            boolean change = mode == SnapshotRepairMode.MARK ? !before.matches() || !diskDiff.matches()
                : memoryHasGeneration || !diskKnown || (diskGeneration instanceof String text && !text.isBlank());
            var report = new LinkedHashMap<String, Object>();
            report.put("wouldChange", change);
            report.put("changed", false);
            report.put("memoryDiffBefore", SyncStateReport.diff(before, null));
            report.put("signatureDiff", SyncStateReport.diff(diskDiff, null));
            if (dryRun || !change) return report;

            Object clone = original.getClass().getMethod("clone").invoke(original);
            @SuppressWarnings("unchecked")
            var timestamps = (Map<Object,Object>)declaredField(holder.getClass(), "lastEdtUpdateTimestamps").get(holder);
            var priorTimes = new HashMap<>(timestamps);
            var backup = SnapshotBackup.run(directory, saved -> {
                try {
                    field.set(holder, clone);
                    if (mode == SnapshotRepairMode.RESET) {
                        var reset = EdtSyncStateRecheck.reset(members, holder, project.getName(), extension, false);
                        if (!reset.done()) throw new IOException(reset.reason());
                        if (!memoryHasGeneration) members.write().invoke(store, field.get(holder));
                    } else {
                        Object own = extension ? members.extensionsOf(clone).get(project.getName()) : clone;
                        @SuppressWarnings("unchecked")
                        var metadata = (Map<Object,Object>)members.resourceMetadata().invoke(own);
                        metadata.clear();
                        metadata.putAll(current);
                        members.write().invoke(store, clone);
                        timestamps.remove(dt);
                    }
                    Path intended = extension ? Path.of("ext", project.getName(), "index.idx") : Path.of("index.idx");
                    SnapshotBackup.verifyOtherFiles(directory, saved, intended);
                    Object readBack = store.getClass().getMethod("readState").invoke(store);
                    Object savedTarget = extension ? members.extensionsOf(readBack).get(project.getName()) : readBack;
                    var persisted = EdtSyncSnapshot.signatures((Map<?, ?>)members.resourceMetadata().invoke(savedTarget));
                    var after = SignatureDiff.compare(actual, persisted, 20);
                    if (mode == SnapshotRepairMode.MARK && !after.matches()) throw new IOException("EDT не подтвердила запись подписей");
                    if (mode == SnapshotRepairMode.RESET && members.generationId().invoke(savedTarget) instanceof String id && !id.isBlank()) {
                        throw new IOException("EDT не подтвердила сброс поколения");
                    }
                    report.put("signatureDiff", SyncStateReport.diff(after, null));
                } catch (Exception | LinkageError e) {
                    try {
                        field.set(holder, original);
                        timestamps.clear();
                        timestamps.putAll(priorTimes);
                    } catch (ReflectiveOperationException | RuntimeException rollback) {
                        e.addSuppressed(rollback);
                    }
                    throw new IOException("Сбой изменения состояния EDT: " + McpJobs.describe(e), e);
                }
            });
            report.put("backupPath", backup.toString());
            report.put("changed", true);
            return report;
        });
    }
}
