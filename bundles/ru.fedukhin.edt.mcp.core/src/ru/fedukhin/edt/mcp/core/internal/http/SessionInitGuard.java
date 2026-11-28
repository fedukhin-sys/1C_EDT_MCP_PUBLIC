package ru.fedukhin.edt.mcp.core.internal.http;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Помнит, в каких SSE-сессиях уже прошёл {@code notifications/initialized}.
 *
 * <p>После рестарта EDT клиент (Claude Code) переподключает SSE и шлёт {@code tools/list} /
 * {@code tools/call} в новую сессию, считая её инициализированной. SDK держит такой запрос
 * до {@code initialize}, и POST виснет. Сервлет досылает синтетический
 * {@code notifications/initialized}, если этот класс говорит, что сессия ещё не
 * инициализирована.
 *
 * <p>Вытеснение из LRU безопасно: повторный синтетический {@code initialized} SDK терпит.
 */
public final class SessionInitGuard {

    public static final int CAPACITY = 1024;

    private final Map<String, Boolean> initialized =
        Collections.synchronizedMap(new LinkedHashMap<String, Boolean>(64, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > CAPACITY;
            }
        });

    public boolean needsSyntheticInit(String sessionId, String method) {
        if (sessionId == null || method == null) return false;
        if ("initialize".equals(method) || "notifications/initialized".equals(method)) return false;
        return initialized.get(sessionId) == null;
    }

    public void markInitialized(String sessionId) {
        if (sessionId != null) initialized.put(sessionId, Boolean.TRUE);
    }
}
