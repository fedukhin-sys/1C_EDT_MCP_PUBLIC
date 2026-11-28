package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.version.IRuntimeVersionSupport;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.jar.Manifest;
import java.util.TreeMap;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PmfEditor;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.edt.workspace.DtProjectLifecycle;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

/** Меняет ветку платформы в PMF и ждёт повторной активации модели EDT. */
public final class SetProjectRuntimeVersionTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final java.util.function.Supplier<IRuntimeVersionSupport> versions =
        () -> com._1c.g5.wiring.ServiceAccess.get(IRuntimeVersionSupport.class);
    private final InfobaseTargets targets;
    private final InfobaseRegistry registry;
    private final InfobaseJobs jobs;
    private final SyncV2 sync;
    private final IInfobaseAssociationManager associations;
    private final DtProjectLifecycle lifecycle;

    @Inject public SetProjectRuntimeVersionTool(InfobaseTargets targets,
            InfobaseRegistry registry, InfobaseJobs jobs, IInfobaseAssociationManager associations, IV8ProjectManager projects, SyncV2 sync) {
        this.targets = targets;
        this.sync = sync;
        this.registry = registry;
        this.jobs = jobs;
        this.associations = associations;
        this.lifecycle = DtProjectLifecycle.production(projects);
    }

    @Override public String name() { return "set_project_runtime_version"; }
    @Override public String description() {
        return "Set the EDT runtime version and reopen each changed project. Specify one project or its infobase.";
    }
    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("project", "EDT project", false)
            .string("infobase", "Configuration and its associated extension projects", false)
            .string("version", "Supported EDT runtime branch, for example 8.3.27", true).build();
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        String version = ToolArgs.required(args, "version");
        String projectName = ToolArgs.optional(args, "project");
        String ib = ToolArgs.optional(args, "infobase");
        if ((projectName == null) == (ib == null)) throw new ToolException("Укажите project или infobase");
        var support = versions.get();
        if (support == null) throw new ToolException("EDT не предоставила список поддерживаемых версий");
        if (support.getSupportedVersions().stream().noneMatch(v -> v.toString().equals(version))) {
            throw new ToolException("EDT не поддерживает Runtime-Version " + version);
        }
        var selected = new ArrayList<IProject>();
        InfobaseReference ref = null;
        if (projectName != null) {
            var project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
            if (!project.exists()) throw new ToolException("Проект не найден: " + projectName);
            selected.add(project);
            var bindings = project.isOpen() ? targets.syncInfobases(project) : List.<InfobaseReference>of();
            if (bindings.size() == 1) ref = bindings.get(0);
        } else {
            ref = registry.unique(ib);
            IProject base;
            try {
                base = associations.getAssociation(ref).map(IInfobaseAssociation::getProject).orElse(null);
            } catch (InfobaseAssociationException e) {
                throw new ToolException("Не удалось получить проект конфигурации базы", e);
            }
            if (base == null || !base.exists()) throw new ToolException("Проект конфигурации базы не найден");
            if (base.isOpen()) targets.configurationProject(base);
            selected.add(base);
            var targetKey = InfobaseLockKey.of(ref);
            for (var ext : targets.extensionProjects(base)) {
                var project = ext.getProject();
                if (targets.syncInfobases(project).stream().anyMatch(b -> targetKey.equals(InfobaseLockKey.of(b)))) {
                    selected.add(project);
                }
            }
            for (var candidate : base.getWorkspace().getRoot().getProjects()) {
                if (selected.contains(candidate) || !childOf(candidate, base)) continue;
                if (candidate.isOpen()) {
                    if (targets.syncInfobases(candidate).stream().anyMatch(b -> targetKey.equals(InfobaseLockKey.of(b)))) {
                        selected.add(candidate);
                    }
                } else {
                    var own = targets.associatedInfobases(candidate);
                    if (own.isEmpty() || own.contains(ref.getName())) selected.add(candidate);
                }
            }
            selected.subList(1, selected.size()).sort(Comparator.comparing(IProject::getName));
        }
        var names = selected.stream().map(IProject::getName).toList();
        Map<String,Object> echo = Map.of("projects", names, "version", version);
        String subject = String.join("|", names) + "|" + version;
        var requestedBase = ref;
        ru.fedukhin.edt.mcp.core.jobs.JobBody body = ctx -> {
            var acquired = new ArrayList<InterProcessLock>();
            try {
                var bindings = new TreeMap<String, InfobaseReference>();
                if (requestedBase != null) bindings.put(InfobaseLockKey.of(requestedBase), requestedBase);
                for (var project : selected) {
                    if (project.isOpen()) for (var linked : targets.syncInfobases(project)) {
                        bindings.put(InfobaseLockKey.of(linked), linked);
                    }
                }
                for (var binding : bindings.entrySet()) {
                    acquired.add(InterProcessLock.acquire(binding.getKey(), name() + " " + subject, Duration.ZERO));
                    requireIdle(binding.getValue());
                }
                var plans = new ArrayList<Change>();
                for (var project : selected) plans.add(plan(project, version));
                var results = new ArrayList<Map<String,Object>>();
                var done = new ArrayList<Change>();
                try {
                    for (var plan : plans) {
                        boolean changed = !Arrays.equals(plan.before(), plan.after());
                        if (changed) {
                            ctx.step("runtime-version " + plan.project().getName(), () -> {
                                apply(plan, ctx.monitor(), bindings.keySet());
                                done.add(plan);
                                return null;
                            });
                        }
                        results.add(Map.of("project", plan.project().getName(), "previousVersion", plan.oldVersion(),
                            "version", version, "changed", changed));
                    }
                } catch (Exception failure) {
                    var rollbackErrors = new ArrayList<String>();
                    for (int n = done.size() - 1; n >= 0; n--) {
                        var plan = done.get(n);
                        try { apply(plan.inverse(), new NullProgressMonitor(), bindings.keySet()); }
                        catch (Exception rollback) {
                            failure.addSuppressed(rollback);
                            rollbackErrors.add(plan.project().getName() + ": " + rollback.getMessage());
                        }
                    }
                    if (!rollbackErrors.isEmpty()) throw new ToolException("Сбой возврата версий: "
                        + String.join(", ", rollbackErrors) + ". Первичный сбой: " + failure.getMessage(), failure);
                    throw failure;
                }
                ctx.put("results", results);
            } finally {
                for (int i = acquired.size() - 1; i >= 0; i--) acquired.get(i).close();
            }
        };
        String workspaceKey = "edt-runtime-version:" + selected.get(0).getWorkspace().getRoot().getLocation();
        return jobs.start(name(), "смена версии платформы " + version, workspaceKey, subject,
            Duration.ofHours(3), body, echo);
    }

    private void requireIdle(InfobaseReference ref) throws ToolException {
        Boolean active = sync.flowActive(ref);
        if (active == null) throw new ToolException("EDT не подтвердила отсутствие синхронизации базы " + ref.getName());
        if (active) throw new ToolException("Идёт синхронизация базы " + ref.getName());
    }

    private static boolean childOf(IProject candidate, IProject base) throws ToolException {
        if (candidate.getLocation() == null) return false;
        Path file = candidate.getLocation().toFile().toPath().resolve("DT-INF/PROJECT.PMF");
        if (!Files.isRegularFile(file)) return false;
        try (var input = Files.newInputStream(file)) {
            return base.getName().equals(new Manifest(input).getMainAttributes().getValue("Base-Project"));
        } catch (IOException e) {
            throw new ToolException("Не удалось определить базовый проект из PMF проекта " + candidate.getName(), e);
        }
    }

    private record Change(IProject project, Path file, byte[] before, byte[] after, String oldVersion, String newVersion, boolean open) {
        Change inverse() { return new Change(project, file, after, before, newVersion, oldVersion, open); }
    }

    private Change plan(IProject project, String version) throws IOException, ToolException {
        if (!project.exists() || project.getLocation() == null) throw new ToolException("Проект недоступен: " + project.getName());
        var resource = project.getFile("DT-INF/PROJECT.PMF");
        Path file = project.getLocation().toFile().toPath().toRealPath().resolve("DT-INF/PROJECT.PMF");
        if ((project.isOpen() && resource.isLinked(org.eclipse.core.resources.IResource.CHECK_ANCESTORS)) || !file.equals(file.toRealPath())) {
            throw new ToolException("Манифест проекта перенаправлен: " + project.getName());
        }
        byte[] before = Files.readAllBytes(file);
        var pmf = PmfEditor.read(before);
        return new Change(project, file, before, pmf.replace(version), pmf.version(), version, project.isOpen());
    }

    private void apply(Change plan, IProgressMonitor monitor, java.util.Set<String> lockedBases) throws Exception {
        IProject project = plan.project();
        if (plan.open() != project.isOpen() || !Arrays.equals(Files.readAllBytes(plan.file()), plan.before())) {
            throw new ToolException("Проект или его PMF изменился с начала задания: " + project.getName());
        }
        if (!plan.open()) {
            if (monitor.isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
            replace(plan.file(), plan.before(), plan.after());
            return;
        }
        boolean wrote = false;
        try {
            closeIdleProject(project, monitor, lockedBases);
            if (!lifecycle.drainAfterClose(project, monitor)) throw new ToolException("EDT ещё освобождает модель проекта");
            if (monitor.isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
            replace(plan.file(), plan.before(), plan.after());
            wrote = true;
            project.open(monitor);
            String activation = lifecycle.awaitActivation(project, monitor);
            if (activation != null) throw new ToolException(activation);
            if (!plan.newVersion().equals(String.valueOf(versions.get().getRuntimeVersion(project)))) {
                throw new ToolException("EDT не подтвердила версию " + plan.newVersion() + " проекта " + project.getName());
            }
        } catch (Exception failure) {
            try {
                var recovery = new NullProgressMonitor();
                if (wrote) {
                    if (project.isOpen()) closeIdleProject(project, recovery, lockedBases);
                    if (!lifecycle.drainAfterClose(project, recovery)) throw new IOException("Модель проекта ещё занята");
                    replace(plan.file(), plan.after(), plan.before());
                }
            } catch (Exception rollback) {
                failure.addSuppressed(rollback);
                throw new ToolException("Не удалось вернуть PMF проекта " + project.getName() + ": " + rollback.getMessage()
                    + ". Первичный сбой: " + failure.getMessage(), failure);
            } finally {
                if (!project.isOpen()) project.open(new NullProgressMonitor());
            }
            throw failure;
        }
    }

    private void closeIdleProject(IProject project, IProgressMonitor monitor, java.util.Set<String> lockedBases)
            throws ToolException, org.eclipse.core.runtime.CoreException {
        for (var binding : targets.syncInfobases(project)) {
            if (!lockedBases.contains(InfobaseLockKey.of(binding))) {
                throw new ToolException("Привязки проекта изменились: " + binding.getName());
            }
            requireIdle(binding);
        }
        project.close(monitor);
    }

    private static void replace(Path file, byte[] expected, byte[] updated) throws IOException {
        if (!file.equals(file.toRealPath())) throw new IOException("Путь PMF перенаправлен");
        Path temp = Files.createTempFile(file.getParent(), ".mcp-pmf-", ".tmp");
        try {
            Files.copy(file, temp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.write(temp, updated, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            if (!Arrays.equals(expected, Files.readAllBytes(file))) throw new IOException("PMF изменился во время задания");
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
