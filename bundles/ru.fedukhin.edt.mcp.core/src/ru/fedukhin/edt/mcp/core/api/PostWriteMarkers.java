package ru.fedukhin.edt.mcp.core.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.eclipse.core.resources.IFile;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;

/** Прикладывает диагностику записанного файла к успешному результату мутации. */
public final class PostWriteMarkers {
    private static final int WAIT_SECONDS = 20;

    private PostWriteMarkers() {}

    public static Map<String, Object> option() {
        return Map.of("type", "boolean", "description", "Wait for EDT markers on the written file and include them in the response");
    }

    public static void collect(IFile file, Map<String, Object> result) {
        if (file == null || !file.exists()) {
            result.put("markers", List.of());
            result.put("markersIncomplete", true);
            result.put("markersIncompleteReason", "objectUnresolved");
            return;
        }
        collect(file, file.getModificationStamp(), result);
    }

    public static void collect(IFile file, long stamp, Map<String, Object> result) {
        collect(file, stamp, result, check(file), Instant.now().plusSeconds(WAIT_SECONDS));
    }

    /** Оба файла одной правки делят общий срок ожидания. */
    public static void collect(IFile first, IFile second, Map<String, Object> result) {
        Instant deadline = Instant.now().plusSeconds(WAIT_SECONDS);
        var files = List.of(first, second);
        var stamps = files.stream().map(IFile::getModificationStamp).toList();
        List<Object> markers = new ArrayList<>();
        Map<String, String> incompleteFiles = new LinkedHashMap<>();
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i);
            Map<String, Object> page = new LinkedHashMap<>();
            collect(file, stamps.get(i), page, check(file), deadline);
            markers.addAll((List<?>) page.get("markers"));
            if (Boolean.TRUE.equals(page.get("markersIncomplete"))) {
                incompleteFiles.put(file.getProjectRelativePath().toPortableString(), (String) page.get("markersIncompleteReason"));
            }
        }
        result.put("markers", markers);
        result.put("markersIncomplete", !incompleteFiles.isEmpty());
        if (!incompleteFiles.isEmpty()) {
            result.put("markersIncompleteReason", incompleteFiles.values().iterator().next());
            result.put("markersIncompleteFiles", incompleteFiles);
        }
    }

    private static Callable<Object> check(IFile file) {
        return () -> {
            var registry = McpCorePlugin.getPlugin().getInjector().getInstance(IToolRegistry.class);
            var check = registry.byName("check_run").orElseThrow(() -> new ToolException("Нет инструмента check_run"));
            return check.call(Map.of("project", file.getProject().getName(),
                "path", file.getProjectRelativePath().toPortableString(), "waitSeconds", WAIT_SECONDS,
                "clearFirst", false, "limit", 100));
        };
    }

    static void collect(IFile file, long stamp, Map<String, Object> result, Callable<Object> check, Instant deadline) {
        result.put("markers", List.of());
        String reason;
        try {
            var answer = Bounded.call(check, deadline, "маркеры записанного файла");
            if (!(answer instanceof Map<?, ?> page) || !(page.get("markers") instanceof List<?> markers)) {
                reason = "readFailed";
            } else if (!file.exists() || stamp == IFile.NULL_STAMP || stamp != file.getModificationStamp()) {
                reason = "fileChanged";
            } else {
                result.put("markers", markers);
                if (!Boolean.TRUE.equals(page.get("completed")) || !Boolean.TRUE.equals(page.get("modelReady"))) {
                    reason = "validationPending";
                } else if (page.get("total") instanceof Number n && n.longValue() > markers.size()) {
                    reason = "resultLimit";
                    result.put("markersTotal", n.longValue());
                } else {
                    result.put("markersIncomplete", false);
                    return;
                }
            }
        } catch (Bounded.TimedOut e) {
            reason = "validationPending";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            reason = "validationPending";
        } catch (Exception | LinkageError e) {
            reason = "readFailed";
        }
        result.put("markersIncomplete", true);
        result.put("markersIncompleteReason", reason);
    }
}
