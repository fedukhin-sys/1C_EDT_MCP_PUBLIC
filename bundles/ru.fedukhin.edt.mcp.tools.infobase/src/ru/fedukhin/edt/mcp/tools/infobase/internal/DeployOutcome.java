package ru.fedukhin.edt.mcp.tools.infobase.internal;

/**
 * Честный итог деплоя вместо порога по времени (BUG-18): дошла ли правка до базы, судя по {@code isProjectDirty} EDT
 * до и после обновления. Время ничего не доказывает (живой прогон: настоящий деплой за 949 мс, холостой за 393 мс).
 *
 * <p>Сам по себе {@code EQUAL} применения не подтверждает: его возвращает и холостой деплой. Поэтому при неполных данных
 * итог {@link Applied#UNKNOWN}, а не {@code true}.
 *
 * <p>Главный признак — записанный снимок синхронизации до и после обновления ({@code recordedChanged}): EDT меняет его,
 * только когда залила изменение. {@code noChanges} без этого признака не выдаётся: {@code isProjectDirty} отвечает «чисто»
 * и там, где не смотрел (модель ещё не приняла правку, менеджер состояния закрыт после закрытия всех проектов).
 *
 * @param applied итог
 * @param reason {@link #NO_CHANGES}, {@link #NOT_APPLIED}, {@link #UNVERIFIED} или {@code null}
 */
public record DeployOutcome(Applied applied, String reason) {

    public static final String NO_CHANGES = "noChanges";
    public static final String NOT_APPLIED = "notApplied";
    /** Проект глазами EDT чист, но снимок синхронизации не прочитан: сказать «нечего заливать» нельзя. */
    public static final String UNVERIFIED = "unverified";

    /** Применилась ли правка. */
    public enum Applied {
        TRUE, FALSE, UNKNOWN;

        /** Значение поля ответа: {@code true}, {@code false} или строка {@code unknown}. */
        public Object wire() {
            return switch (this) {
                case TRUE -> Boolean.TRUE;
                case FALSE -> Boolean.FALSE;
                case UNKNOWN -> "unknown";
            };
        }
    }

    /** Снимок синхронизации не читался. */
    public static DeployOutcome of(Boolean dirtyBefore, Boolean dirtyAfter, boolean ok) {
        return of(dirtyBefore, dirtyAfter, ok, null);
    }

    /**
     * @param dirtyBefore проект расходился со снимком до обновления; {@code null} — неизвестно
     * @param dirtyAfter проект расходится со снимком после обновления; {@code null} — неизвестно
     * @param ok обновление не отменено платформой
     * @param recordedChanged записанный снимок синхронизации изменился за обновление; {@code null} — не прочитан
     */
    public static DeployOutcome of(Boolean dirtyBefore, Boolean dirtyAfter, boolean ok, Boolean recordedChanged) {
        if (!ok) return new DeployOutcome(Applied.FALSE, NOT_APPLIED);
        if (Boolean.TRUE.equals(recordedChanged)) return new DeployOutcome(Applied.TRUE, null);
        if (dirtyBefore == null || dirtyAfter == null) return unknown();
        boolean recordedSame = Boolean.FALSE.equals(recordedChanged);
        if (dirtyBefore) {
            if (dirtyAfter) return new DeployOutcome(Applied.FALSE, NOT_APPLIED);
            // Было грязно, стало чисто, а снимок тот же: чисто стало не от загрузки.
            return recordedSame ? unknown() : new DeployOutcome(Applied.TRUE, null);
        }
        // Было чисто, стало грязно: правка пришла во время деплоя, про неё ничего сказать нельзя.
        if (dirtyAfter) return unknown();
        return recordedSame ? new DeployOutcome(Applied.FALSE, NO_CHANGES) : new DeployOutcome(Applied.UNKNOWN, UNVERIFIED);
    }

    public static DeployOutcome unknown() {
        return new DeployOutcome(Applied.UNKNOWN, null);
    }
}
