package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.core.jobs.StepStatus;

/** Проверяет применимость через платформу и читает события только из журнала выбранной ИБ. */
public final class ExtensionApplyCheck {
    public static final String EVENT = "_$Session$_.ConfigExtensionApplyError";
    private final ThickClientOps ops;
    private final InfobaseTargets targets;

    @Inject public ExtensionApplyCheck(ThickClientOps ops, InfobaseTargets targets) {
        this.ops = ops;
        this.targets = targets;
    }

    public void checkNames(JobContext ctx, IExtensionProject ext, InfobaseReference ref) {
        try {
            var installed = ops.listExtensions(ext.getProject(), ref, ctx.monitor()).stream()
                .map(n -> n.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
            var matches = new ArrayList<String>();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
            for (var other : targets.extensionProjects(ext.getParentProject())) {
                if (ctx.monitor().isCanceled()) throw new OperationCanceledException();
                if (other.getProject().equals(ext.getProject())) continue;
                String name = InfobaseTargets.extensionName(other);
                if (name != null && name.equalsIgnoreCase(InfobaseTargets.extensionName(ext))) {
                    ctx.record("extension-name-scan", StepStatus.WARNING,
                        "Имени расширения соответствуют несколько проектов в EDT: " + name);
                    continue;
                }
                if (name == null || !installed.contains(name.toLowerCase(Locale.ROOT)) || !targets.belongsTo(other.getProject(), ref)) continue;
                if (!scan(ext.getProject().getLocation().toFile().toPath().resolve("src"),
                        other.getProject().getLocation().toFile().toPath().resolve("src"), name, deadline, matches)) {
                    ctx.record("extension-name-scan", StepStatus.WARNING, "Проверка имён ограничена по времени или объёму");
                    break;
                }
            }
            if (!matches.isEmpty()) {
                ctx.put("duplicateExtensionObjects", List.copyOf(matches));
                ctx.record("extension-object-names", StepStatus.WARNING, "Одноимённые собственные объекты расширений " + matches);
            }
        } catch (OperationCanceledException e) {
            throw e;
        } catch (ToolException | IOException | RuntimeException e) {
            ctx.record("extension-name-scan", StepStatus.WARNING, "Не удалось проверить имена объектов: " + e.getMessage());
        }
    }

    static boolean scan(Path current, Path other, String otherName, long deadline, List<String> matches) throws IOException {
        if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(other, LinkOption.NOFOLLOW_LINKS)) return false;
        try (DirectoryStream<Path> kinds = Files.newDirectoryStream(current)) {
            for (Path kind : kinds) {
                Path peerKind = other.resolve(kind.getFileName());
                if (!Files.isDirectory(kind, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(peerKind, LinkOption.NOFOLLOW_LINKS)) continue;
                var peers = new java.util.HashMap<String, Path>();
                try (var siblings = Files.newDirectoryStream(peerKind)) {
                    for (Path sibling : siblings) {
                        if (System.nanoTime() >= deadline) return false;
                        if (Files.isDirectory(sibling, LinkOption.NOFOLLOW_LINKS)) peers.put(sibling.getFileName().toString().toLowerCase(Locale.ROOT), sibling);
                    }
                }
                try (DirectoryStream<Path> objects = Files.newDirectoryStream(kind)) {
                    for (Path object : objects) {
                        if (System.nanoTime() >= deadline || matches.size() >= 50) return false;
                        if (!Files.isDirectory(object, LinkOption.NOFOLLOW_LINKS)) continue;
                        String name = object.getFileName().toString();
                        Path peer = peers.get(name.toLowerCase(Locale.ROOT));
                        if (peer == null) continue;
                        Path a = object.resolve(name + ".mdo"), b = peer.resolve(peer.getFileName() + ".mdo");
                        if (!Files.isRegularFile(a, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(b, LinkOption.NOFOLLOW_LINKS)) continue;
                        if (Files.size(a) > 2_000_000 || Files.size(b) > 2_000_000) return false;
                        if (owned(a) && owned(b)) matches.add(otherName + ": " + kind.getFileName() + "/" + name);
                    }
                }
            }
        }
        return true;
    }

    private static boolean owned(Path mdo) throws IOException {
        org.w3c.dom.Element root;
        try {
            var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            root = factory.newDocumentBuilder().parse(mdo.toFile()).getDocumentElement();
        } catch (javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException e) {
            throw new IOException("Не удалось прочитать метаданные " + mdo.getFileName(), e);
        }
        for (var n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if ("objectBelonging".equals(n.getNodeName()) && "Adopted".equals(n.getTextContent().trim())) return false;
        }
        return root.getAttribute("extendedConfigurationObject").isBlank();
    }

    public Map<String, Object> verify(JobContext ctx, IProject project, InfobaseReference ref, String name) {
        var result = new LinkedHashMap<String, Object>();
        result.put("extension", name);
        try {
            ops.canApplyExtension(project, ref, name, ctx.monitor());
            result.put("platformCheck", "passed");
        } catch (ToolException | LinkageError e) {
            result.put("platformCheck", "failed");
            ctx.record("verify-extension " + name, StepStatus.WARNING, "Проверка платформы: " + e.getMessage());
            result.put("platformMessage", e.getMessage());
        }
        if (ctx.monitor().isCanceled()) throw new OperationCanceledException();
        return result;
    }

    public Map<String, Object> checkLog(JobContext ctx, InfobaseReference ref, Instant since) {
        var result = new LinkedHashMap<String, Object>();
        var registry = Platform.getExtensionRegistry();
        var providers = registry == null ? null : registry.getConfigurationElementsFor(
            "ru.fedukhin.edt.mcp.tools.infobase.eventLogProbe");
        if (providers == null || providers.length != 1) {
            result.put("eventLogWarning", "Не найден однозначный источник журнала регистрации");
            return result;
        }
        try {
            var probe = (IEventLogProbe) providers[0].createExecutableExtension("class");
            var events = probe.errorsSince(ref, since, EVENT);
            result.put("eventLog", events);
            if (events.get("matched") instanceof Number total && total.longValue() > 0) {
                ctx.record("extension-apply-events", StepStatus.WARNING, "В базе зарегистрированы ошибки применения расширений");
            }
        } catch (ToolException | org.eclipse.core.runtime.CoreException | RuntimeException | LinkageError e) {
            result.put("eventLogWarning", String.valueOf(e.getMessage()));
        }
        return result;
    }
}
