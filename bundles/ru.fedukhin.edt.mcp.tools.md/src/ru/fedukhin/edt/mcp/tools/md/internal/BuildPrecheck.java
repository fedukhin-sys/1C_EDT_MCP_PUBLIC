package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.ArrayList;
import java.util.List;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerClassifier;

/**
 * Триаж EDT-маркеров проекта перед сборкой {@code .epf}: что запрещает сборку,
 * а что лишь сопровождает её предупреждением.
 *
 * <p>Барьер нужен потому, что оба шага сборки — экспорт EDT→XML и
 * {@code 1cv8 DESIGNER /LoadExternalDataProcessorOrReportFromFiles} — синтаксис BSL
 * <b>не проверяют</b>: сломанный модуль молча уезжает в готовый файл и падает уже
 * у пользователя.
 *
 * <p>Решение принимает единый {@link MarkerClassifier} (решение {@code build}): блокируют
 * синтаксис, компиляция, неопределённый символ и висячий обработчик формы; SSL-стиль,
 * deprecation, security-guideline и Web-клиентские несоответствия типов (вкладчик
 * {@code com.e1c.v8codestyle.*} не блокирует никогда) уходят в {@code warnings}. Прежний чёрный
 * список подстрок удалён: он ложно блокировал рабочий код и пропускал ошибки с низкой серьёзностью.
 *
 * <p>Старые DTO без кода и сырой серьёзности классифицируются по тексту, а незнакомое
 * сообщение от {@code BslEditor} с {@code error} блокирует (fail-closed).
 */
public final class BuildPrecheck {

    private BuildPrecheck() { }

    /**
     * @param blockers маркеры, запрещающие сборку (пусто — можно собирать)
     * @param warnings человекочитаемые строки по остальным error/warning-маркерам
     */
    public record Verdict(List<CheckMarker> blockers, List<String> warnings) { }

    public static Verdict of(List<CheckMarker> markers) {
        List<CheckMarker> blockers = new ArrayList<>();
        List<String>      warnings = new ArrayList<>();
        for (CheckMarker m : markers) {
            MarkerClassifier.Decision d = MarkerClassifier.classify(m).build();
            if (d == MarkerClassifier.Decision.BLOCK) {
                blockers.add(m);
            } else if (d != MarkerClassifier.Decision.SKIP
                    && ("error".equals(m.severity()) || "warning".equals(m.severity()))) {
                warnings.add(format(m));
            }
            // severity=info - trivial, не показываем вовсе
        }
        return new Verdict(List.copyOf(blockers), List.copyOf(warnings));
    }

    /** Строка для {@code warnings[]} результата инструмента. */
    public static String format(CheckMarker m) {
        StringBuilder sb = new StringBuilder(m.severity()).append(" [").append(m.checkId()).append(']');
        if (m.line() > 0) sb.append(" line ").append(m.line());
        sb.append(": ").append(m.message());
        String note = MarkerClassifier.note(m);
        if (note != null) sb.append(" — ").append(note);
        return sb.toString();
    }
}
