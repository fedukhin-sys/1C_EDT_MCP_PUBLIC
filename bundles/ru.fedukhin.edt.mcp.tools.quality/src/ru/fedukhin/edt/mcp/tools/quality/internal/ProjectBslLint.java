package ru.fedukhin.edt.mcp.tools.quality.internal;

import java.nio.charset.Charset;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceProxyVisitor;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Ограниченная дополнительная проверка файлов src. Штатные маркеры и решение о деплое остаются у EDT. */
public final class ProjectBslLint {
    private static final int MAX_MODULES = 256;
    private static final int MAX_BYTES = 1024 * 1024;

    private ProjectBslLint() {}

    /** Проверяет один файл либо весь src, начиная с файлов, замеченных при refreshLocal. */
    public static Map<String, Object> scan(IProject project, List<String> paths, String scope, Instant deadline) {
        var progress = new Progress();
        boolean wholeProject = "project".equals(scope);
        Set<String> first = paths == null ? Set.of() : new LinkedHashSet<>(paths);
        if (wholeProject || !first.isEmpty()) {
            try {
                Bounded.call(() -> {
                    var root = project.getLocation().toFile().toPath().toRealPath();
                    for (String path : first) {
                        progress.checkBudget(deadline);
                        if (!isModule(path)) continue;
                        if (wholeProject && !path.startsWith("src/")) continue;
                        IFile file = project.getFile(path);
                        if (wholeProject && !file.exists()) continue;
                        progress.inspect(file, root);
                    }
                    if (wholeProject) {
                        project.getFolder("src").accept((IResourceProxyVisitor) proxy -> {
                            progress.checkBudget(deadline);
                            if (proxy.getType() == IResource.FILE && isModule(proxy.getName())) {
                                var file = (IFile) proxy.requestResource();
                                if (!first.contains(file.getProjectRelativePath().toPortableString())) progress.inspect(file, root);
                            }
                            if (proxy.getType() == IResource.FILE) return false;
                            if (proxy.isLinked()) {
                                progress.incomplete("outsideSource");
                                return false;
                            }
                            return true;
                        }, IResource.NONE);
                    }
                    return null;
                }, deadline, "диагностика BSL");
            } catch (Bounded.TimedOut e) {
                progress.incomplete("deadline");
            } catch (OperationCanceledException e) {
                progress.cancelled();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                progress.incomplete("interrupted");
            } catch (Exception | LinkageError e) {
                progress.incomplete("readFailed");
            }
        }
        return progress.snapshot(scope);
    }

    public static boolean isModule(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".bsl");
    }

    private static final class Progress {
        private final List<Map<String, Object>> findings = new ArrayList<>();
        private final Set<String> reasons = new LinkedHashSet<>();
        private int checked;
        private int visited;

        synchronized void incomplete(String reason) { reasons.add(reason); }

        synchronized void cancelled() {
            if (!reasons.contains("deadline") && !reasons.contains("moduleLimit")) reasons.add("cancelled");
        }

        void checkBudget(Instant deadline) {
            if (!Instant.now().isBefore(deadline) || Thread.currentThread().isInterrupted()) {
                incomplete("deadline");
                throw new OperationCanceledException();
            }
        }

        void inspect(IFile file, java.nio.file.Path root) {
            if (visited == MAX_MODULES) {
                incomplete("moduleLimit");
                throw new OperationCanceledException();
            }
            visited++;
            try {
                String path = file.getProjectRelativePath().toPortableString();
                if (!path.startsWith("src/") || file.isLinked(IResource.CHECK_ANCESTORS)
                        || !file.getLocation().toFile().toPath().toRealPath().startsWith(root.resolve("src"))) {
                    incomplete("outsideSource");
                    return;
                }
                long stamp = file.getModificationStamp();
                byte[] bytes;
                try (var in = file.getContents()) { bytes = in.readNBytes(MAX_BYTES + 1); }
                if (bytes.length > MAX_BYTES) {
                    incomplete("moduleSize");
                    return;
                }
                var source = Charset.forName(file.getCharset()).newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                if (source.startsWith("\uFEFF")) source = source.substring(1);
                var lint = new ArrayList<Map<String, Object>>();
                var errors = BslLint.inspectModule(source, path, lint);
                if (errors.size() >= BslLint.MAX_LINT_FINDINGS) incomplete("findingLimit");
                for (String error : errors) {
                    int line = Integer.parseInt(error.substring(0, error.indexOf(':')));
                    lint.add(Map.of("line", line, "rule", "syntaxError", "severity", "error", "message", "Ошибка синтаксиса BSL"));
                }
                if (stamp == IResource.NULL_STAMP || stamp != file.getModificationStamp() || !file.isSynchronized(IResource.DEPTH_ZERO)) {
                    incomplete("fileChanged");
                    return;
                }
                synchronized (this) {
                    checked++;
                    for (var finding : lint) {
                        if (finding.get("rule").equals("lintUnavailable")) reasons.add("parserUnavailable");
                        if (findings.size() == BslLint.MAX_LINT_FINDINGS) {
                            reasons.add("findingLimit");
                            break;
                        }
                        var item = new LinkedHashMap<>(finding);
                        item.put("path", path);
                        findings.add(item);
                    }
                }
            } catch (ToolException e) {
                incomplete("parserUnavailable");
            } catch (Exception | LinkageError e) {
                incomplete("readFailed");
            }
        }

        synchronized Map<String, Object> snapshot(String scope) {
            var result = new LinkedHashMap<String, Object>();
            result.put("lintScope", scope);
            result.put("lintCheckedModules", checked);
            result.put("lint", List.copyOf(findings));
            result.put("lintIncomplete", !reasons.isEmpty());
            if (!reasons.isEmpty()) result.put("lintIncompleteReasons", List.copyOf(reasons));
            return result;
        }
    }
}
