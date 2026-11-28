package ru.fedukhin.edt.mcp.tools.quality.internal;

import java.util.List;
import java.util.Set;

/**
 * Result of one {@code check_run} call — markers, completion flag, severity summary,
 * any checkIds the catalog didn't recognise.
 */
public record CheckRunResult(
        boolean completed,
        int waitedSeconds,
        List<CheckMarker> markers,
        SeveritySummary summary,
        Set<String> unknownCheckIds,
        boolean modelReady,
        String syncProblem) {

    /** Форма до появления {@code modelReady}: модель считается готовой. */
    public CheckRunResult(boolean completed, int waitedSeconds, List<CheckMarker> markers,
                          SeveritySummary summary, Set<String> unknownCheckIds) {
        this(completed, waitedSeconds, markers, summary, unknownCheckIds, true, null);
    }

    /** Форма без причины: синхронизация прошла штатно. */
    public CheckRunResult(boolean completed, int waitedSeconds, List<CheckMarker> markers,
                          SeveritySummary summary, Set<String> unknownCheckIds, boolean modelReady) {
        this(completed, waitedSeconds, markers, summary, unknownCheckIds, modelReady, null);
    }

    /**
     * Per-severity counts plus {@code compileBlockers}.
     *
     * <p>{@code blocker}/{@code critical} - настоящие BLOCKER/CRITICAL по сырой серьёзности
     * маркера; {@code major} - остальные {@code error} (в том числе {@code ERRORS} - высший
     * уровень EDT для компиляционных ошибок), {@code minor} - {@code warning}, {@code trivial} -
     * {@code info}. {@code compileBlockers} - число маркеров, блокирующих деплой или сборку (любой BLOCK)
     * (см. {@link MarkerClassifier}); по нему, а не по серьёзности, решают, можно ли деплоить.
     */
    public record SeveritySummary(int blocker, int critical, int major, int minor, int trivial,
                                  int compileBlockers) {

        /** Прежняя форма без {@code compileBlockers}. */
        public SeveritySummary(int blocker, int critical, int major, int minor, int trivial) {
            this(blocker, critical, major, minor, trivial, 0);
        }

        public static SeveritySummary of(List<CheckMarker> markers) {
            int blocker = 0, critical = 0, err = 0, warn = 0, info = 0, compile = 0;
            for (CheckMarker m : markers) {
                String raw = m.rawSeverity();
                switch (m.severity()) {
                    case "error" -> {
                        if ("BLOCKER".equals(raw)) blocker++;
                        else if ("CRITICAL".equals(raw)) critical++;
                        else err++;
                    }
                    case "warning" -> warn++;
                    case "info"    -> info++;
                    default -> {}
                }
                if (MarkerClassifier.classify(m).blocksCompile()) compile++;
            }
            return new SeveritySummary(blocker, critical, err, warn, info, compile);
        }
    }
}
