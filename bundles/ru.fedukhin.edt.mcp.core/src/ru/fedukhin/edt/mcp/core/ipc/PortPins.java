package ru.fedukhin.edt.mcp.core.ipc;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;

/** Предпочтительный порт рабочей области. Выбор и подтверждение после bind под общим замком. */
public final class PortPins {
    private static final ObjectMapper JSON = new ObjectMapper();
    public record Pin(int port, long lastUsed, boolean released) { }
    public record Selection(int port, Integer previous) { }

    @FunctionalInterface
    public interface Binder {
        /** false только если порт занят, остальные ошибки запуска передаются вызывающему коду. */
        boolean tryBind(int port) throws Exception;
    }

    private PortPins() { }

    public static Selection resolve(String workspace, int from, int to, Binder binder) throws Exception {
        if (from < 1 || to > 65535 || from > to) throw new IllegalArgumentException("неверный диапазон портов");
        if (workspace == null || workspace.isBlank() || "(unknown)".equals(workspace)) {
            return select(Map.of(), "", from, to, List.of(), binder);
        }
        String key = Path.of(workspace).toAbsolutePath().normalize().toString().replace('\\', '/');
        if (java.io.File.separatorChar == '\\') key = key.toLowerCase(Locale.ROOT);
        Path file = McpHome.root().resolve("port-pins.json");
        InterProcessLock guard;
        try {
            guard = InterProcessLock.acquire("port-pins", "выбор порта MCP pid=" + ProcessHandle.current().pid(), Duration.ofSeconds(10));
        } catch (IOException | LockTimeoutException e) {
            warn(e);
            return select(Map.of(), key, from, to, InstanceBeacon.readAll(), binder);
        }
        try (guard) {
            Map<String, Pin> pins = new LinkedHashMap<>();
            try {
                if (Files.exists(file)) {
                    var data = JSON.readTree(file.toFile());
                    if (data == null || !data.isObject()) throw new IOException("ожидался объект JSON: " + file);
                    for (var entry : data.properties()) {
                        var port = entry.getValue().path("port");
                        var used = entry.getValue().path("lastUsed");
                        if (!port.isIntegralNumber() || port.asLong() < 1 || port.asLong() > 65535 || !used.isIntegralNumber()) {
                            throw new IOException("некорректное закрепление порта: " + entry.getKey());
                        }
                        pins.put(entry.getKey(), new Pin(port.asInt(), used.asLong(), entry.getValue().path("released").asBoolean(false)));
                    }
                }
            } catch (IOException e) {
                warn(e);
                return select(Map.of(), key, from, to, InstanceBeacon.readAll(), binder);
            }
            Selection selected = select(pins, key, from, to, InstanceBeacon.readAll(), binder);
            pins.replaceAll((owner, p) -> p.port() == selected.port() && !p.released()
                ? new Pin(p.port(), p.lastUsed(), true) : p);
            pins.put(key, new Pin(selected.port(), System.currentTimeMillis(), false));
            try {
                Path tmp = Files.createTempFile(file.getParent(), "port-pins-", ".tmp");
                try {
                    JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), pins);
                    Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            } catch (IOException e) { warn(e); }
            return selected;
        }
    }

    private static Selection select(Map<String, Pin> pins, String key, int from, int to,
                                    List<InstanceRecord> live, Binder binder) throws Exception {
        Pin own = pins.get(key);
        var occupied = new HashSet<Integer>();
        for (InstanceRecord record : live) occupied.add(record.port());
        var ages = new java.util.HashMap<Integer, Long>();
        for (Pin pin : pins.values()) {
            if (!pin.released()) ages.merge(pin.port(), pin.lastUsed(), Math::max);
        }
        var candidates = new ArrayList<Integer>();
        for (int port = from; port <= to; port++) if (!occupied.contains(port)) candidates.add(port);
        candidates.sort(Comparator.comparingInt((Integer p) -> own != null && !own.released() && own.port() == p ? 0 : ages.containsKey(p) ? 2 : 1)
            .thenComparingLong(p -> ages.getOrDefault(p, 0L)).thenComparingInt(Integer::intValue));
        for (int port : candidates) {
            if (binder.tryBind(port)) return new Selection(port, own == null ? null : own.port());
        }
        throw new IllegalStateException("MCP server: все порты диапазона " + from + ".." + to + " заняты");
    }

    private static void warn(Exception e) {
        Platform.getLog(PortPins.class).log(Status.warning("закрепление порта MCP недоступно: " + e.getMessage(), e));
    }
}
