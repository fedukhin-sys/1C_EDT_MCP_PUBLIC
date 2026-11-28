package ru.fedukhin.edt.mcp.tools.testrun;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseGuard;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.CreateInfobaseTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.RuntimeCli;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunResult;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunnerInstaller;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunnerLauncher;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunExecution;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestExtensionMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestSelectorEncoder;

public class RunTestMethodTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private static final int MIN_TIMEOUT_SECONDS = 30;

    @Inject private InfobaseJobs jobs;
    @Inject private TestExtensionMode extensionMode;
    private final TestRunnerLauncher launcher;
    private final InfobaseRegistry infobaseRegistry;
    private final RuntimeCli runtimeCli;
    private final TestRunnerInstaller.ModuleScaffolder scaffolder;

    private final com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc;

    private final IV8ProjectManager projects;

    @Inject
    public RunTestMethodTool(TestRunnerLauncher launcher, InfobaseRegistry infobaseRegistry,
                              RuntimeCli runtimeCli, TestRunnerInstaller.ModuleScaffolder scaffolder,
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc, IV8ProjectManager projects) {
        this.launcher = launcher;
        this.infobaseRegistry = infobaseRegistry;
        this.runtimeCli = runtimeCli;
        this.scaffolder = scaffolder;
        this.assoc = assoc;
        this.projects = projects;
    }

    public RunTestMethodTool(TestRunnerLauncher launcher, InfobaseRegistry infobaseRegistry,
                              RuntimeCli runtimeCli, TestRunnerInstaller.ModuleScaffolder scaffolder,
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc) {
        this(launcher, infobaseRegistry, runtimeCli, scaffolder, assoc, null);
    }

    /** Старый seam: без менеджера ассоциаций сверка даёт предупреждение, но не отказ. */
    public RunTestMethodTool(TestRunnerLauncher launcher, InfobaseRegistry infobaseRegistry,
                              RuntimeCli runtimeCli, TestRunnerInstaller.ModuleScaffolder scaffolder) {
        this(launcher, infobaseRegistry, runtimeCli, scaffolder, null, null);
    }

    @Override public String name() { return "run_test_method"; }
    @Override public String description() {
        return "Run a single xUnit test method against a deployed infobase. "
             + "Requires install_test_runner. launchConfiguration uses the EDT profile account. "
             + "Otherwise supply user/password or use OS authentication. "
             + "Modules named «…Клиент» run on the client (async tests: throw «EDT_MCP_ASYNC» and "
             + "finish with <client runner>.ЗавершитьКлиентскийТест). "
             + RunTestsTool.RUN_BEHAVIOUR;
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> proj = new LinkedHashMap<>(); proj.put("type", "string");
        Map<String, Object> ib = new LinkedHashMap<>(); ib.put("type", "string");
        Map<String, Object> mod = new LinkedHashMap<>(); mod.put("type", "string");
        Map<String, Object> mtd = new LinkedHashMap<>(); mtd.put("type", "string");
        Map<String, Object> user = new LinkedHashMap<>(); user.put("type", "string");
        Map<String, Object> password = new LinkedHashMap<>(); password.put("type", "string");
        Map<String, Object> timeout = new LinkedHashMap<>();
        timeout.put("type", "integer"); timeout.put("minimum", MIN_TIMEOUT_SECONDS); timeout.put("maximum", TestRunnerLauncher.MAX_BACKGROUND_SECONDS);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", ToolProperty.described(proj, "EDT workspace project name"));
        properties.put("infobase", ToolProperty.described(ib, "Name of the infobase registered in EDT"));
        properties.put("moduleFqn", ToolProperty.described(mod, "Fully qualified test module name"));
        properties.put("methodName", ToolProperty.described(mtd, "BSL method name"));
        properties.put("user", ToolProperty.described(user, "1C infobase user"));
        properties.put("password", ToolProperty.described(password, "Password for the infobase user"));
        properties.put("timeoutSeconds", ToolProperty.described(timeout, "Overall operation timeout in seconds"));
        properties.put("background", Map.of("type", "boolean", "description", "Start the operation as a background job"));
        properties.put("launchConfiguration", ToolProperty.described(Map.of("type", "string", "minLength", 1),
            "Name of the EDT launch profile"));
        Map<String, Object> allowForeign = new LinkedHashMap<>();
        allowForeign.put("type", "boolean");
        allowForeign.put("description", "Allow running against an infobase the project is not associated with");
        properties.put("allowForeignInfobase", allowForeign);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project", "infobase", "moduleFqn", "methodName"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String projectName = CreateInfobaseTool.stringArg(args, "project");
        String infobaseName = CreateInfobaseTool.stringArg(args, "infobase");
        String moduleFqn = CreateInfobaseTool.stringArg(args, "moduleFqn");
        String methodName = CreateInfobaseTool.stringArg(args, "methodName");
        String user = (args != null && args.get("user") instanceof String us) ? us : null;
        String password = (args != null && args.get("password") instanceof String ps) ? ps : null;
        String profile = TestRunExecution.profileName(args.get("launchConfiguration"), user, password);
        boolean background = Boolean.TRUE.equals(args.get("background"));
        int timeoutSeconds = TestRunExecution.timeout(args.get("timeoutSeconds"), background);

        IProject iproject = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (!iproject.exists() || !iproject.isOpen()) {
            throw new ToolException("project '" + projectName + "' not open");
        }
        String runner = RunTestsTool.requireRunnerInstalled(scaffolder, iproject, projectName);
        InfobaseReference ref = infobaseRegistry.unique(infobaseName);
        String exe = profile == null ? runtimeCli.resolveExecutableForInfobase(ref) : null;
        if (profile == null && exe == null) {
            throw new ToolException("1cv8 executable not found for infobase '" + infobaseName + "'");
        }

        // Прогон тестов пишет документы в базу: уехать не в ту так же разрушительно,
        // как задеплоить не туда. Сверяем с ассоциацией проекта.
        Object af = args == null ? null : args.get("allowForeignInfobase");
        boolean allowForeign = af instanceof Boolean ? (Boolean) af : false;
        InfobaseGuard.checkWrite(iproject, infobaseName, ref, assoc, projects,
            allowForeign, BranchContext.platform());

        Path resultFile = TestRunnerLauncher.allocateResultFile();
        String selector = TestSelectorEncoder.encodeMethod(moduleFqn, methodName, resultFile.toString(), runner);
        // .asConnectionString() даёт формат File="..." / Srvr="...";Ref="...";
        // .toString() даёт Java-дефолт (FileConnectionStringImpl@HASH) — мусор для cmdline.
        // Замок по базе — см. комментарий в RunTestsTool: параллельные прогоны по
        // одной ИБ портят друг другу данные, а результаты при этом не конфликтуют.
        return TestRunExecution.start(name(), "project=" + projectName + " method=" + methodName, ref, resultFile,
            timeoutSeconds, background, jobs, monitor -> {
                var binding = InfobaseGuard.checkWrite(iproject, infobaseName, ref, assoc, projects,
                    allowForeign, BranchContext.platform());
                TestRunResult res = TestRunExecution.runClient(launcher, ref, exe,
                    selector, timeoutSeconds, user, password, monitor, profile, binding.owner(),
                    () -> extensionMode.confirmedSafe(iproject, ref, monitor));
                Map<String, Object> out = RunTestsTool.toMap(res);
                out.put("associationProject", binding.owner());
                binding.warning().ifPresent(w -> RunTestsTool.addWarning(out, w));
                return out;
            });
    }



    /** Assert-сообщения xUnit формируются в 1С и содержат реальные значения базы. */
    @Override public boolean returnsInfobaseData() { return true; }

    /** База — объявленный аргумент, по которому и идёт прогон: подложить чужую нельзя. */
    @Override public String privacyInfobaseKey(Map<String, Object> args) {
        return args != null && args.get("infobase") instanceof String s && !s.isBlank() ? s : null;
    }
}
