package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.tools.debug.DebugPauseTool;
import ru.fedukhin.edt.mcp.tools.debug.DebugResumeTool;
import ru.fedukhin.edt.mcp.tools.debug.DebugStepTool;
import ru.fedukhin.edt.mcp.tools.debug.EvaluateTool;
import ru.fedukhin.edt.mcp.tools.debug.GetDebugStateTool;
import ru.fedukhin.edt.mcp.tools.debug.GetStackTool;
import ru.fedukhin.edt.mcp.tools.debug.GetVariablesTool;
import ru.fedukhin.edt.mcp.tools.debug.SetVariableTool;
import ru.fedukhin.edt.mcp.tools.debug.internal.DebugSession;
import ru.fedukhin.edt.mcp.tools.debug.internal.DebugSessionRegistry;
import ru.fedukhin.edt.mcp.tools.testrun.RunTestMethodTool;
import ru.fedukhin.edt.mcp.tools.testrun.RunTestsTool;

/**
 * Ключ базы для флага containsRealPersonalData: у debug-инструментов его знает серверная сессия,
 * клиент подложить не может; нет сессии — нет ключа, значит обезличиваем.
 */
public class DebugInfobaseKeyTest {

    private final DebugSessionRegistry registry = new DebugSessionRegistry();
    private final UUID id = UUID.randomUUID();
    private List<IMcpTool> tools;

    @Before public void setUp() {
        DebugSession session = mock(DebugSession.class);
        when(session.id()).thenReturn(id);
        when(session.infobase()).thenReturn("БазаСессии");
        registry.register(session);
        tools = List.of(new GetDebugStateTool(registry), new DebugStepTool(registry),
            new DebugResumeTool(registry), new DebugPauseTool(registry), new GetStackTool(registry),
            new EvaluateTool(registry, null), new GetVariablesTool(registry, null),
            new SetVariableTool(registry, null));
    }

    @Test public void keyComesFromServerSession_clientArgsIgnored() {
        for (IMcpTool t : tools) {
            assertEquals(t.name(), "БазаСессии", t.privacyInfobaseKey(Map.of(
                "debugSessionId", id.toString(), "name", "Чужая", "infobase", "Чужая", "uuid", "Чужая")));
        }
    }

    @Test public void noSession_noKey() {
        for (IMcpTool t : tools) {
            assertNull(t.name(), t.privacyInfobaseKey(Map.of("debugSessionId", UUID.randomUUID().toString())));
            assertNull(t.name(), t.privacyInfobaseKey(Map.of("debugSessionId", "не-uuid")));
            assertNull(t.name(), t.privacyInfobaseKey(Map.of("name", "Чужая")));
            assertNull(t.name(), t.privacyInfobaseKey(null));
        }
    }

    @Test public void testRunKey_isDeclaredInfobaseArgument() {
        assertEquals("База", new RunTestsTool(null, null, null, null).privacyInfobaseKey(Map.of("infobase", "База")));
        assertEquals("База", new RunTestMethodTool(null, null, null, null).privacyInfobaseKey(Map.of("infobase", "База")));
        assertNull(new RunTestsTool(null, null, null, null).privacyInfobaseKey(Map.of("name", "База")));
    }
}
