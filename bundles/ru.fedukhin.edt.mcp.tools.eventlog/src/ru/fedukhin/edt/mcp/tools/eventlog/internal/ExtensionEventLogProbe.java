package ru.fedukhin.edt.mcp.tools.eventlog.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.List;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.IEventLogProbe;

public final class ExtensionEventLogProbe implements IEventLogProbe {
    @Override public Map<String, Object> errorsSince(InfobaseReference ref, Instant since, String event) throws ToolException {
        if (ref.getConnectionString() instanceof com._1c.g5.v8.dt.platform.services.model.ServerConnectionString server
                && !ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseExtensionSettings.isLoopbackServer(server)) {
            throw new ToolException("Для удалённого сервера каталог журнала на этой машине не определён");
        }
        var log = new EventLogLocator().locate(ref);
        if (!log.exists) throw new ToolException("Каталог журнала базы отсутствует");
        return inspect(log.logDir, since, event);
    }

    private Map<String, Object> inspect(java.nio.file.Path dir, Instant since, String event) throws ToolException {
        String from = LocalDateTime.ofInstant(since, ZoneId.systemDefault()).withNano(0)
            .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        EventLogQuery query = new EventLogQuery().from(from).event(List.of(event));
        query.limit = 20;
        var page = new EventLogReader().read(dir, query);
        return Map.of("event", event, "scope", "infobase", "from", from, "matched", page.matchedTotal,
            "times", page.records.stream().map(r -> r.dateIso).toList(),
            "truncated", page.truncated, "partial", page.partial);
    }
}
