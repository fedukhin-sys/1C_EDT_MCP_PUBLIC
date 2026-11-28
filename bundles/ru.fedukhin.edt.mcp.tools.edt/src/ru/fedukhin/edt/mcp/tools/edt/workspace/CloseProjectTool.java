package ru.fedukhin.edt.mcp.tools.edt.workspace;

import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

public class CloseProjectTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    /** Тождественность операции для {@link McpJobs#attachOrStart}; наружу не выдаётся, адрес задания — jobId. */
    static final String IDENTITY_PREFIX = "close_project|";

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DtProjectLifecycle lifecycle;
    private final Supplier<McpJobs> jobs;

    @Inject
    public CloseProjectTool(IV8ProjectManager projectManager) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(),
             DtProjectLifecycle.production(projectManager), McpJobs::get);
    }

    public CloseProjectTool(Supplier<IWorkspaceRoot> rootSupplier, DtProjectLifecycle lifecycle,
                            Supplier<McpJobs> jobs) {
        this.rootSupplier = rootSupplier;
        this.lifecycle = lifecycle;
        this.jobs = jobs;
    }

    @Override public String name() { return "close_project"; }
    @Override public String description() {
        return "Close a project in the workspace (idempotent). Runs as a job: returns the result if done within "
            + "waitSeconds, else jobId, poll get_job_status. A repeated call attaches to the running job.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> nameProp = new LinkedHashMap<>();
        nameProp.put("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", ToolProperty.described(nameProp, "EDT workspace project name"));
        properties.put("waitSeconds", JobAnswers.waitProperty());
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("name"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String name = GetProjectTool.stringArg(args, "name");
        IProject project = rootSupplier.get().getProject(name);
        if (!project.exists()) {
            throw new ToolException("project '" + name + "' not found");
        }
        java.time.Duration wait = JobAnswers.waitArg(args.get("waitSeconds"));
        McpJobs registry = jobs.get();
        // Ответ с jobId развязывает руки клиенту: закрытие параллельно идущему открытию оставило бы проект без модели.
        var opening = registry.findLive(OpenProjectTool.IDENTITY_PREFIX + name);
        if (opening.isPresent()) {
            throw new ToolException("проект '" + name + "' сейчас открывается: задание " + opening.get().id()
                + ", дождитесь его в get_job_status и повторите");
        }
        McpJobs.Launch launch = registry.attachOrStart(IDENTITY_PREFIX + name,
            () -> registry.start(name(), "закрытие проекта " + name, DtProjectLifecycle.JOB_LIMIT,
                ctx -> runClose(ctx, project, name), null));
        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("name", name);
        return JobAnswers.answer(launch, echo, wait);
    }

    private void runClose(JobContext ctx, IProject project, String name) throws Exception {
        ctx.put("name", name);
        ctx.step("close", () -> {
            if (project.isOpen()) {
                try {
                    project.close(ctx.monitor());
                } catch (CoreException e) {
                    throw new ToolException("failed to close '" + name + "': " + e.getMessage());
                }
                // Drain EDT's async DT-project teardown so a later open_project does
                // not race a still-pending teardown job.
                try {
                    if (!lifecycle.drainAfterClose(project, ctx.monitor())) {
                        // Проект закрыт, но EDT ещё снимает его модель: открытие сейчас гонялось бы с этим.
                        ctx.put("releasing", true);
                        ctx.put("warning", "проект '" + name + "' закрыт, но EDT ещё освобождает его модель: "
                            + "подождите и повторите open_project, если он откажет");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ToolException("interrupted while closing '" + name + "'");
                }
            }
            return null;
        });
        ctx.put("open", project.isOpen());
    }
}
