package ru.fedukhin.edt.mcp.tests.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.After;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IToolRegistry;
import ru.fedukhin.edt.mcp.core.internal.http.BearerAuthFilter;
import ru.fedukhin.edt.mcp.core.internal.http.McpHttpService;
import ru.fedukhin.edt.mcp.core.internal.preferences.McpPreferences;
import ru.fedukhin.edt.mcp.core.internal.protocol.McpServerLifecycle;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.internal.registry.ToolRegistry;

/**
 * Вторая инстанция EDT на той же машине обязана сесть на следующий свободный порт,
 * а не упасть BindException и остаться без MCP-сервера. Раньше порт был один
 * (дефолт 3001) и вторая инстанция молча оставалась без сервера.
 */
public class McpHttpServicePortRangeTest {

    private McpHttpService svc;
    private static final int ATTEMPTS = 20;
    /** Тот же адрес, на котором слушает сервер по умолчанию ({@code McpPreferences.DEFAULT_BIND_HOST}). */
    private static final InetAddress LOOPBACK = loopback();

    private final List<ServerSocket> squatters = new ArrayList<>();

    @After
    public void down() throws Exception {
        if (svc != null) svc.stop();
        releaseSquatters();
    }

    private static InetAddress loopback() {
        try {
            return InetAddress.getByName(McpPreferences.DEFAULT_BIND_HOST);
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    private static McpHttpService service(McpPreferences prefs) {
        IToolRegistry registry = new ToolRegistry(Collections.emptyList());
        McpServerLifecycle lifecycle =
                new McpServerLifecycle(registry, new ToolSpecAdapter(null), () -> null);
        return new McpHttpService(lifecycle, new BearerAuthFilter(() -> "t"), prefs);
    }

    private static McpPreferences prefs(String nodeName, int from, int to) {
        IEclipsePreferences node = InstanceScope.INSTANCE.getNode(nodeName);
        node.putInt(McpPreferences.KEY_PORT, from);
        node.putInt(McpPreferences.KEY_PORT_RANGE_END, to);
        return new McpPreferences(node);
    }

    @Test
    public void start_takesNextFreePortWhenFirstIsBusy() throws Exception {
        assertServerSkipsBusyPrefix(1, "range1");
    }

    @Test
    public void start_skipsSeveralBusyPorts() throws Exception {
        assertServerSkipsBusyPrefix(2, "range4");
    }

    /**
     * Занимает {@code busy} подряд идущих портов сокетами самого теста, даёт серверу диапазон из этих
     * портов и ещё двух запасных и проверяет, что сервер ушёл на запасной. Точный номер не проверяется:
     * ОС на Windows выдаёт временные порты подряд, поэтому {@code base+busy} - как раз тот порт, который
     * следующим получит любой чужой процесс. Если запасные порты заняли чужие, весь прогон повторяется
     * с новой парой; не вышло за {@value #ATTEMPTS} попыток - тест пропускается, а не падает: это
     * свойство окружения, не службы.
     */
    private void assertServerSkipsBusyPrefix(int busy, String node) throws Exception {
        int base = -1;
        boolean started = false;
        for (int attempt = 0; attempt < ATTEMPTS && !started; attempt++) {
            releaseSquatters();
            base = occupyConsecutive(busy);
            if (base < 0) continue;
            svc = service(prefs("ru.fedukhin.edt.mcp.tests.http." + node, base, base + busy + 2));
            try {
                svc.start();
                started = true;
            } catch (IllegalStateException allBusy) {
                // оба запасных порта успел занять посторонний процесс: пробуем другую пару
                svc = null;
            }
        }
        assumeTrue("система не дала " + busy + " подряд идущих свободных портов с двумя запасными за "
                + ATTEMPTS + " попыток", started);

        assertTrue("сервер должен подняться, а не упасть BindException", svc.isStarted());
        assertTrue("должен занять порт после занятых " + base + ".." + (base + busy - 1) + ", было "
                + svc.getPort(), svc.getPort() >= base + busy && svc.getPort() <= base + busy + 2);
    }

    /**
     * Занимает {@code count} подряд идущих портов на 127.0.0.1 (как слушает сервер) и возвращает первый.
     * Первый порт берёт сам сокет с портом 0, поэтому между выбором и занятием нет окна для гонки.
     * {@code -1}: соседний порт занят чужим или запас выходит за 65535.
     */
    private int occupyConsecutive(int count) throws Exception {
        ServerSocket first = new ServerSocket(0, 0, LOOPBACK);
        squatters.add(first);
        int base = first.getLocalPort();
        if (base + count + 2 > 65_535) return -1;
        for (int i = 1; i < count; i++) {
            try {
                squatters.add(new ServerSocket(base + i, 0, LOOPBACK));
            } catch (java.io.IOException busy) {
                return -1;
            }
        }
        return base;
    }

    private void releaseSquatters() throws Exception {
        for (ServerSocket s : squatters) s.close();
        squatters.clear();
    }

    @Test
    public void start_failsClearlyWhenWholeRangeBusy() throws Exception {
        int base;
        try (ServerSocket probe = new ServerSocket(0)) {
            base = probe.getLocalPort();
        }
        squatters.add(new ServerSocket(base, 0, LOOPBACK));

        svc = service(prefs("ru.fedukhin.edt.mcp.tests.http.range2", base, base));
        try {
            svc.start();
            fail("ожидалась ошибка: весь диапазон занят");
        } catch (Exception e) {
            assertTrue("сообщение должно называть диапазон, было: " + e.getMessage(),
                    e.getMessage() != null && e.getMessage().contains(String.valueOf(base)));
        }
    }

    @Test
    public void start_usesRequestedPortWhenFree() throws Exception {
        int base;
        try (ServerSocket probe = new ServerSocket(0)) {
            base = probe.getLocalPort();
        }

        svc = service(prefs("ru.fedukhin.edt.mcp.tests.http.range3", base, base + 3));
        svc.start();

        assertEquals("свободный первый порт диапазона занимается как есть", base, svc.getPort());
    }
}
