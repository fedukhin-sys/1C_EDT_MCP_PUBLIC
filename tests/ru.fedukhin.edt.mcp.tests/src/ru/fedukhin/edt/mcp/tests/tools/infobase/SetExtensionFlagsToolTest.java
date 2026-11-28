package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.SetExtensionFlagsTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseExtensionSettings;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

public class SetExtensionFlagsToolTest {
    @Test public void nonLocalServerRequiresConfirmationBeforeOpeningSession() throws Exception {
        var registry = mock(InfobaseRegistry.class);
        var ref = mock(InfobaseReference.class);
        var server = mock(ServerConnectionString.class);
        when(ref.getConnectionString()).thenReturn(server);
        when(server.getServer()).thenReturn("central.example:1541");
        when(registry.unique("A")).thenReturn(ref);
        var tool = new SetExtensionFlagsTool(new InfobaseExtensionSettings(registry, null, null, null, null, null));
        ToolException error = assertThrows(ToolException.class, () ->
            tool.call(Map.of("infobase", "A", "extension", "Ext", "active", true)));
        assertTrue(error.getMessage().contains("confirmNonLocal"));
    }

    @Test public void omittedFlagsStayAbsentAndFalseIsPreserved() throws Exception {
        var service = mock(InfobaseExtensionSettings.class);
        var tool = new SetExtensionFlagsTool(service);
        tool.call(Map.of("infobase", "A", "extension", "Ext", "safeMode", false));
        verify(service).set("set_extension_flags", "A", "Ext", false, null, null, false);
        assertThrows(ToolException.class, () ->
            tool.call(Map.of("infobase", "A", "extension", "Ext", "safeMode", "false")));
        verifyNoMoreInteractions(service);
    }
}
