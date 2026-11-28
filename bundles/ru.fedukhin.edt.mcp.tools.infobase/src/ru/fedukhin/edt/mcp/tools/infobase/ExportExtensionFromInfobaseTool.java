package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

/** Выгружает одно установленное расширение штатным исполнителем EDT для выбранной базы. */
public final class ExportExtensionFromInfobaseTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final InfobaseRegistry registry;
    private final IInfobaseAssociationManager associations;
    private final ThickClientOps operations;
    private final InfobaseJobs jobs;

    @Inject
    public ExportExtensionFromInfobaseTool(InfobaseRegistry registry, IInfobaseAssociationManager associations,
                                           ThickClientOps operations, InfobaseJobs jobs) {
        this.registry = registry;
        this.associations = associations;
        this.operations = operations;
        this.jobs = jobs;
    }

    @Override public String name() { return "export_extension_from_infobase"; }
    @Override public String description() { return "Export an installed configuration extension to a CFE file."; }

    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("infobase", "Registered infobase name or UUID", true)
            .string("extension", "Installed extension name", true).string("outPath", "Absolute .cfe path", true)
            .bool("overwrite", "Replace the destination after a successful export").build();
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String infobase = ToolArgs.required(args, "infobase");
        String extension = ToolArgs.required(args, "extension");
        Path out;
        try {
            out = Path.of(ToolArgs.required(args, "outPath")).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw new ToolException("Недопустимый путь outPath", e);
        }
        if (!out.isAbsolute() || out.getFileName() == null
                || !out.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".cfe")) {
            throw new ToolException("outPath должен быть абсолютным путём к файлу .cfe");
        }
        boolean overwrite = ToolArgs.flag(args, "overwrite", false);
        if (!overwrite && Files.exists(out, LinkOption.NOFOLLOW_LINKS)) throw new ToolException("Файл уже существует: " + out);
        var ref = registry.unique(infobase);
        org.eclipse.core.resources.IProject project;
        try {
            project = associations.getAssociation(ref).map(IInfobaseAssociation::getProject).orElse(null);
        } catch (InfobaseAssociationException e) {
            throw new ToolException("Не удалось определить проект базы " + infobase, e);
        }
        return jobs.start(name(), "выгрузка " + extension + " из " + infobase, ref, extension + " → " + out,
            Duration.ofMinutes(30), ctx -> {
                String installed = ctx.step("find-extension", () -> operations.listExtensions(project, ref, ctx.monitor())
                    .stream().filter(extension::equalsIgnoreCase).findFirst()
                    .orElseThrow(() -> new ToolException("Расширение не установлено в " + infobase + ": " + extension)));
                ctx.step("export-cfe", () -> {
                    Files.createDirectories(out.getParent());
                    Path dir = Files.createTempDirectory(out.getParent(), ".edt-mcp-cfe-");
                    Path staged = dir.resolve("extension.cfe");
                    try {
                        operations.exportExtension(project, ref, installed, staged, ctx.monitor());
                        long size = Files.size(staged);
                        if (size == 0) throw new ToolException("Платформа выгрузила пустой файл");
                        if (ctx.monitor().isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
                        if (overwrite) {
                            Files.move(staged, out, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            Files.move(staged, out);
                        }
                        ctx.put("sizeBytes", size);
                        ctx.put("outPath", out.toString());
                        ctx.put("extension", installed);
                    } finally {
                        Files.deleteIfExists(staged);
                        Files.deleteIfExists(dir);
                    }
                    return null;
                });
            }, Map.of("infobase", infobase, "extension", extension, "outPath", out.toString()));
    }
}
