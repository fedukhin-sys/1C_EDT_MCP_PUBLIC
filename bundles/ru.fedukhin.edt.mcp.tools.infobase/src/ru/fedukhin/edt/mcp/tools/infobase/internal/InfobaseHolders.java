package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.ipc.ForeignProcessScanner;

/**
 * Процессы платформы, которые могут держать базу в момент деплоя: {@code holders} в ответе {@code deploy_project}.
 * Считаются процессы этой базы и процессы, чья база неизвестна: ложное «никто не держит» хуже лишней строки. Агент
 * конфигуратора ({@code /AgentMode}) не считается: его поднимает сама EDT, деплой идёт через него. Отладочный сервер
 * базу не занимает.
 */
public final class InfobaseHolders {

    private static final Pattern FILE = Pattern.compile("(?iU)File\\s*=\\s*\"?([^\";]+)");
    private static final Pattern SERVER = Pattern.compile("(?iU)Srvr\\s*=\\s*\"?([^\";]+)");
    private static final Pattern REF = Pattern.compile("(?iU)Ref\\s*=\\s*\"?([^\";]+)");

    private InfobaseHolders() {}

    public static List<Map<String, Object>> scan(InfobaseReference infobase) {
        return filter(ForeignProcessScanner.scanChecked(null), target(connectionOf(infobase)));
    }

    /** @param target нормализованный адрес базы; {@code null} — неизвестен, считаются все процессы клиента */
    public static List<Map<String, Object>> filter(List<Map<String, Object>> processes, String target) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> process : processes) {
            if (Boolean.TRUE.equals(process.get("agentMode")) || "dbgs.exe".equals(process.get("image"))) continue;
            String infobase = process.get("infobase") instanceof String text ? normalize(text) : null;
            if (infobase != null && target != null && !infobase.equals(target)) continue;
            Map<String, Object> holder = new LinkedHashMap<>();
            holder.put("pid", process.get("pid"));
            holder.put("image", process.get("image"));
            holder.put("infobase", process.get("infobase"));
            holder.put("startedAt", process.get("startedAt"));
            out.add(holder);
        }
        return out;
    }

    /** Адрес базы в том виде, в каком он стоит в ключах {@code /F} и {@code /S} командной строки. */
    public static String target(String connectionString) {
        if (connectionString == null) return null;
        Matcher file = FILE.matcher(connectionString);
        if (file.find()) return normalize(file.group(1));
        Matcher server = SERVER.matcher(connectionString);
        Matcher ref = REF.matcher(connectionString);
        return server.find() && ref.find() ? normalize(server.group(1) + "\\" + ref.group(1)) : null;
    }

    private static String normalize(String address) {
        String out = address.trim().replace('/', '\\').toLowerCase(Locale.ROOT);
        while (out.endsWith("\\")) out = out.substring(0, out.length() - 1);
        return out.isEmpty() ? null : out;
    }

    private static String connectionOf(InfobaseReference infobase) {
        try {
            IConnectionString connection = infobase.getConnectionString();
            return connection == null ? null : connection.asConnectionString();
        } catch (RuntimeException | LinkageError e) {
            return null;   // адрес не узнать: держателями считаются все клиенты, итог остаётся осторожным
        }
    }
}
