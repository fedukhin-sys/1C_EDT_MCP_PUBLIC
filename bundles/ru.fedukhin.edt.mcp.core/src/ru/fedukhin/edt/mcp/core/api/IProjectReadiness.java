package ru.fedukhin.edt.mcp.core.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Platform;

/** Готовность модели проекта и состояние связанных с ним информационных баз. */
@FunctionalInterface
public interface IProjectReadiness {
    Readiness status(String project) throws ToolException;

    record Readiness(List<String> busyJobs, boolean modelSynced, Boolean flowActive, List<String> stalledImports) {
        public Readiness(List<String> busyJobs, boolean modelSynced, Boolean flowActive) {
            this(busyJobs, modelSynced, flowActive, List.of());
        }
        public Readiness {
            busyJobs = List.copyOf(busyJobs);
            stalledImports = List.copyOf(stalledImports);
        }
        public boolean ready() {
            return modelSynced && busyJobs.isEmpty() && Boolean.FALSE.equals(flowActive);
        }

        public Map<String, Object> toMap() {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("ready", ready());
            fields.put("busyJobs", busyJobs);
            if (!stalledImports.isEmpty()) fields.put("stalledImportJobs", stalledImports);
            fields.put("modelSynced", modelSynced);
            fields.put("flowActive", flowActive);
            return fields;
        }
    }

    default Map<String, Object> describe(String project) {
        try {
            return status(project).toMap();
        } catch (ToolException | RuntimeException | LinkageError e) {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("ready", false);
            fields.put("flowActive", null);
            fields.put("readinessWarning", "Не удалось проверить готовность проекта: " + e.getClass().getSimpleName());
            return fields;
        }
    }

    @FunctionalInterface
    interface WriteProtection {
        Map<String, Object> beforeWrite(String project, String module, byte[] planned) throws ToolException;
    }

    interface Provider extends IProjectReadiness, WriteProtection { }

    static Provider find() throws ToolException {
        var registry = Platform.getExtensionRegistry();
        if (registry == null) throw new ToolException("Реестр расширений Eclipse недоступен");
        var entries = registry.getConfigurationElementsFor("ru.fedukhin.edt.mcp.core.projectReadiness");
        if (entries.length != 1) throw new ToolException("Сервис готовности проектов EDT недоступен");
        try {
            return (Provider) entries[0].createExecutableExtension("class");
        } catch (CoreException | RuntimeException | LinkageError e) {
            throw new ToolException("Не удалось получить сервис готовности проектов EDT", e);
        }
    }
}
