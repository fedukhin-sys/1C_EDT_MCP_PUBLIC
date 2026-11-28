package ru.fedukhin.edt.mcp.tools.edt.jobs;

import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.McpJob;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/**
 * Отмена фонового задания. Отвечает только сводкой: подробности с текстами ошибок даёт {@code get_job_status},
 * поэтому через слой обезличивания инструмент не идёт.
 */
public class CancelJobTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<McpJobs> jobs;

    @Inject
    public CancelJobTool() {
        this(McpJobs::get);
    }

    public CancelJobTool(Supplier<McpJobs> jobs) {
        this.jobs = jobs;
    }

    @Override public String name() { return "cancel_job"; }

    @Override public String description() {
        return "Ask a background job to stop. Cooperative: a running job stops when its EDT operation notices and "
            + "holds the infobase lock until then; finished work is not rolled back. Poll get_job_status.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> jobId = new LinkedHashMap<>();
        jobId.put("type", "string");
        jobId.put("description", "Job id");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("jobId", jobId);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("jobId"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        Object idArg = args == null ? null : args.get("jobId");
        if (!(idArg instanceof String id) || id.isBlank()) {
            throw new ToolException("missing or empty 'jobId' argument");
        }
        McpJob job = jobs.get().find(id).orElseThrow(() -> new ToolException(
            "задание '" + id + "' не найдено. Задания живут в памяти этой инстанции 1C:EDT и "
                + "теряются при её перезапуске; текущие задания покажет list_jobs"));
        boolean requested = !job.isFinished();
        if (requested) jobs.get().cancel(id, "cancel_job");
        Map<String, Object> out = job.summary();
        out.put("cancelRequested", requested);
        if (!job.isFinished()) out.put("poll", "get_job_status");
        return out;
    }
}
