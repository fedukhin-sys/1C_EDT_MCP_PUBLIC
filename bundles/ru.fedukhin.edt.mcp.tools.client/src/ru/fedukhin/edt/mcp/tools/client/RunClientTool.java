package ru.fedukhin.edt.mcp.tools.client;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.client.internal.ClientLauncher;
import ru.fedukhin.edt.mcp.tools.client.internal.ClientProcessRegistry;
import ru.fedukhin.edt.mcp.tools.client.internal.ClientProcessRegistry.ClientSession;
import ru.fedukhin.edt.mcp.tools.client.internal.InfobaseLookup;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseBusyGuard;

public class RunClientTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    /**
     * Сколько ждём, прежде чем признать клиента запустившимся. 1cv8 при отказе (нет прав,
     * неверные учётные данные, битая ИБ) завершается за доли секунды с exit=1 и без stderr —
     * без этой паузы инструмент рапортовал бы success на уже мёртвом процессе.
     * Живой клиент столько не ждёт: {@code waitFor} возвращается по факту завершения.
     */
    private static final long PROBE_MS = 1500L;

    private final InfobaseLookup lookup;
    private final ClientLauncher launcher;
    private final ClientProcessRegistry registry;
    private final Supplier<McpJobs> jobs;

    @Inject
    public RunClientTool(InfobaseLookup lookup, ClientLauncher launcher, ClientProcessRegistry registry) {
        this(lookup, launcher, registry, McpJobs::get);
    }

    /** Test seam: реестр заданий подставной. */
    RunClientTool(InfobaseLookup lookup, ClientLauncher launcher, ClientProcessRegistry registry,
                  Supplier<McpJobs> jobs) {
        this.lookup = lookup;
        this.launcher = launcher;
        this.registry = registry;
        this.jobs = jobs;
    }

    @Override public String name() { return "run_client"; }
    @Override public String description() { return "Launch a 1С thin or thick client process against an infobase"; }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> infobase = new LinkedHashMap<>(); infobase.put("type", "string");
        Map<String, Object> clientType = new LinkedHashMap<>();
        clientType.put("type", "string"); clientType.put("enum", List.of("thin", "thick"));
        Map<String, Object> user = new LinkedHashMap<>(); user.put("type", "string");
        Map<String, Object> password = new LinkedHashMap<>(); password.put("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("infobase", ToolProperty.described(infobase, "Name of the infobase registered in EDT"));
        properties.put("clientType", ToolProperty.described(clientType, "1C client type"));
        properties.put("user", ToolProperty.described(user, "1C infobase user"));
        properties.put("password", ToolProperty.described(password, "Password for the infobase user"));
        properties.put("executeFile", Map.of("type", "string", "description", "Absolute path to an EPF or ERF"));
        properties.put("startupParam", Map.of("type", "string", "description", "1C startup parameter (/C)"));
        properties.put("allowBusyInfobase", allowBusySchema());
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("infobase"));
        schema.put("additionalProperties", false);
        return schema;
    }

    /** Схема параметра {@code allowBusyInfobase}: общая для {@code run_client}, {@code debug_client} и запуска по конфигурации. */
    public static Map<String, Object> allowBusySchema() {
        Map<String, Object> flag = new LinkedHashMap<>();
        flag.put("type", "boolean");
        flag.put("description", "Permit launch during an active infobase job (default false)");
        return flag;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String infobaseName = stringArg(args, "infobase");
        String clientType = (args == null) ? null : (String) args.get("clientType");
        if (clientType == null || clientType.isEmpty()) clientType = "thin";
        String user = (args == null) ? null : (String) args.get("user");
        String password = (args == null) ? null : (String) args.get("password");

        InfobaseReference ref = lookup.findByName(infobaseName).orElseThrow(() ->
            new ToolException("infobase '" + infobaseName + "' not found"));
        String busy = InfobaseBusyGuard.check(ref, boolArg(args, "allowBusyInfobase"), jobs);
        java.nio.file.Path executeFile = externalFile(args);
        String startupParam = null;
        if (args.containsKey("startupParam")) {
            if (!(args.get("startupParam") instanceof String value) || value.indexOf(0) >= 0) {
                throw new ToolException("startupParam должен быть строкой");
            }
            startupParam = value;
        }
        Process p = launcher.launch(ref, clientType, user, password, executeFile, startupParam);
        ClientSession s = registry.register(infobaseName, clientType, p);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", s.sessionId().toString());
        out.put("pid", s.pid());
        out.put("clientType", s.clientType());
        out.put("infobase", s.infobaseName());
        out.put("startedAt", s.startedAt().toString());

        if (busy != null) {
            out.put("warning", busy);
        }
        boolean exited = probeExited(p);
        out.put("alive", !exited);
        if (exited) {
            int code = p.exitValue();
            out.put("exitCode", code);
            out.put("warning", (busy == null ? "" : busy + "; ") + "1С client exited with code " + code + " within "
                + PROBE_MS + " ms of launch — it did NOT start. 1cv8 reports startup failures "
                + "(authentication refused, infobase locked or damaged, missing rights) via exit "
                + "code only, without stderr. Check user/password and that infobase '"
                + infobaseName + "' is reachable.");
        }
        return out;
    }

    private static java.nio.file.Path externalFile(Map<String, Object> args) throws ToolException {
        if (!args.containsKey("executeFile")) return null;
        String value = stringArg(args, "executeFile");
        try {
            var path = java.nio.file.Path.of(value);
            String lower = value.toLowerCase(java.util.Locale.ROOT);
            if (path.isAbsolute() && (lower.endsWith(".epf") || lower.endsWith(".erf"))
                    && java.nio.file.Files.isRegularFile(path)) {
                return path;
            }
        } catch (java.nio.file.InvalidPathException ignored) { }
        throw new ToolException("executeFile должен указывать на существующий файл .epf или .erf по абсолютному пути");
    }

    /** @return {@code true}, если процесс успел завершиться за {@link #PROBE_MS}. */
    private static boolean probeExited(Process p) {
        try {
            return p.waitFor(PROBE_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;   // прервали ожидание — про смерть процесса ничего не знаем
        }
    }

    /** Строгий логический аргумент: строка {@code "false"} молча стала бы значением по умолчанию (A26). */
    public static boolean boolArg(Map<String, Object> args, String key) throws ToolException {
        Object v = (args == null) ? null : args.get(key);
        if (v == null) {
            return false;
        }
        if (!(v instanceof Boolean b)) {
            throw new ToolException("'" + key + "' must be a boolean");
        }
        return b;
    }

    static String stringArg(Map<String, Object> args, String key) throws ToolException {
        Object v = (args == null) ? null : args.get(key);
        if (!(v instanceof String) || ((String) v).isEmpty()) {
            throw new ToolException("missing or empty '" + key + "' argument");
        }
        return (String) v;
    }
}
