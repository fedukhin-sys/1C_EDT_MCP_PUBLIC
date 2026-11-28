package ru.fedukhin.edt.mcp.tools.quality;

import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.Job;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.ProjectCheckProfiles;
import ru.fedukhin.edt.mcp.tools.quality.internal.QualityArgs;

public final class ProjectChecksTool implements IMcpTool {
    private final ICheckRepository repository;
    @Inject public ProjectChecksTool(ICheckRepository repository) { this.repository = repository; }
    @Override public boolean destructive() { return true; }
    @Override public String name() { return "project_checks"; }
    @Override public String description() { return "List effective project checks or change one check in the active EDT profile."; }
    @Override public Map<String,Object> inputSchema() {
        return Map.of("type","object","additionalProperties",false,"required",List.of("project"),"properties",Map.of(
                "project",Map.of("type","string","description","Open project"),
                "action",Map.of("type","string","enum",List.of("list","setEnabled","setSeverity"),"description","Default list"),
                "profile",Map.of("type","string","description","Expected active profile"),
                "checkId",Map.of("type","string","description","Check id or contributor|check id"),
                "enabled",Map.of("type","boolean","description","Requested state for setEnabled"),
                "severity",Map.of("type","string","enum",List.of("BLOCKER","CRITICAL","MAJOR","MINOR","TRIVIAL"),"description","Requested severity"),
                "confirmCritical",Map.of("type","boolean","description","Confirm disabling a critical integrity check"),
                "offset",Map.of("type","integer","minimum",0,"description","First row"),
                "limit",Map.of("type","integer","minimum",1,"maximum",500,"description","Page size")));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        var workspace = ResourcesPlugin.getWorkspace();
        String name = QualityArgs.stringArg(args,"project");
        if (!workspace.validateName(name,IResource.PROJECT).isOK()) throw new ToolException("Некорректное имя проекта");
        var project = workspace.getRoot().getProject(name);
        if (!project.isAccessible()) throw new ToolException("Проект закрыт или отсутствует");
        if ("list".equals(args.getOrDefault("action","list"))) return ProjectCheckProfiles.perform(repository,project,args);
        var manager = Job.getJobManager();
        manager.beginRule(project,null);
        try { return ProjectCheckProfiles.perform(repository,project,args); }
        finally { manager.endRule(project); }
    }
}
