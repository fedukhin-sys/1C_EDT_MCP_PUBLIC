package ru.fedukhin.edt.mcp.tools.quality.internal;

/**
 * Снимок одного {@code com._1c.g5.v8.dt.validation.marker.Marker},
 * созданного движком проверок. Неизменяемый.
 *
 * <p>Spike 2: EDT-маркеры НЕ являются Eclipse {@code IMarker} — они хранятся
 * в проприетарном BM-хранилище, доступном через {@code IMarkerManagerV2}.
 * Поле {@code markerId} содержит строковый идентификатор маркера
 * (a не {@code long} как у Eclipse {@code IMarker.getId()}).
 *
 * <p>Поле {@code checkId} — это {@code Marker.getSourceType()} (идентификатор источника/проверки,
 * например {@code BslEditor} или полное имя класса проверки), а НЕ {@code Marker.getCheckId()}.
 * Короткий код проверки ({@code Marker.getCheckId()}, например {@code undefined-variable})
 * лежит в {@code code}. {@code rawSeverity} — имя {@code MarkerSeverity} как оно пришло из EDT
 * (до сведения к error/warning/info), {@code syntaxError} — признак {@code syntaxError=true}
 * в extraInfo маркера, {@code createdAt} — время создания маркера (ISO-8601 UTC) либо {@code null}.
 */
public record CheckMarker(
        String markerId,    // строковый uuid/id EDT-маркера (НЕ Eclipse IMarker.getId(): long)
        String project,
        String path,
        int line,           // 0 если атрибут строки отсутствует
        String severity,    // "error" | "warning" | "info"
        String checkId,     // значение Marker.getSourceType() (НЕ Marker.getCheckId(), он в code)
        String source,      // "v8codestyle" | "dt.check" | "edt" | "other"
        String message,
        String issueType,   // опционально — null если недоступно
        String rawSeverity, // имя MarkerSeverity как в EDT ("ERRORS", "MAJOR", ...) либо null
        String code,        // Marker.getCheckId() — короткий код проверки либо null
        boolean syntaxError, // extraInfo "syntaxError" = "true"
        String createdAt,   // Marker.getCreatedAt() в ISO-8601 UTC либо null
        boolean stale) {    // createdAt раньше времени изменения файла: маркер мог не учесть правку

    /** Форма до появления {@code stale}: маркер считается свежим. */
    public CheckMarker(String markerId, String project, String path, int line, String severity,
                       String checkId, String source, String message, String issueType,
                       String rawSeverity, String code, boolean syntaxError, String createdAt) {
        this(markerId, project, path, line, severity, checkId, source, message, issueType,
                rawSeverity, code, syntaxError, createdAt, false);
    }

    /** Прежняя форма без честных полей: для тестов и мест, где они неизвестны. */
    public CheckMarker(String markerId, String project, String path, int line, String severity,
                       String checkId, String source, String message, String issueType) {
        this(markerId, project, path, line, severity, checkId, source, message, issueType,
                null, null, false, null, false);
    }
}
