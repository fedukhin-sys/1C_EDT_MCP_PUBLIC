package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.internal.protocol.JsonSchemaExtras;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.internal.registry.ToolRegistry;

public class ToolAnnotationsTest {
    @Test public void flagsAndOrderReachProtocol() throws Exception {
        var tools = new ArrayList<IMcpTool>();
        for (var tool : ToolRegistryReader.readAll()) {
            assertTrue(tool.name + " " + tool.unavailableReason, tool.live());
            tools.add(tool.instance);
        }
        Collections.reverse(tools);
        var registry = new ToolRegistry(tools);
        var actual = registry.tools().stream().map(IMcpTool::name).toList();
        assertEquals(actual.stream().sorted().toList(), actual);
        var adapter = new ToolSpecAdapter(null);
        var read = adapter.adapt(registry.byName("list_projects").orElseThrow()).tool().annotations();
        assertNotNull(read);
        assertEquals(Boolean.TRUE, read.readOnlyHint());
        assertEquals(Boolean.FALSE, read.destructiveHint());
        var restore = adapter.adapt(registry.byName("restore_infobase_from_dt").orElseThrow()).tool().annotations();
        assertEquals(Boolean.FALSE, restore.readOnlyHint());
        assertEquals(Boolean.TRUE, restore.destructiveHint());
    }

    @Test public void simpleRootSchemasAndDocumentedEffectParameters() throws Exception {
        var mapper = JsonSchemaExtras.createMapper();
        var adapter = new ToolSpecAdapter(null);
        var missing = new ArrayList<String>();
        for (var t : ToolRegistryReader.readAll()) {
            assertTrue(t.name, t.live());
            var raw = mapper.readTree(mapper.writeValueAsString(adapter.adapt(t.instance).tool().inputSchema()));
            assertFalse(t.name, raw.has("oneOf") || raw.has("anyOf"));
            assertFalse(t.name, raw.has("required") && raw.get("required").isEmpty());
            raw.path("properties").fields().forEachRemaining(e -> {
                var key = e.getKey();
                String description = e.getValue().path("description").asText();
                if (description.isBlank() || description.length() > 80) missing.add(t.name + "." + key);
            });
        }
        assertEquals(java.util.List.of(), missing);
    }
}
