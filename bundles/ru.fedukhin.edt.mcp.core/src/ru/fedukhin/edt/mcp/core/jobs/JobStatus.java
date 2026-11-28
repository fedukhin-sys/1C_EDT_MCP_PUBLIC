package ru.fedukhin.edt.mcp.core.jobs;

/**
 * Итог фонового задания MCP. {@link #RUNNING} — задание ещё выполняется. {@link #HUNG} — не итог: срок вышел
 * больше минуты назад, а тело не вернулось; замок базы не снят, и если тело вернётся, статус заменит настоящий итог.
 */
public enum JobStatus {
    RUNNING,
    HUNG,
    SUCCEEDED,
    FAILED,
    CANCELLED
}
