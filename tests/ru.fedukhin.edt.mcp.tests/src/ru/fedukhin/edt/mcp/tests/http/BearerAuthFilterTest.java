package ru.fedukhin.edt.mcp.tests.http;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.internal.http.BearerAuthFilter;

public class BearerAuthFilterTest {

    private final HttpServletRequest req = mock(HttpServletRequest.class);
    private final HttpServletResponse resp = mock(HttpServletResponse.class);
    private final FilterChain chain = mock(FilterChain.class);
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();

    @Before
    public void captureBody() throws Exception {
        when(resp.getOutputStream()).thenReturn(new ServletOutputStream() {
            @Override public void write(int b) { written.write(b); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener(WriteListener l) { }
        });
    }

    /** 401 несёт читаемое JSON-RPC тело, Content-Type и WWW-Authenticate. */
    private void verify401() {
        verify(resp).setStatus(401);
        verify(resp).setContentType("application/json");
        verify(resp).setHeader("WWW-Authenticate", "Bearer");
        String body = new String(written.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(body, body.contains("\"error\"") && body.contains("Unauthorized"));
        assertFalse(body, body.contains("stackTrace"));
    }

    @Test
    public void missingHeader_returns401() throws Exception {
        when(req.getHeader("Authorization")).thenReturn(null);
        new BearerAuthFilter(() -> "good-token").doFilter(req, resp, chain);
        verify401();
        verify(chain, never()).doFilter(req, resp);
    }

    @Test
    public void wrongScheme_returns401() throws Exception {
        when(req.getHeader("Authorization")).thenReturn("Basic xyz");
        new BearerAuthFilter(() -> "good-token").doFilter(req, resp, chain);
        verify401();
    }

    @Test
    public void wrongToken_returns401() throws Exception {
        when(req.getHeader("Authorization")).thenReturn("Bearer bad");
        new BearerAuthFilter(() -> "good-token").doFilter(req, resp, chain);
        verify401();
    }

    @Test
    public void correctToken_passes() throws Exception {
        when(req.getHeader("Authorization")).thenReturn("Bearer good-token");
        new BearerAuthFilter(() -> "good-token").doFilter(req, resp, chain);
        verify(chain, times(1)).doFilter(req, resp);
        verify(resp, never()).setStatus(anyInt());
    }
}
