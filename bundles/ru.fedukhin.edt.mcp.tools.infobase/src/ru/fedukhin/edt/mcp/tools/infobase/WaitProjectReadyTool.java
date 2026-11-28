package ru.fedukhin.edt.mcp.tools.infobase;

import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ProjectReadiness;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

public final class WaitProjectReadyTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    private final IProjectReadiness readiness;

    @Inject public WaitProjectReadyTool(ProjectReadiness readiness) { this.readiness = readiness; }

    @Override public String name() { return "wait_project_ready"; }

    @Override public String description() {
        return "Wait for EDT model computations, project builds, and associated infobase synchronization. "
            + "Returns readiness details or a jobId for get_job_status.";
    }

    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("project", "Open EDT project", true)
            .integer("timeoutSeconds", "Readiness deadline (default 120 seconds)", 1, 3600)
            .integer("waitSeconds", "Seconds to wait for the job response; zero returns immediately", 0, 240).build();
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        String project = ToolArgs.required(args, "project");
        int seconds = ToolArgs.integer(args, "timeoutSeconds", 120, 1, 3600);
        var wait = JobAnswers.waitArg(args.get("waitSeconds"));
        var jobs = McpJobs.get();
        var launch = jobs.attachOrStart(name() + "|" + seconds + "|" + project,
            () -> jobs.start(name(), project, Duration.ofSeconds(seconds + 5L), ctx -> {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
                ctx.put("project", project);
                ctx.step("wait-project-ready", () -> {
                    // От конца импорта до постановки автосборки есть короткое окно.
                    boolean previouslyReady = false;
                    while (!ctx.monitor().isCanceled()) {
                        var status = readiness.status(project);
                        status.toMap().forEach(ctx::put);
                        if (status.ready() && previouslyReady) return null;
                        previouslyReady = status.ready();
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) throw new ToolException("Проект не готов за " + seconds + " с");
                        TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(350)));
                    }
                    throw new OperationCanceledException();
                });
            }, null));
        return JobAnswers.answer(launch, Map.of("project", project), wait);
    }
}
