package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Чтение и изменение свойств расширений под замком выбранной ИБ. */
public class InfobaseExtensionSettings {
    private final InfobaseRegistry registry;
    private final IInfobaseAssociationManager associations;
    private final ThickClientOps ops;
    private final InfobaseJobs jobs;
    private final InfobaseTargets targets;
    private final SyncV2 sync;

    @Inject
    public InfobaseExtensionSettings(InfobaseRegistry registry, IInfobaseAssociationManager associations,
                                     ThickClientOps ops, InfobaseJobs jobs, InfobaseTargets targets, SyncV2 sync) {
        this.registry = registry;
        this.associations = associations;
        this.ops = ops;
        this.jobs = jobs;
        this.targets = targets;
        this.sync = sync;
    }

    public Map<String, Object> list(String tool, String name) throws ToolException {
        var ref = resolve(name);
        var project = projectFor(ref);
        return jobs.startAndWait(tool, "расширения базы " + name, ref, name, Duration.ofMinutes(5), ctx -> {
            var rows = ctx.step("read-properties", () -> ops.extensionProperties(project, ref, ctx.monitor(), null,
                session -> session.extensions().properties().get().allExtensions().exec().stream()
                    .map(ExtensionProtections::describe).toList()));
            if (project == null) {
                ctx.put("extensions", rows);
                return;
            }
            Map<String, List<String>> projects = new LinkedHashMap<>();
            for (var ext : targets.extensionProjects(project)) {
                String extName = InfobaseTargets.extensionName(ext);
                if (extName != null) projects.computeIfAbsent(extName.toLowerCase(Locale.ROOT),
                    k -> new java.util.ArrayList<>()).add(ext.getProject().getName());
            }
            var names = projects.values().stream().flatMap(List::stream).toList();
            var snapshot = sync.readSnapshot(project, ref, names, false);
            for (var row : rows) {
                var matched = projects.getOrDefault(row.get("name").toString().toLowerCase(Locale.ROOT), List.of());
                row.put("projects", matched);
                if (matched.size() == 1) {
                    String ext = matched.get(0);
                    row.put("project", ext);
                    var record = snapshot.memory() == null ? null : snapshot.memory().get(ext);
                    if (record != null) {
                        row.put("snapshotTimestamp", record.timestamp());
                        row.put("snapshotUuid", record.configurationUuid());
                    }
                }
            }
            ctx.put("extensions", rows);
            if (snapshot.failure() != null) ctx.put("snapshotWarning", snapshot.failure());
        }, Map.of("infobase", name), Duration.ofSeconds(15));
    }

    public Map<String, Object> set(String tool, String name, String extension, Boolean safe, Boolean protection,
                                   Boolean active, boolean confirmed) throws ToolException {
        if (safe == null && protection == null && active == null) {
            throw new ToolException("Укажите safeMode, unsafeActionProtection или active");
        }
        var ref = resolve(name);
        if (!local(ref) && !confirmed) throw new ToolException("Для этой базы укажите confirmNonLocal=true: " + name);
        var project = projectFor(ref);
        String subject = extension.toLowerCase(Locale.ROOT) + "/" + safe + "/" + protection + "/" + active;
        return jobs.startAndWait(tool, "свойства расширения " + extension, ref, subject, Duration.ofMinutes(5),
            ctx -> ctx.put("properties", ctx.step("extension-properties", () ->
                ops.extensionProperties(project, ref, ctx.monitor(), extension, session ->
                    ExtensionProtections.describe(ExtensionProtections.setAndVerify(session, extension, safe, protection, active))))),
            Map.of("infobase", name, "extension", extension), Duration.ofSeconds(15));
    }

    static boolean local(InfobaseReference ref) {
        var connection = ref.getConnectionString();
        if (connection instanceof FileConnectionString file) {
            String path = file.getFile();
            if (path == null || path.isBlank() || path.replace('\\', '/').startsWith("//")) return false;
            try {
                var directory = java.nio.file.Path.of(path);
                if (!directory.isAbsolute()) return false;
                var real = directory.toRealPath();
                if (java.io.File.separatorChar == '\\') {
                    int type = com.sun.jna.platform.win32.Kernel32.INSTANCE.GetDriveType(real.getRoot().toString());
                    return type == com.sun.jna.platform.win32.WinBase.DRIVE_FIXED;
                }
                return java.util.Set.of("ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "apfs", "tmpfs")
                    .contains(java.nio.file.Files.getFileStore(real).type());
            } catch (java.io.IOException | RuntimeException | LinkageError e) {
                return false;
            }
        }
        return connection instanceof ServerConnectionString server && isLoopbackServer(server);
    }

    public static boolean isLoopbackServer(ServerConnectionString server) {
        return server.getServer() != null && server.getServer().trim().matches("(?i)(?:localhost|127[.]0[.]0[.]1|\\[::1\\])(?::[0-9]+)?|::1");
    }

    private InfobaseReference resolve(String name) throws ToolException {
        return registry.unique(name);
    }

    private IProject projectFor(InfobaseReference ref) throws ToolException {
        try {
            return associations.getAssociation(ref).map(IInfobaseAssociation::getProject).orElse(null);
        } catch (InfobaseAssociationException e) {
            throw new ToolException("Не удалось прочитать связь базы с проектом", e);
        }
    }
}
