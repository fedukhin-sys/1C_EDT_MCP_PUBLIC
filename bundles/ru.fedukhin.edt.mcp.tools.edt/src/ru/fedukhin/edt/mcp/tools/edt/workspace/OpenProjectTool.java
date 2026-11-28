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

public class OpenProjectTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    /** Тождественность операции для {@link McpJobs#attachOrStart}; наружу не выдаётся, адрес задания — jobId. */
    static final String IDENTITY_PREFIX = "open_project|";

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final DtProjectLifecycle lifecycle;
    private final Supplier<McpJobs> jobs;

    @Inject
    public OpenProjectTool(IV8ProjectManager projectManager) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(),
             DtProjectLifecycle.production(projectManager), McpJobs::get);
    }

    public OpenProjectTool(Supplier<IWorkspaceRoot> rootSupplier, DtProjectLifecycle lifecycle,
                           Supplier<McpJobs> jobs) {
        this.rootSupplier = rootSupplier;
        this.lifecycle = lifecycle;
        this.jobs = jobs;
    }

    @Override public String name() { return "open_project"; }
    @Override public String description() {
        return "Open a project in the workspace (idempotent). Runs as a job: returns the result if done within "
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
        var closing = registry.findLive(CloseProjectTool.IDENTITY_PREFIX + name);
        if (closing.isPresent()) {
            throw new ToolException("проект '" + name + "' сейчас закрывается: задание " + closing.get().id()
                + ", дождитесь его в get_job_status и повторите");
        }
        McpJobs.Launch launch = registry.attachOrStart(IDENTITY_PREFIX + name,
            () -> registry.start(name(), "открытие проекта " + name, DtProjectLifecycle.JOB_LIMIT,
                ctx -> runOpen(ctx, project, name), null));
        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("name", name);
        return JobAnswers.answer(launch, echo, wait);
    }

    private void runOpen(JobContext ctx, IProject project, String name) throws Exception {
        ctx.put("name", name);
        ctx.step("open", () -> {
            if (!project.isOpen()) {
                try {
                    project.open(ctx.monitor());
                } catch (CoreException e) {
                    throw new ToolException("failed to open '" + name + "': " + e.getMessage());
                }
            }
            return null;
        });
        // Wait for EDT to register and keep the DT project; surface a warning if
        // it does not activate (BUG-NEW-B — pending interactive data migration).
        String warning = ctx.step("await-activation", () -> {
            try {
                return lifecycle.awaitActivation(project, ctx.monitor());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ToolException("interrupted while waiting for '" + name + "' to activate");
            }
        });
        ctx.put("open", project.isOpen());
        if (warning != null) {
            ctx.put("warning", warning);
        }
    }
}
