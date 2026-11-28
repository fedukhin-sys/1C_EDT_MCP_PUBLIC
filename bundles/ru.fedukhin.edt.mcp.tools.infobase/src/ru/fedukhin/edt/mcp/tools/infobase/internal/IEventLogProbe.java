package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.time.Instant;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Диагностика применения на уровне базы без текстов и значений записей журнала. */
public interface IEventLogProbe {
    Map<String, Object> errorsSince(InfobaseReference ref, Instant since, String event) throws ToolException;
}
