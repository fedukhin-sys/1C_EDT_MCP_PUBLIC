package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

/**
 * Кто держит межпроцессный замок базы: занятая база теперь отказывает через 10 с, и клиенту нужно понять, чья это
 * работа. Текст держателя — инструмент, проект, рабочая область и PID, данных базы в нём нет.
 */
public class GetInfobaseLockTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    private final InfobaseRegistry registry;
    private final Supplier<McpJobs> jobs;

    @Inject
    public GetInfobaseLockTool(InfobaseRegistry registry) {
        this(registry, McpJobs::get);
    }

    public GetInfobaseLockTool(InfobaseRegistry registry, Supplier<McpJobs> jobs) {
        this.registry = registry;
        this.jobs = jobs;
    }

    @Override public String name() { return "get_infobase_lock"; }

    @Override public String description() {
        return "Whether the EDT_MCP lock of an infobase is held now and by whom (tool, project, workspace, pid), "
            + "across 1C:EDT instances. Read only; does not see Enterprise or designer sessions.";
    }

    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object()
            .string("infobase", "Infobase name", true)
            .build();
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String infobaseName = ToolArgs.required(args, "infobase");
        InfobaseReference ref = registry.findByName(infobaseName).orElseThrow(() ->
            new ToolException("infobase '" + infobaseName + "' not found"));
        String key = InfobaseLockKey.of(ref);
        InterProcessLock.State state;
        try {
            state = InterProcessLock.inspect(key);
        } catch (IOException e) {
            throw new ToolException("не удалось проверить замок '" + key + "': " + e.getMessage(), e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("infobase", infobaseName);
        out.put("key", key);
        out.put("locked", state.locked());
        out.put("heldByThisProcess", state.heldByThisProcess());
        out.put("holder", state.holder());
        if (state.heldByThisProcess()) {
            jobs.get().liveHolder(key).ifPresent(job -> {
                out.put("jobId", job.id());
                String hint = job.stuckCancelHint();
                if (hint != null) out.put("cancelHint", hint);
            });
        }
        return out;
    }
}
