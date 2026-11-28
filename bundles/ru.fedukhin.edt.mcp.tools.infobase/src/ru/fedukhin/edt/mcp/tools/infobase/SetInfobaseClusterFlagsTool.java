package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ClusterFlags;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

/**
 * Явная смена двух флагов серверной базы в кластере 1С: запрет регламентных заданий и запрет сеансов (dep.E3).
 * База и значение каждого флага называются вызовом: «по умолчанию выключить» или «по умолчанию включить» нет, а
 * вызов без единого флага отказывает. Значение подтверждается перечитыванием. Сеансы не завершаются, других
 * параметров базы и кластера инструмент не меняет.
 */
public class SetInfobaseClusterFlagsTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final InfobaseRegistry registry;
    private final ClusterFlags flags;
    private final ThickClientOps ops;

    @Inject
    public SetInfobaseClusterFlagsTool(InfobaseRegistry registry, ClusterFlags flags, ThickClientOps ops) {
        this.registry = registry;
        this.flags = flags;
        this.ops = ops;
    }

    @Override public String name() { return "set_infobase_cluster_flags"; }

    @Override public String description() {
        return "Set scheduled-jobs-deny / sessions-deny of a SERVER infobase in its 1C cluster (rac); confirmed "
            + "by re-reading. Give at least one flag.";
    }

    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object()
            .string("infobase", "Infobase name", true)
            .bool("scheduledJobsDenied", "true: deny scheduled jobs, false: allow; omit: leave")
            .bool("sessionsDenied", "true: deny new sessions, false: allow; omit: leave")
            .build();
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String infobaseName = ToolArgs.required(args, "infobase");
        boolean jobsGiven = args.get("scheduledJobsDenied") != null;
        boolean sessionsGiven = args.get("sessionsDenied") != null;
        if (!jobsGiven && !sessionsGiven) {
            throw new ToolException("укажите хотя бы один флаг: scheduledJobsDenied или sessionsDenied "
                + "(значения по умолчанию нет)");
        }
        boolean jobsDenied = ToolArgs.flag(args, "scheduledJobsDenied", false);
        boolean sessionsDenied = ToolArgs.flag(args, "sessionsDenied", false);
        InfobaseReference infobase = registry.findByName(infobaseName).orElseThrow(() ->
            new ToolException("infobase '" + infobaseName + "' not found"));
        if (!ClusterFlags.isServerInfobase(infobase)) {
            throw new ToolException("база '" + infobaseName + "' не серверная: флаги кластера есть только у баз в "
                + "кластере 1С");
        }
        ThickClientOps.Credentials saved = ops.credentials(infobase);
        ClusterFlags.Access access = saved == null ? ClusterFlags.Access.NONE
            : ClusterFlags.Access.ofInfobase(saved.user(), saved.password());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("infobase", infobase.getName());
        if (jobsGiven) {
            record(out, "scheduledJobsDenied", flags.setScheduledJobsDenied(infobase, jobsDenied, access));
        }
        if (sessionsGiven) {
            try {
                record(out, "sessionsDenied", flags.setSessionsDenied(infobase, sessionsDenied, access));
            } catch (ToolException e) {
                throw new ToolException(e.getMessage() + (jobsGiven ? ". Флаг scheduledJobsDenied уже установлен: "
                    + out.get("scheduledJobsDenied") : ""), e);
            }
        }
        return out;
    }

    private static void record(Map<String, Object> out, String key, ClusterFlags.Change change) {
        out.put(key, change.after());
        out.put(key + "Before", change.before().orElse(null));
        out.put(key + "Changed", change.changed());
    }
}
