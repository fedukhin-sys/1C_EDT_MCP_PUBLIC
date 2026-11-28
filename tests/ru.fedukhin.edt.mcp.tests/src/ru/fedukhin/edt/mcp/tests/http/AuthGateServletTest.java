package ru.fedukhin.edt.mcp.tests.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.internal.http.AuthGateServlet;
import ru.fedukhin.edt.mcp.core.internal.http.BearerAuthFilter;
import ru.fedukhin.edt.mcp.core.internal.http.HttpBodies;

/** Логика шлюза с фейковым делегатом: транспорт SDK под tycho не поднимается. */
public class AuthGateServletTest {

    private static final long LIMIT = 100;

    /** Запоминает вызовы: метод JSON-RPC из тела и сами объекты запроса и ответа. */
    private static final class FakeDelegate extends HttpServlet {
        private static final long serialVersionUID = 1L;
        final List<String> methods = new ArrayList<>();
        final List<HttpServletRequest> reqs = new ArrayList<>();
        final List<HttpServletResponse> resps = new ArrayList<>();
        /** Статус по методу JSON-RPC; по умолчанию 200. */
        final Map<String, Integer> statusByMethod = new HashMap<>();
        String errorBody = "";
        transient IOException ioFailure;
        transient ServletException servletFailure;

        @Override
        public void service(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
            if (ioFailure != null) throw ioFailure;
            if (servletFailure != null) throw servletFailure;
            reqs.add(req);
            resps.add(resp);
            String m = "GET";
            if (!"GET".equals(req.getMethod())) {
                String body = new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                m = HttpBodies.parse(body).method;
            }
            methods.add(m);
            Integer st = statusByMethod.get(m);
            if (st != null) {
                resp.setStatus(st);
                resp.getWriter().write(errorBody);
                resp.getWriter().flush();
            }
        }
    }

    private final HttpServletRequest req = mock(HttpServletRequest.class);
    private final HttpServletResponse resp = mock(HttpServletResponse.class);
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();
    private final FakeDelegate delegate = new FakeDelegate();
    private final AuthGateServlet servlet =
        new AuthGateServlet(delegate, new BearerAuthFilter(() -> "tok"), LIMIT);

    @Test public void foreignOriginIsRejectedBeforeTheSdkReceivesTheRequest() throws Exception {
        for (var origins : List.of(
                List.of("https://example.org"), List.of("null"), List.of("http://localhost:"),
                List.of("http://localhost:70000"), List.of("https://localhost", "https://localhost"))) {
            when(req.getHeaders("Origin")).thenReturn(java.util.Collections.enumeration(origins));
            call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}");
        }
        verify(resp, org.mockito.Mockito.times(5)).setStatus(403);
        assertTrue(delegate.methods.isEmpty());
    }

    @Test public void localOriginAndNonBrowserRequestsReachTheSdk() throws Exception {
        for (var origins : List.of(List.<String>of(), List.of("http://localhost:6274"),
                List.of("https://127.0.0.1"), List.of("http://[::1]:3001"))) {
            when(req.getHeaders("Origin")).thenReturn(java.util.Collections.enumeration(origins));
            call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}");
        }
        assertEquals(4, java.util.Collections.frequency(delegate.methods, "ping"));
    }

    @Before
    public void setUp() throws Exception {
        when(resp.getOutputStream()).thenReturn(new ServletOutputStream() {
            @Override public void write(int b) { written.write(b); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener(WriteListener l) { }
        });
        when(req.getHeader("Authorization")).thenReturn("Bearer tok");
        when(req.getMethod()).thenReturn("POST");
        when(req.getParameter("sessionId")).thenReturn("s1");
        when(req.getContentLengthLong()).thenReturn(-1L);
    }

    private static ServletInputStream stream(byte[] b) {
        ByteArrayInputStream in = new ByteArrayInputStream(b);
        return new ServletInputStream() {
            @Override public int read() { return in.read(); }
            @Override public int read(byte[] buf, int off, int len) { return in.read(buf, off, len); }
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener l) { }
        };
    }

    private void call(String json) throws IOException, ServletException {
        when(req.getInputStream()).thenReturn(stream(json.getBytes(StandardCharsets.UTF_8)));
        servlet.service(req, resp);
    }

    private String out() {
        return new String(written.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    public void noToken_bodyNeverRead() throws Exception {
        when(req.getHeader("Authorization")).thenReturn(null);
        servlet.service(req, resp);
        verify(req, never()).getInputStream();
        verify(resp).setStatus(401);
        assertTrue(delegate.methods.isEmpty());
    }

    @Test
    public void syntheticInitComesBeforeOriginal_andOnlyOnce() throws Exception {
        call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        assertEquals(List.of("notifications/initialized", "tools/list"), delegate.methods);
        call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
        assertEquals(List.of("notifications/initialized", "tools/list", "tools/list"), delegate.methods);
    }

    @Test
    public void normalHandshake_noSynthetic() throws Exception {
        call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");
        call("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"x\",\"arguments\":{}}}");
        assertEquals(List.of("initialize", "notifications/initialized", "tools/call"), delegate.methods);
    }

    @Test
    public void notFound_doesNotMarkSession() throws Exception {
        delegate.statusByMethod.put("notifications/initialized", 404);
        delegate.errorBody = "{\"stackTrace\":[]}";
        call("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        verify(resp).setStatus(404);
        assertFalse("тело делегата не доходит до клиента", out().contains("stackTrace"));
        written.reset();
        call("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/list\"}");
        // метки нет: синтетическая инициализация снова первой и снова 404, исходный запрос не доходит
        assertEquals(List.of("notifications/initialized", "notifications/initialized"), delegate.methods);
        assertTrue(out(), out().contains("\"id\":5"));
        assertFalse(out(), out().contains("stackTrace"));
    }

    @Test
    public void error500_causeNotLeaked_idEchoed() throws Exception {
        delegate.statusByMethod.put("tools/call", 500);
        delegate.errorBody = "{\"cause\":{\"stackTrace\":[1]}}";
        call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");
        call("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        written.reset();
        call("{\"jsonrpc\":\"2.0\",\"id\":\"q\",\"method\":\"tools/call\",\"params\":{\"name\":\"x\"}}");
        verify(resp).setStatus(500);
        assertTrue(out(), out().contains("\"id\":\"q\"") && out().contains("-32603"));
        assertFalse(out(), out().contains("stackTrace"));
    }

    private void assertInvalidParams(String json, String id) throws Exception {
        call(json);
        verify(resp).setStatus(400);
        assertTrue(out(), out().contains("-32602"));
        assertTrue(out(), out().contains("\"id\":" + id));
        assertFalse("битый запрос не доходит до SDK", delegate.methods.contains("tools/call"));
    }

    @Test
    public void toolsCallArgumentsNotObject_400_32602() throws Exception {
        assertInvalidParams("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"p\",\"arguments\":\"s\"}}", "7");
    }

    @Test
    public void toolsCallWithoutParams_400_32602() throws Exception {
        assertInvalidParams("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\"}", "8");
    }

    @Test
    public void toolsCallWithoutName_400_32602() throws Exception {
        assertInvalidParams("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\","
            + "\"params\":{\"arguments\":{}}}", "9");
    }

    @Test
    public void toolsCallParamsNotObject_400_32602() throws Exception {
        assertInvalidParams("{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":[1]}", "10");
    }

    @Test
    public void toolsCallValidShapes_reachDelegate() throws Exception {
        call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"a\"}}");
        call("{\"params\":{\"arguments\":null,\"name\":\"a\"},\"id\":2,\"method\":\"tools/call\"}");
        assertEquals(2, delegate.methods.stream().filter("tools/call"::equals).count());
    }

    @Test
    public void oversizedByContentLength_413_bodyNotRead() throws Exception {
        when(req.getContentLengthLong()).thenReturn(LIMIT + 1);
        servlet.service(req, resp);
        verify(resp).setStatus(413);
        verify(req, never()).getInputStream();
        assertTrue(delegate.methods.isEmpty());
    }

    @Test
    public void oversizedChunked_413Status() throws Exception {
        when(req.getInputStream()).thenReturn(stream(new byte[(int) LIMIT + 1]));
        servlet.service(req, resp);
        verify(resp).setStatus(413);
        assertTrue(out(), out().contains("\"id\":null"));
        assertTrue(delegate.methods.isEmpty());
    }

    @Test
    public void brokenJson_400_32700() throws Exception {
        call("{\"jsonrpc\":");
        verify(resp).setStatus(400);
        assertTrue(out(), out().contains("-32700"));
        assertTrue(delegate.methods.isEmpty());
    }

    @Test
    public void validJsonNotRpc_400_32600() throws Exception {
        call("[1,2]");
        verify(resp).setStatus(400);
        assertTrue(out(), out().contains("-32600"));
        assertTrue(delegate.methods.isEmpty());
    }

    @Test
    public void get_bypassesBuffer() throws Exception {
        when(req.getMethod()).thenReturn("GET");
        servlet.service(req, resp);
        assertEquals(1, delegate.reqs.size());
        assertSame(req, delegate.reqs.get(0));
        assertSame(resp, delegate.resps.get(0));
        verify(req, never()).getInputStream();
    }

    /** F8: контролируемые исключения делегата — тот же JSON-RPC ответ, что и RuntimeException, без текста причины. */
    @Test
    public void delegateIOException_500_jsonRpc() throws Exception {
        delegate.ioFailure = new IOException("секрет транспорта");
        call("{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"initialize\"}");
        verify(resp).setStatus(500);
        assertTrue(out(), out().contains("-32603") && out().contains("\"id\":11"));
        assertFalse(out(), out().contains("секрет транспорта"));
    }

    @Test
    public void delegateServletException_500_jsonRpc() throws Exception {
        delegate.servletFailure = new ServletException("секрет транспорта");
        call("{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"initialize\"}");
        verify(resp).setStatus(500);
        assertTrue(out(), out().contains("-32603") && out().contains("\"id\":12"));
        assertFalse(out(), out().contains("секрет транспорта"));
    }

    /** F11: хранилище секретов не готово — запрос не проходит (fail-closed), ответ понятный, не трасса Jetty. */
    @Test
    public void tokenStoreNotReady_503_requestNotPassed() throws Exception {
        AuthGateServlet gate = new AuthGateServlet(delegate, new BearerAuthFilter(() -> {
            throw new IllegalStateException("хранилище не готово");
        }), LIMIT);
        when(req.getInputStream()).thenReturn(stream("{}".getBytes(StandardCharsets.UTF_8)));

        gate.service(req, resp);

        verify(resp).setStatus(503);
        assertTrue(out(), out().contains("-32603"));
        assertTrue(delegate.methods.isEmpty());
    }
}
