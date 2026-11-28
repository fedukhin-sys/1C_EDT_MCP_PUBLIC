package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;

import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.privacy.IPrivacyFilter;

/** Проверяет, что ToolSpecAdapter пропускает результат через IPrivacyFilter только когда инструмент помечен returnsInfobaseData(). */
public class ToolSpecAdapterRedactionTest {

    @Test public void privacyAppliedBeforeGuard() {
        var filter = new RecordingFilter();
        var tool = new FakeTool(true) {
            @Override public Object call(Map<String, Object> args) { return "Я".repeat(300_000); }
        };
        var result = new ToolSpecAdapter(filter).invoke(tool, Map.of());
        assertTrue(filter.called);
        assertFalse(result.isError());
        assertTrue(result.content().toString().contains("REDACTED"));
    }

    @Test public void oversizeRefusedWithRangeHint_andBoundaryUnchanged() {
        for (int length : new int[] {255_998, 255_999}) {
            var tool = new FakeTool(false) {
                @Override public String name() { return "read_module"; }
                @Override public Object call(Map<String, Object> args) { return "Ж".repeat(length); }
            };
            var result = new ToolSpecAdapter(null).invoke(tool, Map.of());
            var body = ((io.modelcontextprotocol.spec.McpSchema.TextContent)result.content().get(0)).text();
            assertEquals(length == 255_999, result.isError());
            if (result.isError()) {
                assertTrue(body.contains("startLine"));
                assertTrue(body.length() < 500);
            } else assertEquals(length + 2, body.length());
        }
    }


    private static class RecordingFilter implements IPrivacyFilter {
        boolean called = false;

        @Override
        public Object redact(String toolName, String infobaseKey, Object result) {
            called = true;
            return "REDACTED";
        }
    }

    private static class FakeTool implements IMcpTool {
        private final boolean sensitive;

        FakeTool(boolean sensitive) {
            this.sensitive = sensitive;
        }

        @Override public String name() { return "x"; }
        @Override public String description() { return "d"; }
        @Override public Map<String, Object> inputSchema() { return Map.of("type", "object"); }
        @Override public Object call(Map<String, Object> args) throws ToolException { return "RAW"; }
        @Override public boolean returnsInfobaseData() { return sensitive; }
    }

    private enum Reason { MODAL_DIALOG }

    @Test public void diagnosisKeepsWindowTitlePrivateInBothRepresentations() {
        var adapter = new ToolSpecAdapter(new RecordingFilter());
        var tool = new FakeTool(true) {
            @Override public Object call(Map<String, Object> args) throws ToolException {
                throw new ru.fedukhin.edt.mcp.core.api.InfobaseTextToolException("Окно: ", "Секретное имя")
                    .withDiagnosis(Reason.MODAL_DIALOG).withPrefix("Тест: ");
            }
        };
        var result = adapter.invoke(tool, Map.of());
        assertTrue(result.isError());
        var structured = (Map<?, ?>) result.structuredContent();
        assertEquals("modal_dialog", structured.get("diagnosis"));
        assertFalse(structured.toString().contains("Секретное имя"));
        assertFalse(result.content().toString().contains("Секретное имя"));
        assertTrue(result.content().toString().contains("modal_dialog"));
    }

    @Test
    public void sensitiveToolResultIsRedacted() {
        RecordingFilter recording = new RecordingFilter();
        ToolSpecAdapter adapter = new ToolSpecAdapter(recording);

        Object result = adapter.applyPrivacy(new FakeTool(true), Map.of(), "RAW");

        assertEquals("REDACTED", result);
        assertTrue(recording.called);
    }

    /** Инструмент с данными ИБ и схемой без {@code name}: приём аргументов по схеме. */
    private static class DebugLikeTool extends FakeTool {
        boolean called = false;
        Map<String, Object> seen;

        DebugLikeTool() { super(true); }

        @Override public Map<String, Object> inputSchema() {
            return Map.of("type", "object", "properties", Map.of(
                "variable", Map.of("type", "string"), "flag", Map.of("type", "boolean")));
        }

        @Override public Object call(Map<String, Object> args) throws ToolException {
            called = true;
            seen = args;
            return "RAW";
        }
    }

    @Test
    public void unknownArg_doesNotDisablePrivacy() {
        // посторонний `name` «безопасной» базы не должен доходить до privacyInfobaseKey:
        // вызов отклоняется до tool.call, а текст отказа идёт через маскирование ошибок
        RecordingFilter recording = new RecordingFilter();
        ToolSpecAdapter adapter = new ToolSpecAdapter(recording);
        DebugLikeTool tool = new DebugLikeTool();

        io.modelcontextprotocol.spec.McpSchema.CallToolResult res =
            adapter.invoke(tool, Map.of("name", "safe-base", "variable", "x"));

        assertTrue(res.isError());
        assertFalse("инструмент не должен вызываться", tool.called);
        assertFalse(recording.called);
        String text = ((io.modelcontextprotocol.spec.McpSchema.TextContent) res.content().get(0)).text();
        assertTrue(text, text.contains("неизвестный аргумент 'name'"));
    }

    @Test
    public void declaredArgs_reachToolCoerced() {
        RecordingFilter recording = new RecordingFilter();
        ToolSpecAdapter adapter = new ToolSpecAdapter(recording);
        DebugLikeTool tool = new DebugLikeTool();

        io.modelcontextprotocol.spec.McpSchema.CallToolResult res =
            adapter.invoke(tool, Map.of("variable", "x", "flag", "false"));

        assertFalse(res.isError());
        assertTrue(tool.called);
        assertEquals("строка \"false\" приходит инструменту уже Boolean", Boolean.FALSE, tool.seen.get("flag"));
        assertTrue(recording.called);
    }

    @Test
    public void nonSensitiveToolResultPassesThrough() {
        RecordingFilter recording = new RecordingFilter();
        ToolSpecAdapter adapter = new ToolSpecAdapter(recording);

        Object result = adapter.applyPrivacy(new FakeTool(false), Map.of(), "RAW");

        assertEquals("RAW", result);
        assertFalse(recording.called);
    }
}
