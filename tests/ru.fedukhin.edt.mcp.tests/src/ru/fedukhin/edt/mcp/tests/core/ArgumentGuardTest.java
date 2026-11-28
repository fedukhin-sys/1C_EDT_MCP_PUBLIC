package ru.fedukhin.edt.mcp.tests.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.protocol.ArgumentGuard;

/** Страж аргументов: отказ на неизвестное имя и приведение типов по схеме (T68, A1, A26). */
public class ArgumentGuardTest {

    private static Map<String, Object> prop(String type) {
        return Map.of("type", type);
    }

    private static Map<String, Object> schema(Object... nameType) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (int i = 0; i < nameType.length; i += 2) {
            props.put((String) nameType[i], prop((String) nameType[i + 1]));
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", props);
        return s;
    }

    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    public void unknown_toolHintIsAppendedOnlyForKnownNames() {
        Map<String, Object> s = schema("project", "string");
        try {
            ArgumentGuard.check(s, args("project", "P", "synonym", "x", "other", "y"),
                n -> "synonym".equals(n) ? "задайте через set_md_property" : null);
            fail("ожидался отказ");
        } catch (ToolException e) {
            String m = e.getMessage();
            assertTrue(m, m.contains("задайте через set_md_property"));
            assertEquals(m, m.indexOf("set_md_property"), m.lastIndexOf("set_md_property"));
            assertTrue(m, m.contains("Ничего не выполнено"));
        }
    }

    @Test
    public void unknown_refusedWithHint() {
        Map<String, Object> s = schema("project", "string", "validate", "boolean");
        try {
            ArgumentGuard.check(s, args("project", "P", "validat", true));
            fail("ожидался отказ");
        } catch (ToolException e) {
            String m = e.getMessage();
            assertTrue(m, m.contains("неизвестный аргумент 'validat'"));
            assertTrue(m, m.contains("возможно 'validate'"));
            assertTrue(m, m.contains("допустимые: project, validate"));
        }
    }

    @Test
    public void unknown_withoutNearName_hasNoHint() {
        try {
            ArgumentGuard.check(schema("project", "string"), args("zzzzzzzz", 1));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertFalse(e.getMessage(), e.getMessage().contains("возможно"));
        }
    }

    @Test
    public void unknown_rawInputIsEscapedAndTruncated() {
        String evil = "a\nb\u0000" + "x".repeat(200);
        try {
            ArgumentGuard.check(schema("project", "string"), args(evil, 1));
            fail("ожидался отказ");
        } catch (ToolException e) {
            String m = e.getMessage();
            assertFalse(m, m.contains("\n"));
            assertFalse(m, m.contains("\u0000"));
            assertTrue(m, m.length() < 400);
        }
    }

    @Test
    public void declared_passes() throws Exception {
        ArgumentGuard.check(schema("project", "string", "validate", "boolean"),
            args("project", "P", "validate", true));
    }

    @Test
    public void additionalTrue_passes() throws Exception {
        Map<String, Object> s = schema("project", "string");
        s.put("additionalProperties", true);
        ArgumentGuard.check(s, args("anything", 1));
    }

    @Test
    public void schemaWithoutProperties_passes() throws Exception {
        ArgumentGuard.check(Map.of("type", "object"), args("anything", 1));
        ArgumentGuard.check(null, args("anything", 1));
    }

    @Test
    public void oneOfRoot_usesRootProperties() throws Exception {
        Map<String, Object> s = schema("name", "string", "uuid", "string");
        s.put("oneOf", List.of(Map.of("required", List.of("name")), Map.of("required", List.of("uuid"))));
        ArgumentGuard.check(s, args("name", "ib"));
        try {
            ArgumentGuard.check(s, args("nam", "ib"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("возможно 'name'"));
        }
    }

    @Test
    public void aliasedArgument_stillAccepted() throws Exception {
        // служебный алиас объявлен в properties рядом с основным именем: остаётся допустимым
        Map<String, Object> s = schema("module", "string", "modulePath", "string");
        Map<String, Object> prepared = ArgumentGuard.prepare(s, args("modulePath", "x"));
        assertEquals("x", prepared.get("modulePath"));
    }

    @Test
    public void booleanStringTrue_coerced() throws Exception {
        Map<String, Object> in = args("flag", "true", "off", "FALSE");
        Map<String, Object> out = ArgumentGuard.prepare(schema("flag", "boolean", "off", "boolean"), in);
        assertEquals(Boolean.TRUE, out.get("flag"));
        assertEquals(Boolean.FALSE, out.get("off"));
        assertEquals("исходная карта не меняется", "true", in.get("flag"));
        assertNotSame(in, out);
    }

    @Test
    public void booleanStringOther_refused() {
        for (String bad : new String[] {"yes", "1", "", "ложь"}) {
            try {
                ArgumentGuard.prepare(schema("flag", "boolean"), args("flag", bad));
                fail("ожидался отказ для '" + bad + "'");
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("'flag'"));
            }
        }
    }

    @Test
    public void integerString_coerced() throws Exception {
        Map<String, Object> out = ArgumentGuard.prepare(schema("n", "integer", "w", "integer"),
            args("n", " 42 ", "w", 7.0));
        assertEquals(42, out.get("n"));
        assertEquals(7, out.get("w"));
    }

    @Test
    public void fractionForInteger_refused() {
        for (Object bad : new Object[] {5.5, "5.5", "abc", Boolean.TRUE}) {
            try {
                ArgumentGuard.prepare(schema("n", "integer"), args("n", bad));
                fail("ожидался отказ для " + bad);
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("'n'"));
            }
        }
    }

    @Test
    public void emptyString_isPresent() throws Exception {
        Map<String, Object> out = ArgumentGuard.prepare(schema("s", "string"), args("s", ""));
        assertTrue("пустая строка — переданное значение", out.containsKey("s"));
        assertEquals("", out.get("s"));
    }

    @Test
    public void emptyStringForInteger_refusedNotMissing() {
        try {
            ArgumentGuard.prepare(schema("n", "integer"), args("n", ""));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("'n'"));
        }
    }

    @Test
    public void stringTyped_numberBecomesString() throws Exception {
        assertEquals("12", ArgumentGuard.prepare(schema("s", "string"), args("s", 12)).get("s"));
    }

    @Test
    public void untypedAndNullValues_untouched() throws Exception {
        Map<String, Object> s = schema("a", "array", "o", "object", "n", "string");
        Map<String, Object> in = args("a", List.of(1), "o", Map.of("k", 1), "n", null);
        Map<String, Object> out = ArgumentGuard.prepare(s, in);
        assertSame(in.get("a"), out.get("a"));
        assertTrue(out.containsKey("n"));
        assertEquals(null, out.get("n"));
    }
}
