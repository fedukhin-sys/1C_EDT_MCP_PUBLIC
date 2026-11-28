package ru.fedukhin.edt.mcp.tests.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.modelcontextprotocol.spec.McpSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;

/** Предупреждение из глубины редактора метаданных доходит до ответа инструмента. */
public class ToolWarningsTest {

    private interface Body {
        Object run() throws ToolException;
    }

    private static IMcpTool tool(Body body) {
        return new IMcpTool() {
            @Override public String name() { return "t"; }
            @Override public String description() { return "t"; }
            @Override public Map<String, Object> inputSchema() {
                return Map.of("type", "object", "properties", Map.of());
            }
            @Override public Object call(Map<String, Object> args) throws ToolException { return body.run(); }
        };
    }

    private static String text(McpSchema.CallToolResult r) {
        return ((McpSchema.TextContent) r.content().get(0)).text();
    }

    @Test
    public void warning_mergedIntoMapAnswer() {
        McpSchema.CallToolResult r = new ToolSpecAdapter(null).invoke(tool(() -> {
            ToolWarnings.add("не проверено");
            ToolWarnings.add("не проверено");
            return Map.of("ok", true);
        }), Map.of());
        assertFalse(r.isError());
        assertEquals("{\"ok\":true,\"warning\":\"не проверено\"}", text(r));
    }

    @Test
    public void warning_appendedToToolsOwnWarning() {
        McpSchema.CallToolResult r = new ToolSpecAdapter(null).invoke(tool(() -> {
            ToolWarnings.add("второе");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("warning", "первое");
            return out;
        }), Map.of());
        assertEquals("{\"warning\":\"первое | второе\"}", text(r));
    }

    /** Ответ не Map: форма меняется только при наличии предупреждения, оно не пропадает. */
    @Test
    public void warning_nonMapAnswerIsWrapped() {
        McpSchema.CallToolResult r = new ToolSpecAdapter(null).invoke(tool(() -> {
            ToolWarnings.add("не проверено");
            return List.of("a");
        }), Map.of());
        assertEquals("{\"result\":[\"a\"],\"warning\":\"не проверено\"}", text(r));
    }

    @Test
    public void noWarnings_answerUntouched() {
        McpSchema.CallToolResult r = new ToolSpecAdapter(null).invoke(tool(() -> List.of("a")), Map.of());
        assertEquals("[\"a\"]", text(r));
    }

    @Test
    public void failedCall_doesNotLeakIntoNextCall() {
        ToolSpecAdapter adapter = new ToolSpecAdapter(null);
        McpSchema.CallToolResult failed = adapter.invoke(tool(() -> {
            ToolWarnings.add("от упавшего вызова");
            throw new ToolException("отказ");
        }), Map.of());
        assertTrue(failed.isError());
        assertEquals("{\"ok\":1}", text(adapter.invoke(tool(() -> Map.of("ok", 1)), Map.of())));
    }

    @Test
    public void outsideCall_addIsNoOp() {
        ToolWarnings.add("вне вызова");
        assertEquals(List.of(), ToolWarnings.end());
    }
}
