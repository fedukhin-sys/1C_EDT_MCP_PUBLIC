package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseGuard;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.core.jobs.StepStatus;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ExtensionApplyCheck;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployOutcome;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployPrecheck;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DataLossPlan;
import ru.fedukhin.edt.mcp.tools.infobase.internal.FullLoadFallback;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseDeployer;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseHolders;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.McpConflictQuestions;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncStateVerifier;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

public class DeployProjectTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private static final int DEFAULT_TIMEOUT_SECONDS = 600;
    private static final int MIN_TIMEOUT_SECONDS = 30;
    private static final int MAX_TIMEOUT_SECONDS = 3600;
    private static final String APPLIED = "applied";
    private static final String REASON = "reason";

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final InfobaseRegistry registry;
    private final InfobaseDeployer deployer;
    private final com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc;
    /** Проект точно расширение: только ему полная загрузка разрешена без allowFullLoad (неопределённость — отказ). */
    private final Predicate<IProject> isExtensionProject;
    /** Сверка снимка синхронизации после обновления; справочная. */
    private final BiFunction<IProject, InfobaseReference, SyncStateVerifier.Result> verifier;
    private final InfobaseJobs jobs;
    /** {@code null} — шов тестов без предпроверки. */
    private final DeployPrecheck precheck;
    /** Процессы платформы, которые могут держать базу. */
    private final Function<InfobaseReference, List<Map<String, Object>>> holders;
    private final FullLoadFallback fallback;
    @FunctionalInterface
    private interface ExtensionSetup {
        Map<String, Object> apply(JobContext ctx, IProject project, InfobaseReference ref) throws Exception;
    }
    private ExtensionSetup extensionSetup;
    private ExtensionApplyCheck applyCheck;
    private IV8ProjectManager projects;

    @Inject
    public DeployProjectTool(InfobaseRegistry registry, InfobaseDeployer deployer,
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc,
            IV8ProjectManager projects, SyncStateVerifier verifier, InfobaseJobs jobs, DeployPrecheck precheck,
            FullLoadFallback fallback, ThickClientOps operations, ExtensionApplyCheck applyCheck) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), registry, deployer, assoc,
            p -> projects.getProject(p) instanceof IExtensionProject, verifier::verify, jobs, precheck,
            InfobaseHolders::scan, fallback);
        this.projects = projects;
        this.applyCheck = applyCheck;
        extensionSetup = (ctx, project, ref) -> {
            var target = projects.getProject(project);
            if (target == null) throw new ToolException("После деплоя EDT не определила тип проекта " + project.getName());
            if (!(target instanceof IExtensionProject extension)) return Map.of();
            String name = InfobaseTargets.extensionName(extension);
            if (name == null || name.isBlank()) throw new ToolException("EDT не определила имя расширения");
            ctx.step("extension-protections", () -> {
                operations.clearExtensionProtections(project, ref, name, ctx.monitor());
                return null;
            });
            return Map.of("extension", name, "safeMode", false, "unsafeActionProtection", false);
        };
    }

    /** Шов тестов: без менеджера ассоциаций сверка даёт предупреждение, но не отказ; тип проекта неизвестен. */
    public DeployProjectTool(Supplier<IWorkspaceRoot> rootSupplier,
                             InfobaseRegistry registry, InfobaseDeployer deployer, InfobaseJobs jobs) {
        this(rootSupplier, registry, deployer, null, p -> false, (p, ref) -> null, jobs);
    }

    /** Шов тестов: без предпроверки, держателей и настройки отката. */
    public DeployProjectTool(Supplier<IWorkspaceRoot> rootSupplier,
                             InfobaseRegistry registry, InfobaseDeployer deployer,
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc,
            Predicate<IProject> isExtensionProject,
            BiFunction<IProject, InfobaseReference, String> equalityState, InfobaseJobs jobs) {
        this(rootSupplier, registry, deployer, assoc, isExtensionProject, jobs,
            (p, ref) -> SyncStateVerifier.Result.unknown(equalityState.apply(p, ref)));
    }

    private DeployProjectTool(Supplier<IWorkspaceRoot> rootSupplier,
                              InfobaseRegistry registry, InfobaseDeployer deployer,
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc,
            Predicate<IProject> isExtensionProject, InfobaseJobs jobs,
            BiFunction<IProject, InfobaseReference, SyncStateVerifier.Result> verifier) {
        this(rootSupplier, registry, deployer, assoc, isExtensionProject, verifier, jobs, null, ref -> List.of(),
            FullLoadFallback.none());
    }

    public DeployProjectTool(Supplier<IWorkspaceRoot> rootSupplier,
                             InfobaseRegistry registry, InfobaseDeployer deployer,
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc,
            Predicate<IProject> isExtensionProject,
            BiFunction<IProject, InfobaseReference, SyncStateVerifier.Result> verifier, InfobaseJobs jobs,
            DeployPrecheck precheck, Function<InfobaseReference, List<Map<String, Object>>> holders,
            FullLoadFallback fallback) {
        this.rootSupplier = rootSupplier;
        this.registry = registry;
        this.deployer = deployer;
        this.assoc = assoc;
        this.isExtensionProject = isExtensionProject;
        this.verifier = verifier;
        this.jobs = jobs;
        this.precheck = precheck;
        this.holders = holders;
        this.fallback = fallback;
    }

    @Override public String name() { return "deploy_project"; }
    @Override public String description() {
        return "Deploy project to infobase after EDT sync checks. Returns result or jobId after waitSeconds "
            + "(get_job_status, cancel_job). Identical calls attach. Busy base: 10 s timeout, see get_infobase_lock. "
            + "Checks extension compile blockers and dangling .mdo refs. Full configuration loads require allowFullLoad. "
            + "Clears and verifies both extension protections. Returns applied, reason, holders, syncState.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> proj = new LinkedHashMap<>(); proj.put("type", "string");
        Map<String, Object> ib = new LinkedHashMap<>(); ib.put("type", "string");
        Map<String, Object> force = new LinkedHashMap<>();
        force.put("type", "boolean");
        force.put("description", "Устарел, игнорируется. Полная загрузка: mode=full");
        Map<String, Object> mode = new LinkedHashMap<>();
        mode.put("type", "string");
        mode.put("enum", List.of("incremental", "full"));
        mode.put("default", "incremental");
        mode.put("description", "incremental by default. Full load of the configuration requires allowFullLoad.");
        Map<String, Object> allowFull = new LinkedHashMap<>();
        allowFull.put("type", "boolean");
        allowFull.put("description", "Разрешить mode=full для проекта основной конфигурации (по умолчанию false)");
        Map<String, Object> timeout = new LinkedHashMap<>();
        timeout.put("type", "integer");
        timeout.put("minimum", MIN_TIMEOUT_SECONDS);
        timeout.put("maximum", MAX_TIMEOUT_SECONDS);
        timeout.put("description", "Job time limit, seconds (default 600)");
        Map<String, Object> allowForeign = new LinkedHashMap<>();
        allowForeign.put("type", "boolean");
        allowForeign.put("description", "Allow deploying to an infobase the project is not associated with");
        Map<String, Object> skip = new LinkedHashMap<>();
        skip.put("type", "boolean");
        skip.put("description", "Deploy despite precheck findings; allowFullLoad is still required");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", ToolProperty.described(proj, "EDT workspace project name"));
        properties.put("infobase", ToolProperty.described(ib, "Name of the infobase registered in EDT"));
        properties.put("force", force);
        properties.put("mode", mode);
        properties.put("allowFullLoad", allowFull);
        properties.put("acceptDataLoss", Map.of("type","boolean","description","Accept removal of stored objects or fields for this deployment only"));
        properties.put("timeoutSeconds", timeout);
        properties.put("waitSeconds", JobAnswers.waitProperty());
        properties.put("verifyApply", Map.of("type", "boolean", "description",
            "Check extension applicability and event-log errors after deployment."));
        properties.put("allowForeignInfobase", allowForeign);
        properties.put("skipPrecheck", skip);
        properties.put("onExclusiveConflict", Map.of("type", "string", "enum", List.of("fail", "retry", "dynamic", "ask"),
            "default", "fail", "description", "Policy for an exclusive-access conflict during this deploy"));
        properties.put("waitIfBusySeconds", Map.of("type", "integer", "minimum", 0, "maximum", 240,
            "default", DeployPrecheck.DEFAULT_BUSY_WAIT_SECONDS, "description", "Wait for EDT synchronization on this infobase before deployment"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project", "infobase"));
        schema.put("additionalProperties", false);
        return schema;
    }

    /**
     * Отказ деплоя несёт корень цепочки и {@code getIssues} платформы: реструктуризация с уникальным индексом
     * выносит значения базы ({@code DETAIL: Key (...)=(<значения>)}).
     */
    @Override public boolean returnsInfobaseData() { return true; }

    /** База — объявленный аргумент, в который и идёт деплой: подложить чужую нельзя. */
    @Override public String privacyInfobaseKey(Map<String, Object> args) {
        return args != null && args.get("infobase") instanceof String s && !s.isBlank() ? s : null;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        long callStart = System.nanoTime();
        String projectName = CreateInfobaseTool.stringArg(args, "project");
        String infobaseName = CreateInfobaseTool.stringArg(args, "infobase");
        Object f = args == null ? null : args.get("force");
        boolean force = f instanceof Boolean ? (Boolean) f : false;
        DeployMode mode = DeployMode.parse(args == null ? null : args.get("mode"));
        Object afl = args == null ? null : args.get("allowFullLoad");
        boolean allowFullLoad = afl instanceof Boolean ? (Boolean) afl : false;
        int timeoutSeconds = parseTimeout(args);
        var conflict = McpConflictQuestions.Policy.parse(args.get("onExclusiveConflict"));
        int busyWait = parseBusyWait(args.get("waitIfBusySeconds"));

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not open");
        }
        InfobaseReference ref = registry.unique(infobaseName);

        if (mode == DeployMode.FULL && !allowFullLoad && !isExtensionProject.test(project)) {
            throw new ToolException("mode=full заменяет конфигурацию в базе целиком, а проект '" + projectName
                + "' не определён как расширение. Если это намеренно (и база тестовая), "
                + "повторите с allowFullLoad: true");
        }

        // Список баз общий на пользователя, а цель резолвится по имени: без сверки
        // с ассоциацией одна опечатка уводит расширение в чужую базу без ошибок.
        Object af = args == null ? null : args.get("allowForeignInfobase");
        boolean allowForeign = af instanceof Boolean ? (Boolean) af : false;
        InfobaseGuard.Binding binding = InfobaseGuard.checkWrite(project, infobaseName, ref, assoc, projects,
            allowForeign, BranchContext.platform());
        var guardWarning = binding.warning();

        java.time.Duration wait = JobAnswers.waitArg(args.get("waitSeconds"));
        Object sp = args.get("skipPrecheck");
        boolean skipPrecheck = sp instanceof Boolean ? (Boolean) sp : false;

        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("project", projectName);
        echo.put("infobase", infobaseName);
        echo.put("associationProject", binding.owner());
        echo.put("mode", mode.wire());
        guardWarning.ifPresent(w -> echo.put("warning", w));

        // Предпроверка до замка, только при настоящем запуске: подключение к живому заданию её не повторяет.
        AtomicReference<DeployPrecheck.Report> report = new AtomicReference<>();
        AtomicReference<DataLossPlan.Check> lossPlan = new AtomicReference<>();
        boolean acceptDataLoss = Boolean.TRUE.equals(args.get("acceptDataLoss"));
        DeployPrecheck.DeployOptions options = new DeployPrecheck.DeployOptions(mode, allowFullLoad, skipPrecheck);
        InfobaseJobs.BeforeLock beforeLock = precheck == null ? null : () -> {
            DeployPrecheck.Report r = precheck.run(project, ref, options);
            if (r.refused()) throw new ToolException(r.refusal());
            report.set(r);
            var check = precheck.dataLossFor(InfobaseDeployer.projectsToUpdate(project, projects), ref);
            if (check.refused(acceptDataLoss)) throw new LossRefusal(check);
            lossPlan.set(check);
        };

        // Замок по базе: две инстанции EDT, деплоящие в одну ИБ, идут в 1cv8 одновременно и получают тихий no-op
        // вместо обновления конфигурации. Его держит задание до своего конца, а не вызов: ответ с jobId замок не снимает.
        // В subject — всё, что меняет саму операцию: лимит времени и ожидание ответа её не меняют (InfobaseJobs.startAndWait).
        // allowFullLoad меняет: без него у конфигурации выключен откат в полную загрузку.
        boolean verifyApply = Boolean.TRUE.equals(args.get("verifyApply"));
        String subject = "project=" + projectName + " mode=" + mode.wire() + (allowFullLoad ? " allowFullLoad" : "")
            + (skipPrecheck ? " skipPrecheck" : "") + (allowForeign ? " allowForeignInfobase" : "")
            + (acceptDataLoss ? " acceptDataLoss" : "") + (verifyApply ? " verifyApply" : "") + " conflict=" + conflict + " busyWait=" + busyWait + " ws=" + workspaceLeaf();
        boolean keepFallback = allowFullLoad || isExtensionProject.test(project);
        try {
            Map<String, Object> out = jobs.startAndWait(name(), "деплой " + projectName + " в базу " + infobaseName, ref,
                subject, java.time.Duration.ofSeconds(timeoutSeconds), beforeLock,
                ctx -> runDeploy(ctx, project, ref, projectName, infobaseName, mode, force, allowForeign, keepFallback,
                    guardWarning.orElse(null), report.get(), options, lossPlan.get(), acceptDataLoss, verifyApply, busyWait, conflict),
                echo, wait, callStart);
            return attachedHonest(out);
        } catch (LossRefusal refusal) {
            var out = new LinkedHashMap<>(echo);
            out.putAll(refusal.check.fields());
            out.put("nothingStarted",true);
            out.put("deployed",false);
            out.put("reason",refusal.getMessage());
            return out;
        }
    }

    private static final class LossRefusal extends ToolException {
        private static final long serialVersionUID = 1L;
        final DataLossPlan.Check check;
        LossRefusal(DataLossPlan.Check check) {
            super("Снимок содержит удаляемые объекты или части. Проверьте dataLoss перед передачей acceptDataLoss=true.");
            this.check = check;
        }
    }

    /**
     * Подключённый вызов не запускал деплой: {@code applied} чужого задания не значит, что дошла свежая правка. Итог
     * того задания виден под своими именами и в {@code get_job_status}.
     */
    private static Map<String, Object> attachedHonest(Map<String, Object> out) {
        if (!Boolean.TRUE.equals(out.get("attachedToRunningJob")) || !out.containsKey(APPLIED)) return out;
        out.put("attachedJobApplied", out.get(APPLIED));
        out.put(APPLIED, DeployOutcome.unknown().applied().wire());
        Object reason = out.remove(REASON);
        if (reason != null) out.put("attachedJobReason", reason);
        out.merge("warning", "applied is unknown for this call: attachedJobApplied is the result of the job it "
            + "attached to, which may not include your latest edit", (a, b) -> a + " | " + b);
        return out;
    }

    /** Тело задания: итог лежит в результате задания, и {@code get_job_status} видит то же, что синхронный ответ. */
    private void runDeploy(JobContext ctx, IProject project, InfobaseReference ref, String projectName,
                           String infobaseName, DeployMode mode, boolean force, boolean allowForeign,
                           boolean keepFallback, String guardWarning, DeployPrecheck.Report report,
                           DeployPrecheck.DeployOptions options, DataLossPlan.Check initialLoss, boolean acceptDataLoss,
                           boolean verifyApply, int busyWait, McpConflictQuestions.Policy conflict) throws Exception {
        ctx.put("project", projectName);
        ctx.put("infobase", infobaseName);
        ctx.put("mode", mode.wire());
        if (report != null) ctx.put("precheck", report.toMap());
        if (initialLoss != null) initialLoss.fields().forEach(ctx::put);
        // Между сверкой в вызове и замком ассоциацию могли сменить: под замком она та, что будет при деплое.
        InfobaseGuard.Binding binding = InfobaseGuard.checkWrite(project, infobaseName, ref, assoc, projects,
            allowForeign, BranchContext.platform());
        ctx.put("associationProject", binding.owner());
        String boundWarning = binding.warning().orElse(null);
        if (precheck != null) {
            ctx.step("await-no-active-flow", () -> {
                String busy = precheck.awaitNoActiveFlow(ref, ctx.monitor(), busyWait);
                if (busy != null) throw new ToolException(busy + ". Деплой не начат. Проверьте list_jobs и answer_edt_dialog.");
                return null;
            });
        }
        var verificationStart = java.time.Instant.now();
        if (verifyApply && applyCheck != null && projects.getProject(project) instanceof IExtensionProject ext) {
            applyCheck.checkNames(ctx, ext, ref);
        }
        // Настройка EDT иначе молча перевела бы сбой дельты на замке поддержки в полную загрузку (dep.A1).
        if (!keepFallback) ctx.put("fullLoadFallback", "disabled");
        FullLoadFallback.Restore restore = keepFallback ? () -> { } : fallback.disable();
        // Режим считается ещё раз под замком, прямо перед обновлением: за время ожиданий UUID или снимок могли смениться.
        AtomicReference<DeployPrecheck.LoadMode> finalMode = new AtomicReference<>(report == null ? null : report.loadMode());
        InfobaseDeployer.BeforeUpdate lastCheck = precheck == null ? null : loaded -> {
            DeployPrecheck.LoadCheck load = precheck.recheckLoadMode(project, ref, options);
            if (load.refusal() != null) {
                // К этому моменту деплоер уже подключил базу: иначе клиент решил бы, что шагов не было вовсе.
                throw new ToolException(load.refusal() + " Обновление не выполнено; база осталась подключённой к проекту в EDT");
            }
            var latest = precheck.dataLossFor(loaded, ref);
            boolean additionalLoss = initialLoss != null && !new java.util.HashSet<>(initialLoss.losses()).containsAll(latest.losses());
            if (latest.refused(acceptDataLoss) || additionalLoss) {
                latest.fields().forEach(ctx::put);
                ctx.put("deployed",false);
                throw new ToolException("После получения замка изменился план потери данных. Обновление базы не выполнено.");
            }
            latest.fields().forEach(ctx::put);
            finalMode.set(load.mode());
        };
        InfobaseDeployer.DeployResult res;
        try {
            res = ctx.step("deploy", () -> {
                try (var questions = McpConflictQuestions.enter(ctx, conflict)) {
                    return lastCheck == null ? deployer.deploy(project, ref, mode, ctx.monitor())
                        : deployer.deploy(project, ref, mode, ctx.monitor(), lastCheck);
                } catch (ToolException | OperationCanceledException e) {
                    throw e;
                } catch (RuntimeException | LinkageError e) {
                    throw InfobaseDeployer.deployFailure(null, e);
                }
            });
        } finally {
            restore.run();
        }
        ctx.put("deployed", res.ok());
        ctx.put("durationMs", res.durationMs());
        ctx.put("updateMs", res.updateMs());
        List<String> changed = changedResources(report, res);
        ctx.put("changedResources", changed);
        ctx.put("relatedProjects", res.relatedProjects());
        Map<String, Object> out = new LinkedHashMap<>();

        List<Map<String, Object>> holding = holdersOf(ref, out);
        DeployOutcome outcome = outcome(res, mode, finalMode.get(), changed, holding, out);
        ctx.put(APPLIED, outcome.applied().wire());
        if (outcome.reason() != null) ctx.put(REASON, outcome.reason());
        ctx.put("holders", holding == null ? List.of() : holding);
        SyncStateVerifier.Result state = stateAfterUpdate(project, ref);
        if (state != null) {
            ctx.put("syncState", state.toMap());
            if (state.warning() != null) out.merge("warning", state.warning(), (a, b) -> a + " | " + b);
        }

        if (force) {
            out.merge("warning", "параметр force игнорируется и ни на что не влияет; для полной загрузки "
                + "(reloadInfobase) используйте mode=full", (a, b) -> a + " | " + b);
        }
        for (String w : res.warnings()) {
            out.merge("warning", w, (a, b) -> a + " | " + b);
        }
        if (guardWarning != null) out.merge("warning", guardWarning, (a, b) -> a + " | " + b);
        if (boundWarning != null && !boundWarning.equals(guardWarning)) {
            out.merge("warning", boundWarning, (a, b) -> a + " | " + b);
        }
        if (!res.ok()) {
            String notApplied = "обновление не выполнено: платформа отменила его (deployed=false)";
            ctx.record("deploy-result", StepStatus.WARNING, notApplied);
            out.merge("warning", notApplied, (a, b) -> a + " | " + b);
        }
        // Проверяется последним, ближе всего к итогу задания. Реестр теперь доведёт его до CANCELLED или FAILED, но база
        // уже обновлена: это обязаны сказать и предупреждение, и текст ошибки, иначе повторный деплой делают вслепую.
        // applied=false значит, что обновлять было нечего или снимок не изменился: «база обновлена» тут было бы неправдой.
        boolean appliedDespiteStop = res.ok() && ctx.monitor().isCanceled()
            && outcome.applied() != DeployOutcome.Applied.FALSE && !DeployOutcome.UNVERIFIED.equals(outcome.reason());
        String applied = "база обновлена (deployed=true): отмена или лимит времени пришли, когда обновление уже "
            + "выполнилось, и назад оно не откатывается";
        if (appliedDespiteStop) {
            ctx.record("deploy-result", StepStatus.WARNING, applied);
            out.merge("warning", applied, (a, b) -> a + " | " + b);
            ctx.put(JobAnswers.APPLIED_DESPITE_STOP, true);
        }
        if (out.containsKey("warning")) ctx.put("warning", out.get("warning"));
        if (appliedDespiteStop) throw new OperationCanceledException(applied);
        // Платформа не применила обновление (ok=false) в момент отмены или лимита, в том числе при возврате зависшего
        // тела: итог должен быть по лимиту или отмене, а не SUCCEEDED с предупреждением.
        if (!res.ok() && ctx.monitor().isCanceled()) {
            throw new OperationCanceledException("обновление не выполнено: платформа прервала его по отмене или лимиту "
                + "времени (deployed=false), база не обновлена");
        }
        if (extensionSetup != null && res.ok() && !DeployOutcome.NOT_APPLIED.equals(outcome.reason())
                && !ctx.monitor().isCanceled()) {
            var direct = extensionSetup.apply(ctx, project, ref);
            if (!direct.isEmpty()) {
                ctx.put("extensionProtections", direct);
                if (verifyApply) ctx.put("applyVerification",
                    applyCheck.verify(ctx, project, ref, (String) direct.get("extension")));
            }
            List<Map<String, Object>> dependent = new java.util.ArrayList<>();
            for (IProject updated : res.updatedExtensions()) {
                var settings = extensionSetup.apply(ctx, updated, ref);
                if (settings.isEmpty()) throw new ToolException("EDT не подтвердила тип расширения " + updated.getName());
                if (verifyApply) {
                    settings = new LinkedHashMap<>(settings);
                    settings.put("applyVerification",
                        applyCheck.verify(ctx, updated, ref, (String) settings.get("extension")));
                }
                dependent.add(settings);
                ctx.put("updatedExtensionProtections", List.copyOf(dependent));
            }
            if (verifyApply && (!direct.isEmpty() || !dependent.isEmpty())) {
                applyCheck.checkLog(ctx, ref, verificationStart).forEach(ctx::put);
            }
        }
    }

    /** Что увидел рефреш предпроверки и рефреш задания: первый уже забрал изменения, второй их не покажет. */
    private static List<String> changedResources(DeployPrecheck.Report report, InfobaseDeployer.DeployResult res) {
        if (report == null || report.changedResources().isEmpty()) return res.changedResources();
        java.util.Set<String> all = new java.util.LinkedHashSet<>(report.changedResources());
        all.addAll(res.changedResources());
        List<String> out = new java.util.ArrayList<>(all);
        return out.size() <= InfobaseDeployer.MAX_CHANGED_RESOURCES ? out
            : new java.util.ArrayList<>(out.subList(0, InfobaseDeployer.MAX_CHANGED_RESOURCES));
    }

    /**
     * Итог по {@code isProjectDirty} до и после. «Было чисто» не значит {@code noChanges} при полной загрузке (она заливает
     * и чистый проект) и если рефреш нашёл правки. {@code true} снижается до {@code unknown} при живых держателях базы:
     * снимок мог обновиться, а клиент работает на прежней конфигурации (открытый вопрос dep.A2). То же, если список
     * держателей получить не удалось ({@code holding == null}).
     */
    private static DeployOutcome outcome(InfobaseDeployer.DeployResult res, DeployMode mode,
                                         DeployPrecheck.LoadMode loadMode, List<String> changed,
                                         List<Map<String, Object>> holding, Map<String, Object> out) {
        boolean cleanNotProven = mode == DeployMode.FULL || loadMode == DeployPrecheck.LoadMode.FULL || !changed.isEmpty();
        Boolean before = cleanNotProven && Boolean.FALSE.equals(res.dirtyBefore()) ? null : res.dirtyBefore();
        DeployOutcome outcome = DeployOutcome.of(before, res.dirtyAfter(), res.ok(), res.recordedChanged());
        if (DeployOutcome.UNVERIFIED.equals(outcome.reason())) {
            out.merge("warning", "EDT sees no differences, but the sync snapshot could not be read, so whether anything "
                + "was loaded is unknown: run the new code or check event log _$InfoBase$_.DBConfigExtensionUpdate",
                (a, b) -> a + " | " + b);
        }
        if (outcome.applied() == DeployOutcome.Applied.TRUE && Boolean.TRUE.equals(res.dirtyAfter())) {
            out.merge("warning", "the update was recorded, but EDT still sees differences in the project or its "
                + "extensions: get_infobase_sync_state details=true shows which files", (a, b) -> a + " | " + b);
        }
        if (outcome.applied() == DeployOutcome.Applied.TRUE && (holding == null || !holding.isEmpty())) {
            if (holding != null) {
                out.merge("warning", "the sync snapshot is updated, but platform processes may hold the infobase "
                    + "(holders), so applied is unknown: run the new code or check event log "
                    + "_$InfoBase$_.DBConfigExtensionUpdate", (a, b) -> a + " | " + b);
            }
            return DeployOutcome.unknown();
        }
        if (DeployOutcome.NOT_APPLIED.equals(outcome.reason()) && res.ok()) {
            out.merge("warning", "EDT still sees differences between the project and the infobase after the update "
                + "(applied=false, reason=notApplied): check holders and get_infobase_sync_state details=true",
                (a, b) -> a + " | " + b);
        }
        return outcome;
    }

    /** @return {@code null} — список получить не удалось: это предупреждение, а {@code applied} не будет {@code true} */
    private List<Map<String, Object>> holdersOf(InfobaseReference ref, Map<String, Object> out) {
        try {
            return holders.apply(ref);
        } catch (RuntimeException | LinkageError e) {
            out.merge("warning", "holders of the infobase not listed, applied cannot be confirmed: "
                + McpJobs.describe(e), (a, b) -> a + " | " + b);
            return null;
        }
    }

    private SyncStateVerifier.Result stateAfterUpdate(IProject project, InfobaseReference ref) {
        try {
            return verifier.apply(project, ref);
        } catch (RuntimeException | LinkageError e) {
            return SyncStateVerifier.Result.unknown(null);   // сверка справочная: applied от неё не зависит
        }
    }

    /** Имя каталога рабочей области — чтобы в чужом отказе было видно, чья сессия держит базу. */
    private String workspaceLeaf() {
        org.eclipse.core.runtime.IPath loc = rootSupplier.get().getLocation();
        if (loc == null) return "(unknown)";
        String leaf = loc.lastSegment();
        return leaf == null ? loc.toString() : leaf;
    }

    private static int parseBusyWait(Object value) throws ToolException {
        if (value == null) return DeployPrecheck.DEFAULT_BUSY_WAIT_SECONDS;
        if (value instanceof Number n && n.intValue() >= 0 && n.intValue() <= 240 && n.doubleValue() == n.intValue()) {
            return n.intValue();
        }
        throw new ToolException("waitIfBusySeconds must be an integer in [0, 240]");
    }

    private static int parseTimeout(Map<String, Object> args) throws ToolException {
        Object t = (args == null) ? null : args.get("timeoutSeconds");
        if (t == null) return DEFAULT_TIMEOUT_SECONDS;
        int v;
        if (t instanceof Number n) v = n.intValue();
        else throw new ToolException("timeoutSeconds must be an integer");
        if (v < MIN_TIMEOUT_SECONDS || v > MAX_TIMEOUT_SECONDS) {
            throw new ToolException("timeoutSeconds must be in ["
                + MIN_TIMEOUT_SECONDS + ", " + MAX_TIMEOUT_SECONDS + "], got " + v);
        }
        return v;
    }
}
