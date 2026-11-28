package ru.fedukhin.edt.mcp.core.internal.http;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Шлюз перед транспортом SDK: токен, разбор тела POST, досылка {@code notifications/initialized}
 * в сессию без {@code initialize} (после рестарта EDT клиент считает сессию живой) и читаемые
 * ошибки вместо сериализованных исключений.
 */
public class AuthGateServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private final HttpServlet delegate;
    private final BearerAuthFilter authFilter;
    private final SessionInitGuard guard = new SessionInitGuard();

    private final long maxBody;

    public AuthGateServlet(HttpServlet delegate, BearerAuthFilter authFilter) {
        this(delegate, authFilter, HttpBodies.MAX_BODY_BYTES);
    }

    /** Предел тела параметром ради тестов: 64 МиБ в юните не выделить. */
    public AuthGateServlet(HttpServlet delegate, BearerAuthFilter authFilter, long maxBody) {
        this.delegate = delegate;
        this.authFilter = authFilter;
        this.maxBody = maxBody;
    }

    @Override public void init(ServletConfig cfg) throws ServletException {
        super.init(cfg);
        delegate.init(cfg);
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        if (!LocalOrigin.allows(req.getHeaders("Origin"))) {
            HttpBodies.writeError(resp, HttpServletResponse.SC_FORBIDDEN, -32000,
                    "Origin запрещён: для браузерных запросов нужен локальный HTTP(S) origin");
            return;
        }
        AtomicBoolean passed = new AtomicBoolean(false);
        authFilter.doFilter(req, resp, (ServletRequest r, ServletResponse p) -> passed.set(true));
        if (!passed.get()) return;
        if (!"POST".equals(req.getMethod())) {
            delegate.service(req, resp);
            return;
        }
        servicePost(req, resp);
    }

    private void servicePost(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        if (req.getContentLengthLong() > maxBody) {
            tooLarge(resp);
            return;
        }
        byte[] bytes;
        try {
            bytes = HttpBodies.read(req.getInputStream(), maxBody);
        } catch (HttpBodies.TooLargeException e) {
            tooLarge(resp);   // chunked: длины заранее нет
            return;
        }
        Charset charset = HttpBodies.charsetOf(req.getContentType());
        HttpBodies.Parsed msg;
        try {
            msg = HttpBodies.parse(new String(bytes, charset));
        } catch (HttpBodies.LimitsException e) {
            HttpBodies.writeError(resp, 400, -32600, "Invalid Request: " + e.getMessage());
            return;
        } catch (IOException e) {
            // JSON-RPC 2.0: -32700 Parse error, HTTP 400 (SDK отвечал 500 с трассой)
            HttpBodies.writeError(resp, 400, -32700, "Parse error: тело запроса не является JSON");
            return;
        }
        if (!msg.rpc) {
            HttpBodies.writeError(resp, 400, -32600, "Invalid Request: не сообщение JSON-RPC", msg.idJson);
            return;
        }
        if (msg.invalidParams != null) {
            // JSON-RPC 2.0: неверные параметры = -32602. Раньше битый tools/call доходил до SDK,
            // тот падал на разборе и отвечал 500 / -32603; теперь отказ формирует сам шлюз.
            HttpBodies.writeError(resp, 400, -32602, "Invalid params: " + msg.invalidParams, msg.idJson);
            return;
        }
        String method = msg.method;
        String sessionId = req.getParameter("sessionId");
        try {
            if (guard.needsSyntheticInit(sessionId, method)) {
                Buffered init = new Buffered(resp);
                delegate.service(new Replay(req, HttpBodies.SYNTHETIC_INITIALIZED, StandardCharsets.UTF_8), init);
                if (init.status() >= 400) {
                    init.flushTo(resp, msg.idJson);
                    return;
                }
                guard.markInitialized(sessionId);
            }
            Buffered out = new Buffered(resp);
            delegate.service(new Replay(req, bytes, charset), out);
            if ("notifications/initialized".equals(method) && out.status() < 400) {
                guard.markInitialized(sessionId);
            }
            out.flushTo(resp, msg.idJson);
        } catch (RuntimeException | ServletException | IOException e) {
            org.eclipse.core.runtime.Platform.getLog(AuthGateServlet.class).log(
                org.eclipse.core.runtime.Status.error("MCP POST: необработанная ошибка транспорта", e));
            if (!resp.isCommitted()) {
                HttpBodies.writeError(resp, 500, -32603, HttpBodies.messageFor(500), msg.idJson);
            }
        }
    }

    private static void tooLarge(HttpServletResponse resp) throws IOException {
        HttpBodies.writeError(resp, 413, HttpBodies.rpcCodeFor(413), HttpBodies.messageFor(413));
    }

    @Override public void destroy() {
        delegate.destroy();
        super.destroy();
    }

    /** Запрос с уже прочитанным телом: SDK читает его повторно. */
    private static final class Replay extends HttpServletRequestWrapper {
        private final byte[] body;
        private final Charset charset;

        Replay(HttpServletRequest req, byte[] body, Charset charset) {
            super(req);
            this.body = body;
            this.charset = charset;
        }

        @Override public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener l) { throw new IllegalStateException(); }
            };
        }

        @Override public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(new ByteArrayInputStream(body), charset));
        }

        @Override public String getCharacterEncoding() { return charset.name(); }
        @Override public int getContentLength() { return body.length; }
        @Override public long getContentLengthLong() { return body.length; }
    }

    /**
     * Буфер ответа делегата. Успешный ответ переносится как есть; ошибка (статус 400 и выше)
     * заменяется читаемым JSON-RPC: SDK пишет в тело сериализованное исключение со stackTrace.
     * Ответ на синтетическое уведомление в клиента не идёт.
     */
    private static final class Buffered extends HttpServletResponseWrapper {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private int status = HttpServletResponse.SC_OK;
        private PrintWriter writer;

        Buffered(HttpServletResponse resp) { super(resp); }

        int status() { return status; }

        @Override public void setStatus(int sc) { status = sc; }
        @Override public void sendError(int sc) { status = sc; }
        @Override public void sendError(int sc, String msg) { status = sc; }
        @Override public void setContentLength(int len) { /* длину ставит flushTo */ }
        @Override public void setContentLengthLong(long len) { /* длину ставит flushTo */ }
        @Override public void flushBuffer() { /* ничего не уходит до flushTo */ }
        @Override public boolean isCommitted() { return false; }
        @Override public int getStatus() { return status; }

        @Override public ServletOutputStream getOutputStream() {
            return new ServletOutputStream() {
                @Override public void write(int b) { buf.write(b); }
                @Override public void write(byte[] b, int off, int len) { buf.write(b, off, len); }
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener l) { throw new IllegalStateException(); }
            };
        }

        @Override public PrintWriter getWriter() {
            if (writer == null) writer = new PrintWriter(new OutputStreamWriter(buf, StandardCharsets.UTF_8));
            return writer;
        }

        void flushTo(HttpServletResponse real, String idJson) throws IOException {
            if (writer != null) writer.flush();
            if (status >= 500) {
                // SDK ловит исключение сам и кладёт его в тело; клиенту текст не уходит, причина остаётся в журнале
                String text = new String(buf.toByteArray(), StandardCharsets.UTF_8);
                org.eclipse.core.runtime.Platform.getLog(AuthGateServlet.class).log(
                    org.eclipse.core.runtime.Status.error("MCP POST: транспорт ответил " + status + ": "
                        + (text.length() > 4000 ? text.substring(0, 4000) + "..." : text)));
            }
            if (status >= 400) {
                HttpBodies.writeError(real, status, HttpBodies.rpcCodeFor(status), HttpBodies.messageFor(status), idJson);
                return;
            }
            real.setStatus(status);
            if (buf.size() > 0) {
                real.setContentLength(buf.size());
                real.getOutputStream().write(buf.toByteArray());
            }
        }
    }
}
