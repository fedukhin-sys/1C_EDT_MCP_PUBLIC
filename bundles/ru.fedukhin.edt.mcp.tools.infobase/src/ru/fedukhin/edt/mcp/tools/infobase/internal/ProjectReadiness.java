package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.wiring.ServiceAccess;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;

@Singleton
public final class ProjectReadiness implements IProjectReadiness.Provider {
    private final InfobaseTargets targets;
    private final SyncV2 sync;
    private final IBmModelManager models;
    private final Map<IProject, IdleImports> idleImports = new java.util.WeakHashMap<>();
    private record IdleImports(java.util.Set<org.eclipse.core.runtime.jobs.Job> jobs, long since) { }

    @Inject public ProjectReadiness(InfobaseTargets targets, SyncV2 sync, IBmModelManager models) {
        this.targets = targets;
        this.sync = sync;
        this.models = models;
    }

    @Override public Map<String, Object> beforeWrite(String name, String module, byte[] planned)
            throws ToolException {
        IProject project = targets.openProject(name);
        var active = new ArrayList<InfobaseReference>();
        boolean unknown = false;
        List<InfobaseReference> bindings;
        try {
            bindings = targets.syncInfobases(project);
        } catch (ToolException e) {
            return Map.of("warning", "EDT не предоставила привязки баз, состояние синхронизации не проверено");
        }
        for (var ref : bindings) {
            Boolean flow = sync.flowActive(ref);
            if (Boolean.TRUE.equals(flow)) active.add(ref);
            if (flow == null) unknown = true;
        }
        if (active.isEmpty()) {
            return unknown ? Map.of("warning", "EDT не предоставила состояние потока синхронизации")
                : Map.of();
        }
        var baselines = new ArrayList<Map<String, byte[]>>();
        if (unknown) baselines.add(Map.of());
        IProject configuration = targets.snapshotConfiguration(project);
        for (var ref : active) {
            var snapshots = sync.readSnapshot(configuration, ref,
                configuration.equals(project) ? List.of() : List.of(name), true);
            var saved = snapshots.disk() == null ? null : snapshots.disk().get(name);
            baselines.add(saved == null ? Map.of() : saved.files());
        }
        if (project.getLocation() == null) throw new ToolException("У проекта нет локального каталога для резервной копии");
        try {
            var storage = project.getWorkingLocation("ru.fedukhin.edt.mcp.tools.infobase");
            if (storage == null) throw new IOException("Недоступен служебный каталог проекта EDT");
            var backup = FlowBackup.save(project.getLocation().toFile().toPath(), storage.toFile().toPath(),
                baselines, module, planned);
            return Map.of("warning", "Идёт синхронизация базы. Исходники и записываемый модуль сохранены в резервной копии",
                "backupPath", backup.toString());
        } catch (IOException | SecurityException e) {
            throw new ToolException("Не удалось сохранить резервную копию до записи модуля: " + e.getMessage(), e);
        }
    }

    @Override public Readiness status(String name) throws ToolException {
        IProject project = targets.openProject(name);
        List<InfobaseReference> bindings;
        try {
            bindings = targets.syncInfobases(project);
        } catch (InfobaseTargets.ModelPendingException e) {
            synchronized (idleImports) { idleImports.remove(project); }
            return new Readiness(EdtImportJobs.busyNames(project), false, null);
        }
        Boolean active = false;
        for (var reference : bindings) {
            Boolean state = sync.flowActive(reference);
            if (Boolean.TRUE.equals(state)) {
                active = true;
                break;
            }
            if (state == null) active = null;
        }
        boolean modelSynced;
        try {
            var model = new ModelReadiness(models, ServiceAccess.get(IDerivedDataManagerProvider.class));
            modelSynced = model.isReady(project);
        } catch (RuntimeException | LinkageError e) {
            modelSynced = false;
        }
        var jobs = EdtImportJobs.busyJobs(project);
        var names = jobs.stream().map(org.eclipse.core.runtime.jobs.Job::getName).distinct().sorted().toList();
        synchronized (idleImports) {
            if (modelSynced && Boolean.FALSE.equals(active) && !jobs.isEmpty() && jobs.stream().allMatch(EdtImportJobs::runningImport)) {
                long now = System.nanoTime();
                var set = java.util.Set.copyOf(jobs);
                var idle = idleImports.get(project);
                if (idle == null || !idle.jobs().equals(set)) {
                    idleImports.put(project, new IdleImports(set, now));
                } else if (now - idle.since() >= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(EdtImportJobs.STALL_MS)) {
                    return new Readiness(List.of(), true, false, names);
                }
            } else {
                idleImports.remove(project);
            }
        }
        return new Readiness(names, modelSynced, active);
    }
}
