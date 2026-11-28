package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import java.nio.file.Path;
import java.util.ArrayList;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ZeroByteModuleFix;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ProjectFromInfobaseUpdater;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SignatureDiff;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SnapshotRepairMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncStateProbe;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncStateReport;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

public final class RepairInfobaseSyncStateTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final InfobaseTargets targets;
    private final InfobaseJobs jobs;
    private final SyncV2 sync;
    private final SyncStateProbe probe;

    private final ProjectFromInfobaseUpdater updater;

    @Inject public RepairInfobaseSyncStateTool(InfobaseTargets targets, InfobaseJobs jobs, SyncV2 sync,
            SyncStateProbe probe, ProjectFromInfobaseUpdater updater) {
        this.updater = updater;
        this.targets = targets;
        this.jobs = jobs;
        this.sync = sync;
        this.probe = probe;
    }

    @Override public String name() { return "repair_infobase_sync_state"; }

    @Override public String description() {
        return "Preview with dryRun=true before running with dryRun=false. Inspect the backup path. mark "
            + "accepts project signatures and can hide real differences. fullResync replaces project sources.";
    }

    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("project", "Configuration or extension project", true)
            .string("infobase", "Associated infobase (default: project binding)", false)
            .stringEnum("mode", "Default reset. mark accepts project signatures. fullResync replaces sources.",
                List.of("reset", "mark", "fullResync", "downgradeFormat"), false)
            .bool("discardProjectChanges", "fullResync only: allow replacing local changes with infobase contents")
            .bool("fix", "reset only: quarantine added empty extension modules without metadata references")
            .bool("dryRun", "Preview only (default true). Set false to start a repair job").build();
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        var project = targets.openProject(ToolArgs.required(args, "project"));
        targets.configurationOrExtensionProject(project);
        var configuration = targets.snapshotConfiguration(project);
        var target = targets.resolve(project, ToolArgs.optional(args, "infobase"), false);
        InfobaseReference ref = target.infobase();
        SnapshotRepairMode mode;
        try { mode = SnapshotRepairMode.parse(ToolArgs.optional(args, "mode")); }
        catch (IllegalArgumentException e) { throw new ToolException(e.getMessage(), e); }
        boolean dryRun = ToolArgs.flag(args, "dryRun", true);
        boolean full = mode == SnapshotRepairMode.FULL_RESYNC;
        boolean fix = ToolArgs.flag(args, "fix", false);
        if (fix && (mode != SnapshotRepairMode.RESET || configuration.equals(project))) {
            throw new ToolException("fix применяется с reset к проекту расширения");
        }
        ZeroByteModuleFix modules = fix ? ZeroByteModuleFix.find() : null;
        boolean discard = ToolArgs.flag(args, "discardProjectChanges", false);
        if (!full && discard) throw new ToolException("discardProjectChanges применяется только к fullResync");
        var echo = new LinkedHashMap<String,Object>();
        echo.put("project", project.getName());
        echo.put("infobase", ref.getName());
        echo.put("mode", mode.wire);
        echo.put("dryRun", dryRun);
        if (target.warning() != null) echo.put("warning", target.warning());
        if (full) echo.put("discardProjectChanges", discard);
        if (dryRun) {
            if (full || fix) {
                return jobs.startAndWait(name(), "предпросмотр ремонта " + project.getName(), ref,
                    "preview|" + project.getName() + "|" + mode.wire + "|" + fix + "|" + discard, Duration.ofMinutes(20),
                    ctx -> {
                        echo.forEach(ctx::put);
                        ctx.step("preview", () -> {
                            var result = sync.repairSnapshot(configuration, project, ref, mode, true);
                            result.forEach(ctx::put);
                            if (full) {
                                ctx.put("projectsAtRisk", updater.projectsAtRiskAfterModelSync(List.of(project), ref));
                                ctx.put("signatureDiff", probeDetails(configuration, project, ref));
                            }
                            if (fix) {
                                var paths = candidates(modules, configuration, project, ref);
                                ctx.put("zeroByteCandidates", paths);
                                if (!paths.isEmpty()) ctx.put("wouldChange", true);
                            }
                            return null;
                        });
                    }, echo, Duration.ofSeconds(3));
            }
            echo.putAll(sync.repairSnapshot(configuration, project, ref, mode, true));
            if (mode == SnapshotRepairMode.DOWNGRADE_FORMAT) echo.put("signatureDiff", probeDetails(configuration, project, ref));
            return echo;
        }
        return jobs.start(name(), "ремонт снимка " + project.getName(), ref, project.getName() + "|" + mode.wire + "|" + discard + "|" + fix,
            Duration.ofMinutes(15), ctx -> {
                echo.forEach(ctx::put);
                if (full && !discard) {
                    var risks = updater.projectsAtRiskAfterModelSync(List.of(project), ref);
                    ctx.put("projectsAtRisk", risks);
                    if (!risks.isEmpty()) throw new ToolException(SyncV2.atRiskMessage(risks));
                }
                List<String> candidates = fix ? candidates(modules, configuration, project, ref) : List.of();
                if (fix) ctx.put("zeroByteCandidates", candidates);
                if (candidates.isEmpty()) {
                    var result = ctx.step("repair-snapshot", () -> sync.repairSnapshot(configuration, project, ref, mode, false));
                    result.forEach(ctx::put);
                } else {
                    var backup = ctx.step("backup-before-quarantine", () -> sync.checkpoint(configuration, ref));
                    backup.forEach(ctx::put);
                    Path quarantine = Path.of((String) backup.get("backupPath")).resolveSibling("zero-byte-modules");
                    ctx.put("quarantinePath", quarantine.toString());
                    var moved = new ArrayList<String>();
                    try {
                        ctx.step("quarantine-empty-modules", () -> {
                            if (!Boolean.FALSE.equals(sync.flowActive(ref))) throw new ToolException("Идёт синхронизация базы");
                            if (!candidates(modules, configuration, project, ref).containsAll(candidates)) {
                                throw new ToolException("Состояние модулей изменилось после резервирования");
                            }
                            moved.addAll(modules.quarantine(project, candidates, quarantine));
                            return null;
                        });
                        var result = ctx.step("repair-snapshot", () -> sync.repairSnapshot(configuration, project, ref, mode, false));
                        result.forEach(ctx::put);
                        backup.forEach(ctx::put);
                    } catch (Exception | LinkageError e) {
                        if (!moved.isEmpty()) {
                            try { modules.restore(project, moved, quarantine); }
                            catch (ToolException rollback) {
                                e.addSuppressed(rollback);
                                throw new ToolException(rollback.getMessage() + ". Первичный сбой: " + e.getMessage(), e);
                            }
                        }
                        throw e;
                    }
                    ctx.put("quarantined", moved);
                    ctx.put("changed", true);
                    String wait = updater.waitForModel(project);
                    ctx.put("signatureDiff", wait == null ? probeDetails(configuration, project, ref)
                        : Map.of("available", false, "reason", wait));
                }
                if (full) {
                    var outcome = ctx.step("reload-from-infobase",
                        () -> updater.fullResync(project, ref, discard, ctx.monitor()));
                    ctx.put("resolution", outcome.resolution());
                    ctx.put("changed", true);
                    if (outcome.warning() != null) ctx.put("reloadWarning", outcome.warning());
                }
                if (full || mode == SnapshotRepairMode.DOWNGRADE_FORMAT) {
                    ctx.put("signatureDiff", probeDetails(configuration, project, ref));
                }
            }, echo);
    }

    private List<String> candidates(ZeroByteModuleFix modules, IProject configuration, IProject project,
            InfobaseReference ref) throws ToolException {
        String wait = updater.waitForModel(project);
        if (wait != null) throw new ToolException("Модель не готова к проверке пустых модулей: " + wait);
        var current = probe.currentSignatures(project);
        var baseline = probe.snapshot(configuration, ref, List.of(project.getName()));
        var memory = baseline.memory() == null ? null : baseline.memory().get(project.getName());
        var disk = baseline.disk() == null ? null : baseline.disk().get(project.getName());
        if (current.files() == null || memory == null || disk == null) {
            throw new ToolException("Для fix требуются подписи проекта и оба снимка расширения");
        }
        var added = new ArrayList<>(current.files().keySet());
        added.removeAll(memory.files().keySet());
        added.removeAll(disk.files().keySet());
        return modules.candidates(project, added);
    }

    private Map<String, Object> probeDetails(IProject configuration,
            IProject project, InfobaseReference ref) {
        var current = probe.currentSignatures(project);
        var snapshot = probe.snapshot(configuration, ref,
            configuration.equals(project) ? List.of() : List.of(project.getName()));
        if (current.files() == null || snapshot.disk() == null) {
            String reason = current.files() == null ? current.failure() : snapshot.diskFailure();
            return Map.of("available", false, "reason", java.util.Objects.toString(reason, "Снимок недоступен"));
        }
        var recorded = snapshot.disk().get(project.getName());
        var files = recorded == null ? Map.<String, byte[]>of() : recorded.files();
        return SyncStateReport.diff(SignatureDiff.compare(current.files(), files, 20), recorded);
    }
}
