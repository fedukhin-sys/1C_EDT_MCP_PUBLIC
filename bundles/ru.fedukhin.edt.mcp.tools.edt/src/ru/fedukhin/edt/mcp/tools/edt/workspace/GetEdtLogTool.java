package ru.fedukhin.edt.mcp.tools.edt.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.eclipse.core.runtime.Platform;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.DiagnosticLogTail;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Хвост текущего журнала Eclipse. Время и уровень наследуются строками записи. */
public class GetEdtLogTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    private static final Pattern HEADER = Pattern.compile(
        "^!(?:ENTRY |SUBENTRY \\d+ )\\S+ (\\d+) -?\\d+ (\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3})\\s*$");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS");
    private static final Map<String, Integer> LEVELS = Map.of("ok", 0, "info", 1, "warning", 2,
        "error", 4, "cancel", 8);
    private final Supplier<Path> location;

    public GetEdtLogTool() {
        this(() -> Platform.getLogFileLocation().toFile().toPath());
    }

    public GetEdtLogTool(Supplier<Path> location) {
        this.location = location;
    }

    @Override public String name() { return "get_edt_log"; }
    @Override public String description() { return "Tail this EDT workspace log. sinceMs is Unix time in milliseconds."; }
    @Override public boolean returnsInfobaseData() { return true; }

    @Override public Map<String, Object> inputSchema() {
        return Map.of("type", "object", "additionalProperties", false, "properties", Map.of(
            "sinceMs", ToolProperty.described(Map.of("type", "integer", "minimum", 0),
                "Minimum log file modification time in Unix milliseconds"),
            "grep", ToolProperty.described(Map.of("type", "string", "maxLength", 256), "Filter log lines by text"),
            "severity", ToolProperty.described(Map.of("type", "string", "enum", List.of("ok", "info", "warning", "error", "cancel")),
                "Filter by check severity"),
            "maxLines", ToolProperty.described(Map.of("type", "integer", "minimum", 1, "maximum", 200), "Maximum number of log lines")));
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        DiagnosticLogTail filter = DiagnosticLogTail.from(args.getOrDefault("sinceMs", 0),
            args.getOrDefault("maxLines", 50), args.getOrDefault("grep", ""));
        if (!(args.getOrDefault("severity", "") instanceof String level)
                || (args.containsKey("severity") && !LEVELS.containsKey(level))) {
            throw new ToolException("Неизвестный уровень журнала EDT");
        }
        var entries = new EntryFilter(level, filter.since());
        try {
            return filter.read(location.get(), entries::accept, HEADER.asMatchPredicate());
        } catch (IOException e) {
            throw new ToolException("Не удалось прочитать текущий журнал EDT (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static final class EntryFilter {
        private final String level;
        private final long since;
        private boolean selected;

        EntryFilter(String level, long since) {
            this.level = level;
            this.since = since;
        }

        boolean accept(String line) {
            if (line.startsWith("!SESSION")) selected = false;
            if (line.startsWith("!ENTRY") || line.startsWith("!SUBENTRY")) {
                var header = HEADER.matcher(line);
                selected = header.matches() && (level.isEmpty() || LEVELS.get(level).toString().equals(header.group(1)))
                    && atOrAfter(header.group(2), since);
            }
            return selected;
        }
    }

    private static boolean atOrAfter(String value, long since) {
        try {
            return LocalDateTime.parse(value, DATE).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() >= since;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

}
