package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Обход по уровням. Повторный переход остаётся ребром, но повторно вершина не раскрывается. */
public final class CallLevels {
    private CallLevels() { }
    public record Edge<T>(T from, T to) { }
    public record Layer<T>(List<Edge<T>> edges, String partialReason) { }
    public record Graph<T>(Map<Edge<T>,Integer> depths, int expanded, boolean truncated, String partialReason) { }
    @FunctionalInterface public interface Neighbors<T> { Layer<T> get(Set<T> level, int remaining) throws Exception; }

    public static <T> Graph<T> walk(T start, boolean incoming, int depth, int limit, Neighbors<T> lookup) throws Exception {
        var visited = new LinkedHashSet<T>();
        Set<T> current = Set.of(start);
        var edges = new LinkedHashMap<Edge<T>,Integer>();
        String reason = null;
        boolean truncated = false;
        for (int step = 1; step <= Math.min(5, depth) && !current.isEmpty(); step++) {
            var layer = lookup.get(current, limit - edges.size());
            visited.addAll(current);
            if (layer.partialReason() != null) reason = layer.partialReason();
            var next = new LinkedHashSet<T>();
            for (var edge : layer.edges()) {
                if (!edges.containsKey(edge) && edges.size() == limit) { truncated = true; break; }
                edges.putIfAbsent(edge, step);
                var neighbor = incoming ? edge.from() : edge.to();
                if (!visited.contains(neighbor)) next.add(neighbor);
            }
            if ("limit".equals(layer.partialReason())) truncated = true;
            if (truncated || edges.size() == limit && step < depth && !next.isEmpty()) { truncated = true; break; }
            if ("timeout".equals(reason)) break;
            current = next;
        }
        return new Graph<>(edges, visited.size(), truncated, reason);
    }
}
