package ru.fedukhin.edt.mcp.tools.bslsem;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslReferenceScope;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.NavigationGate;

final class NavigationJob {
    @FunctionalInterface interface Search {
        Map<String,Object> run(Set<IProject> projects, int limit, IProgressMonitor monitor) throws Exception;
    }
    private NavigationJob() { }
    static Map<String,Object> run(String name, IProject project, Map<String,Object> args, Search action) throws ToolException {
        Object scope = args.getOrDefault("scope", "dependents");
        if (!List.of("project", "dependents").contains(scope)) throw new ToolException("scope: project | dependents");
        int limit = Math.min(1000, Paging.integer(args, "limit", 100, 1));
        var wait = JobAnswers.waitArg(args.get("waitSeconds"), 3);
        var job = McpJobs.get().start(name, project.getName(), Duration.ofSeconds(35), ctx -> {
            var result = NavigationGate.run(project, name, () -> {
                var projects = "project".equals(scope) ? Set.of(project) : BslReferenceScope.projects(project);
                for (var other : projects) {
                    if (!other.equals(project) && !NavigationGate.ready(other)) return NavigationGate.partial("dependentIndexNotReady");
                }
                var worker = Thread.currentThread();
                long end = System.nanoTime() + Duration.ofSeconds(24).toNanos();
                var monitor = new org.eclipse.core.runtime.ProgressMonitorWrapper(ctx.monitor()) {
                    @Override public boolean isCanceled() {
                        return super.isCanceled() || worker.isInterrupted() || System.nanoTime() - end >= 0;
                    }
                };
                try {
                    return action.run(projects, limit, monitor);
                } catch (org.eclipse.core.runtime.OperationCanceledException stopped) {
                    return NavigationGate.partial("timeout");
                }
            });
            result.forEach(ctx::put);
        }, null);
        return JobAnswers.answer(new McpJobs.Launch(job, false),
            Map.of("project", project.getName(), "complete", false, "countIsLowerBound", true), wait);
    }
}
