package ru.fedukhin.edt.mcp.tools.client;

import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.IProcess;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchConfigService;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchPreflight;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseBusyGuard;
import ru.fedukhin.edt.mcp.tools.infobase.internal.UpdateStateRule;

/**
 * Запуск launch-конфигурации EDT (клиент 1С или отладчик) — тем же кодом, что кнопка
 * запуска в IDE: {@code ILaunchConfiguration.launch(mode)} → {@code RuntimeClientLaunchDelegate}.
 * Учётные данные, тип клиента и версия платформы берутся из самой конфигурации.
 */
public class RunLaunchConfigurationTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    /**
     * Сколько ждём после старта, прежде чем признать клиента запустившимся: 1cv8 при отказе
     * (неверные учётные данные, битая ИБ, нет прав) умирает за доли секунды с exit-кодом и без
     * stderr — без паузы инструмент рапортовал бы success на мёртвом процессе (паттерн run_client).
     */
    private static final long PROBE_MS = 1500L;

    private static final String ABANDONED_TEXT = "EDT отменила запуск (монитор отменён) без исключения - обычно"
        + " это сбой обновления базы перед стартом; клиент не стартовал";

    static final int DEFAULT_TIMEOUT_SECONDS = 300;
    static final int MIN_TIMEOUT_SECONDS = 30;
    static final int MAX_TIMEOUT_SECONDS = 3600;

    private final LaunchConfigService service;
    private final LaunchPreflight preflight;
    private final Supplier<McpJobs> jobs;
    private final long probeMs;

    @Inject
    public RunLaunchConfigurationTool(LaunchConfigService service, LaunchPreflight preflight) {
        this(service, preflight, McpJobs::get, PROBE_MS);
    }

    /** Test seam: probe без полутора секунд ожидания, реестр заданий подставной. */
    RunLaunchConfigurationTool(LaunchConfigService service, LaunchPreflight preflight, Supplier<McpJobs> jobs,
                               long probeMs) {
        this.service = service;
        this.preflight = preflight;
        this.jobs = jobs;
        this.probeMs = probeMs;
    }

    @Override public String name() { return "run_launch_configuration"; }

    @Override public String description() {
        return "Launch an EDT launch configuration (client or debug) like the IDE run/debug button. Names:"
            + " list_launch_configurations. Refused if it would load the project or extensions into the infobase"
            + " (or that is unknown) unless allowProjectSync=true; run_client never loads.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> name = new LinkedHashMap<>();
        name.put("type", "string");
        name.put("description", "exact name");
        Map<String, Object> mode = new LinkedHashMap<>();
        mode.put("type", "string");
        mode.put("enum", List.of("run", "debug"));
        mode.put("description", "launch mode, default 'run'");
        Map<String, Object> timeout = new LinkedHashMap<>();
        timeout.put("type", "integer");
        timeout.put("minimum", MIN_TIMEOUT_SECONDS);
        timeout.put("maximum", MAX_TIMEOUT_SECONDS);
        timeout.put("description", "seconds to wait, default " + DEFAULT_TIMEOUT_SECONDS);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", name);
        properties.put("mode", mode);
        properties.put("timeoutSeconds", timeout);
        var wait = JobAnswers.waitProperty();
        wait.remove("default");
        wait.put("description", "Defaults to min(timeoutSeconds, 240). Zero returns a jobId immediately.");
        properties.put("waitSeconds", wait);
        Map<String, Object> allowSync = new LinkedHashMap<>();
        allowSync.put("type", "boolean");
        allowSync.put("description", "Permit EDT to update the infobase during launch (default false)");
        properties.put("allowProjectSync", allowSync);
        properties.put("allowBusyInfobase", RunClientTool.allowBusySchema());
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("name"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        String name = RunClientTool.stringArg(args, "name");
        String mode = (args == null) ? null : (String) args.get("mode");
        if (mode == null || mode.isEmpty()) {
            mode = "run";
        }
        if (!"run".equals(mode) && !"debug".equals(mode)) {
            throw new ToolException("mode must be 'run' or 'debug', got '" + mode + "'");
        }
        int timeoutSeconds = intArg(args, "timeoutSeconds", DEFAULT_TIMEOUT_SECONDS);
        if (timeoutSeconds < MIN_TIMEOUT_SECONDS || timeoutSeconds > MAX_TIMEOUT_SECONDS) {
            throw new ToolException("timeoutSeconds must be in [" + MIN_TIMEOUT_SECONDS + ", "
                + MAX_TIMEOUT_SECONDS + "], got " + timeoutSeconds);
        }

        boolean allowProjectSync = RunClientTool.boolArg(args, "allowProjectSync");
        boolean allowBusy = RunClientTool.boolArg(args, "allowBusyInfobase");

        ILaunchConfiguration configuration = service.findByName(name);
        String launchMode = mode;
        Duration wait = JobAnswers.waitArg(args.get("waitSeconds"), timeoutSeconds);
        String identity = name() + "|" + name + "|" + mode + "|" + allowProjectSync + "|" + allowBusy;
        McpJobs registry = jobs.get();
        var operation = registry.attachOrStart(identity, true, () -> registry.start(name(), name, null, ctx -> {
            ctx.step("launch-profile", () -> {
                var result = run(configuration, name, launchMode, allowProjectSync, allowBusy, ctx.monitor());
                result.forEach(ctx::put);
                if (Boolean.FALSE.equals(result.get("launched"))) {
                    throw new ToolException(String.valueOf(result.getOrDefault("warning", "Клиент не запущен")));
                }
                return null;
            });
        }, null));
        var answer = JobAnswers.answer(operation, Map.of("name", name, "mode", mode), wait,
            result -> Boolean.TRUE.equals(result.get("completed")));
        if (answer.containsKey("poll")) {
            answer.put("completed", false);
            answer.put("launched", null);
            answer.put("note", "Запуск ещё выполняется. Получите итог этого запуска через get_job_status.");
        }
        return answer;
    }

    /** Рабочая копия профиля EDT для одного тестового селектора. Исходный профиль сохраняет параметры. */
    public record TestProfile(ILaunchConfiguration configuration, String clientType, String user) {}

    /** Вызывается раннером под замком указанной ИБ. EDT не должна обновлять базу перед тестом. */
    public TestProfile prepareTest(String name, String project, java.util.UUID baseId, String selector)
            throws ToolException {
        var configuration = service.findByName(name);
        try {
            var copy = configuration.getWorkingCopy();
            var target = preflight.inspect(copy);
            if (baseId == null || target.infobase() == null || !baseId.equals(target.infobase().getUuid())
                    || project == null || !project.equals(target.projectName())) {
                throw new ToolException("Проект или база профиля '" + name + "' не совпадает с целью прогона");
            }
            if (target.webClient()) throw new ToolException("Для тестов требуется профиль клиента 1С с процессом EDT");
            checkProjectSync(target, name, false, new LinkedHashMap<>());
            copy.setAttribute(LaunchConfigService.ATTR_STARTUP_OPTION, selector);
            String type = copy.getAttribute(LaunchConfigService.ATTR_CLIENT_AUTO_SELECT, false) ? null
                : ListLaunchConfigurationsTool.mapClientType(copy.getAttribute(LaunchConfigService.ATTR_CLIENT_TYPE, ""));
            return new TestProfile(copy, type, service.diagnosticUser(copy, target.infobase()));
        } catch (org.eclipse.core.runtime.CoreException e) {
            throw new ToolException("Не удалось прочитать профиль EDT '" + name + "'", e);
        }
    }

    public LaunchConfigService.Attempt launchTest(TestProfile profile, org.eclipse.core.runtime.IProgressMonitor monitor)
            throws ToolException {
        return service.launch(profile.configuration(), "run", monitor);
    }

    private Map<String, Object> run(ILaunchConfiguration configuration, String name, String mode,
            boolean allowProjectSync, boolean allowBusy, org.eclipse.core.runtime.IProgressMonitor monitor) throws ToolException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("mode", mode);
        LaunchPreflight.Target target = preflight.inspect(configuration);
        if (target.infobase() != null) {
            String busy = InfobaseBusyGuard.check(target.infobase(), allowBusy, jobs);
            if (busy != null) {
                addWarning(out, busy);
            }
        } else {
            addWarning(out, "занятость базы не проверена: база конфигурации не определена");
        }
        checkProjectSync(target, name, allowProjectSync, out);
        LaunchConfigService.Attempt attempt = service.launch(configuration, mode, monitor);
        out.put("completed", true);
        ILaunch launch = attempt.launch();
        probeSleep();

        List<Map<String, Object>> processes = new ArrayList<>();
        boolean anyDead = false;
        int deadExit = 0;
        for (IProcess p : launch.getProcesses()) {
            Map<String, Object> proc = new LinkedHashMap<>();
            proc.put("label", p.getLabel());
            boolean terminated = p.isTerminated();
            proc.put("terminated", terminated);
            if (terminated) {
                anyDead = true;
                try {
                    deadExit = p.getExitValue();
                    proc.put("exitCode", deadExit);
                } catch (DebugException e) {
                    proc.put("exitCode", null);
                }
            }
            processes.add(proc);
        }
        out.put("processes", processes);
        int targets = launch.getDebugTargets().length;
        out.put("debugTargets", targets);
        boolean nothingStarted = processes.isEmpty() && targets == 0;
        // Веб-клиент: процесса 1С нет по построению, EDT сама снимает такой launch - это не брошенный запуск.
        boolean abandoned = attempt.monitorCanceled() || (nothingStarted && !target.webClient());
        if (abandoned) {
            out.put("abandoned", true);
            addWarning(out, attempt.monitorCanceled() ? ABANDONED_TEXT
                : "launch() вернулся без процессов и без целей отладки: клиент не стартовал (EDT прервала запуск,"
                    + " например при сбое обновления базы, и не бросила исключение)");
            out.put("launched", Boolean.FALSE);
        } else if (anyDead) {
            out.put("launched", Boolean.FALSE);
        } else if (nothingStarted) {
            out.put("launched", null);
            out.put("note", "веб-клиент: процесса 1С у такого запуска нет, открыт ли браузер - проверьте по окну");
        } else {
            out.put("launched", Boolean.TRUE);
        }
        if (anyDead) {
            addWarning(out, "a launched process terminated with exit code " + deadExit
                + " within " + probeMs + " ms — the 1С client did NOT start. 1cv8 reports"
                + " startup failures (authentication refused, infobase locked or damaged,"
                + " missing rights) via exit code only, without stderr.");
        }
        return out;
    }

    /**
     * EDT при запуске по конфигурации молча заливает проект и его расширения в базу, если приложение не
     * {@code UPDATED}. Отказ — пока не передан {@code allowProjectSync}; состояние не определилось
     * ({@code stateUnknown}) — тоже отказ (fail-closed): неизвестность нельзя выдавать за чистый проект.
     */
    private void checkProjectSync(LaunchPreflight.Target target, String name, boolean allowProjectSync,
                                  Map<String, Object> out) throws ToolException {
        if (target.updateState() == null) {
            if (!allowProjectSync) {
                throw new ToolException.ConfirmationRequired("запуск '" + name + "': неизвестно, зальёт ли он проект в базу"
                    + inBase(target) + " (" + target.updateError() + "); EDT при запуске по конфигурации обновляет"
                    + " базу без вопросов (проект берётся из ATTR_PROJECT_NAME). Запустите клиент без заливки через "
                    + runClientHint(target) + " или передайте allowProjectSync=true.");
            }
            out.put("stateUnknown", true);
            addWarning(out, "не удалось узнать, зальёт ли запуск проект в базу (" + target.updateError()
                + "); запуск продолжен по allowProjectSync=true");
            return;
        }
        if (UpdateStateRule.UPDATED.equals(target.updateState())) {
            return;
        }
        if (!allowProjectSync) {
            throw new ToolException.ConfirmationRequired("запуск '" + name + "' зальёт проект '" + target.stateProject() + "' в базу"
                + inBase(target) + ": состояние приложения " + target.updateState() + ", а EDT при запуске по конфигурации"
                + " обновляет базу без вопросов (проект берётся из ATTR_PROJECT_NAME). Чтобы запустить клиент"
                + " без заливки, используйте " + runClientHint(target) + "; чтобы залить и запустить,"
                + " передайте allowProjectSync=true.");
        }
        out.put("projectSync", true);
        addWarning(out, "запуск зальёт проект '" + target.stateProject() + "' в базу" + inBase(target) + " (состояние "
            + target.updateState() + ", allowProjectSync=true)");
    }

    /** Имя базы в кавычках с пробелом впереди или пусто, если база не определена. */
    private static String inBase(LaunchPreflight.Target target) {
        return target.infobase() == null ? "" : " '" + target.infobase().getName() + "'";
    }

    private static String runClientHint(LaunchPreflight.Target target) {
        return target.infobase() == null ? "run_client с нужной базой"
            : "run_client infobase=" + target.infobase().getName();
    }

    private static void addWarning(Map<String, Object> out, String text) {
        Object old = out.get("warning");
        out.put("warning", old == null ? text : old + "; " + text);
    }

    private void probeSleep() {
        try {
            Thread.sleep(probeMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int intArg(Map<String, Object> args, String key, int defaultValue) throws ToolException {
        Object v = (args == null) ? null : args.get(key);
        if (v == null) {
            return defaultValue;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        throw new ToolException("'" + key + "' must be an integer");
    }
}
