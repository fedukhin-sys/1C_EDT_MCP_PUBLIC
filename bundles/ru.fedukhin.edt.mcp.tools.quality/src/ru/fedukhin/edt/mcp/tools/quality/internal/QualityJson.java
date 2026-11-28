package ru.fedukhin.edt.mcp.tools.quality.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Serialises tools.quality DTOs into {@code Map<String,Object>} for the MCP JSON encoder. */
public final class QualityJson {

    private QualityJson() {}

    /** {@code CheckEntry} → map. {@code includeDescription} = false drops {@code description}. */
    public static Map<String, Object> checkEntryToMap(CheckEntry e, boolean includeDescription) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checkId",  e.checkId());
        m.put("title",    e.title());
        if (includeDescription) m.put("description", e.description());
        m.put("severity", e.severity());
        m.put("source",   e.source());
        if (e.category() != null) m.put("category", e.category());
        m.put("enabled",  e.enabled());
        return m;
    }

    /** {@code CheckMarker} → map. */
    public static Map<String, Object> checkMarkerToMap(CheckMarker m) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("markerId",  m.markerId());
        out.put("project",   m.project());
        out.put("path",      m.path());
        out.put("line",      m.line());
        out.put("severity",  m.severity());
        out.put("checkId",   m.checkId());
        if (m.code() != null) out.put("code", m.code());
        if (m.rawSeverity() != null) out.put("rawSeverity", m.rawSeverity());
        out.put("syntaxError", m.syntaxError());
        if (m.createdAt() != null) out.put("createdAt", m.createdAt());
        out.put("stale", m.stale());
        out.put("source",    m.source());
        out.put("message",   m.message());
        if (m.issueType() != null) out.put("issueType", m.issueType());
        MarkerClassifier.Classified c = MarkerClassifier.classify(m);
        out.put("category",     c.category().wire());
        out.put("blocksCompile", c.blocksCompile());
        out.put("blocksDeploy", c.blocksDeploy());
        out.put("blocksBuild", c.blocksBuild());
        return out;
    }

    /** {@code StandardRef} → map. */
    public static Map<String, Object> standardRefToMap(StandardRef ref) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("document", ref.document());
        m.put("section",  ref.section());
        if (ref.anchor() != null) m.put("anchor", ref.anchor());
        return m;
    }

    /** {@code SeveritySummary} → map. */
    public static Map<String, Object> severitySummaryToMap(CheckRunResult.SeveritySummary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("blocker",  s.blocker());
        m.put("critical", s.critical());
        m.put("major",    s.major());
        m.put("minor",    s.minor());
        m.put("trivial",  s.trivial());
        m.put("compileBlockers", s.compileBlockers());
        return m;
    }

    /** List of {@code CheckMarker} → list of maps. */
    public static List<Map<String, Object>> markersToList(List<CheckMarker> markers) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CheckMarker m : markers) out.add(checkMarkerToMap(m));
        return out;
    }

    /** Предел {@code limit} по умолчанию и максимальный: ответ не должен раздувать контекст клиента. */
    public static final int DEFAULT_LIMIT = 500;
    public static final int MAX_LIMIT = 5000;

    /**
     * Кладёт в {@code out} маркеры постранично: сначала блокирующие компиляцию (иначе срез
     * {@code limit} мог бы отрезать самое важное), порядок внутри группы сохраняется.
     * {@code summary} считается по всем маркерам, а не по странице.
     *
     * @param summaryOnly {@code true} - только счётчики ({@code byCategory}, {@code summary}), без списка
     */
    public static void putPage(Map<String, Object> out, List<CheckMarker> all, int limit, int offset,
                               boolean summaryOnly) {
        List<CheckMarker> ordered = new ArrayList<>(all.size());
        for (CheckMarker m : all) if (MarkerClassifier.classify(m).blocksCompile()) ordered.add(m);
        for (CheckMarker m : all) if (!MarkerClassifier.classify(m).blocksCompile()) ordered.add(m);

        Map<String, Integer> byCategory = new LinkedHashMap<>();
        for (CheckMarker m : ordered) byCategory.merge(MarkerClassifier.classify(m).category().wire(), 1, Integer::sum);

        out.put("total", ordered.size());
        int stale = 0;
        for (CheckMarker m : ordered) if (m.stale()) stale++;
        out.put("staleMarkers", stale);
        out.put("byCategory", byCategory);
        if (summaryOnly) {
            out.put("markers", List.of());
            out.put("offset", offset);
            out.put("limit", limit);
            return;
        }
        int from = Math.min(offset, ordered.size());
        int to = (int) Math.min((long) from + limit, ordered.size());
        out.put("markers", markersToList(ordered.subList(from, to)));
        out.put("offset", offset);
        out.put("limit", limit);
        out.put("truncated", to < ordered.size());
        if (to < ordered.size()) out.put("nextOffset", to);
    }
}
