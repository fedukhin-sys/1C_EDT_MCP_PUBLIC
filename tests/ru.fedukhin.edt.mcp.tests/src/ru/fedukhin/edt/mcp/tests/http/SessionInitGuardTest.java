package ru.fedukhin.edt.mcp.tests.http;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.internal.http.HttpBodies;
import ru.fedukhin.edt.mcp.core.internal.http.SessionInitGuard;

public class SessionInitGuardTest {

    @Test
    public void newSession_toolsCall_needsInit() {
        assertTrue(new SessionInitGuard().needsSyntheticInit("s1", "tools/call"));
        assertTrue(new SessionInitGuard().needsSyntheticInit("s1", "tools/list"));
    }

    @Test
    public void initializeRequest_doesNotNeedInit() {
        assertFalse(new SessionInitGuard().needsSyntheticInit("s1", "initialize"));
    }

    @Test
    public void afterInitializedNotification_doesNotNeedInit() {
        SessionInitGuard g = new SessionInitGuard();
        assertFalse(g.needsSyntheticInit("s1", "notifications/initialized"));
        g.markInitialized("s1");
        assertFalse(g.needsSyntheticInit("s1", "tools/call"));
        assertTrue("другая сессия не затронута", g.needsSyntheticInit("s2", "tools/call"));
    }

    @Test
    public void normalHandshake_neverSynthetic() {
        SessionInitGuard g = new SessionInitGuard();
        assertFalse(g.needsSyntheticInit("s1", "initialize"));
        assertFalse(g.needsSyntheticInit("s1", "notifications/initialized"));
        g.markInitialized("s1");
        assertFalse(g.needsSyntheticInit("s1", "tools/list"));
        assertFalse(g.needsSyntheticInit("s1", "tools/call"));
    }

    @Test
    public void noSessionOrNoMethod_neverSynthetic() {
        SessionInitGuard g = new SessionInitGuard();
        assertFalse(g.needsSyntheticInit(null, "tools/call"));
        assertFalse(g.needsSyntheticInit("s1", null));
    }

    @Test
    public void lruEvictsOldest() {
        SessionInitGuard g = new SessionInitGuard();
        for (int i = 0; i <= SessionInitGuard.CAPACITY; i++) g.markInitialized("s" + i);
        assertTrue("самая старая вытеснена", g.needsSyntheticInit("s0", "tools/call"));
        assertFalse(g.needsSyntheticInit("s1", "tools/call"));
        assertFalse(g.needsSyntheticInit("s" + SessionInitGuard.CAPACITY, "tools/call"));
    }

    @Test
    public void oversizedBody_413() throws Exception {
        try {
            HttpBodies.read(new ByteArrayInputStream(new byte[11]), 10);
            fail("ожидалось HttpBodies.TooLargeException");
        } catch (HttpBodies.TooLargeException expected) {
            // 413 отдаёт сервлет
        }
        assertEquals(10, HttpBodies.read(new ByteArrayInputStream(new byte[10]), 10).length);
        assertEquals("предел 64 МиБ", 64L * 1024 * 1024, HttpBodies.MAX_BODY_BYTES);
    }

    @Test
    public void charset_utf8WhenNoHeaderOrTextPlain() {
        assertEquals(StandardCharsets.UTF_8, HttpBodies.charsetOf(null));
        assertEquals(StandardCharsets.UTF_8, HttpBodies.charsetOf("text/plain"));
        assertEquals(StandardCharsets.UTF_8, HttpBodies.charsetOf("application/json"));
        assertEquals(StandardCharsets.UTF_8, HttpBodies.charsetOf("application/json; charset=utf-8"));
        assertEquals(StandardCharsets.ISO_8859_1, HttpBodies.charsetOf("text/plain; charset=ISO-8859-1"));
        assertEquals("неизвестная кодировка", StandardCharsets.UTF_8, HttpBodies.charsetOf("text/plain; charset=nope"));
    }

    @Test
    public void parse_methodAndIdInOnePass() throws Exception {
        HttpBodies.Parsed p = HttpBodies.parse(
            "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\",\"params\":{\"a\":[1,{\"id\":9}]}}");
        assertEquals("tools/list", p.method);
        assertEquals("7", p.idJson);
        assertTrue(p.rpc);
        assertEquals("\"abc\"", HttpBodies.parse("{\"id\":\"abc\",\"method\":\"x\"}").idJson);
        assertEquals("null", HttpBodies.parse("{\"method\":\"x\"}").idJson);
    }

    @Test
    public void parse_clientResponseIsRpcWithoutMethod() throws Exception {
        HttpBodies.Parsed p = HttpBodies.parse("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
        assertNull(p.method);
        assertTrue(p.rpc);
    }

    @Test
    public void parse_validJsonButNotRpc() throws Exception {
        assertFalse(HttpBodies.parse("[1,2]").rpc);
        assertFalse(HttpBodies.parse("42").rpc);
        assertFalse(HttpBodies.parse("{\"foo\":1}").rpc);
    }

    @Test
    public void parse_brokenOrEmptyJson_isParseException() throws Exception {
        for (String bad : new String[] {"{\"jsonrpc\":\"2.0\",", "", "   ", "{\"a\":"}) {
            try {
                HttpBodies.parse(bad);
                fail("ожидалось ParseException для: '" + bad + "'");
            } catch (HttpBodies.ParseException expected) {
                // сервлет отдаёт 400 / -32700
            }
        }
    }

    @Test
    public void parse_tooDeep_isLimitsNotParseError() throws Exception {
        StringBuilder sb = new StringBuilder("{\"method\":\"x\",\"params\":");
        for (int i = 0; i < 2000; i++) sb.append('[');
        for (int i = 0; i < 2000; i++) sb.append(']');
        sb.append('}');
        try {
            HttpBodies.parse(sb.toString());
            fail("ожидалось LimitsException");
        } catch (HttpBodies.LimitsException expected) {
            // 400 / -32600, не -32700
        }
    }

    @Test
    public void errorJson_isReadableJsonRpcWithoutStack() throws Exception {
        String j = HttpBodies.errorJson(-32700, "Parse error");
        assertTrue(j, j.contains("\"jsonrpc\":\"2.0\""));
        assertTrue(j, j.contains("\"code\":-32700"));
        assertTrue(j, j.contains("\"id\":null"));
        assertFalse(j, j.contains("stackTrace"));
        assertTrue(HttpBodies.errorJson(-32600, "x", "7").contains("\"id\":7"));
    }

    @Test
    public void syntheticInitialized_isNotification() throws Exception {
        String s = new String(HttpBodies.SYNTHETIC_INITIALIZED, StandardCharsets.UTF_8);
        assertEquals("notifications/initialized", HttpBodies.parse(s).method);
        assertFalse("у уведомления нет id", s.contains("\"id\""));
        assertArrayEquals(HttpBodies.SYNTHETIC_INITIALIZED, s.getBytes(StandardCharsets.UTF_8));
    }
}
