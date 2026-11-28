package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.SetInfobaseClusterFlagsTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ClusterFlags;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

public class SetInfobaseClusterFlagsToolTest {

    private final InfobaseRegistry registry = mock(InfobaseRegistry.class);
    private final ClusterFlags flags = mock(ClusterFlags.class);
    private final ThickClientOps ops = mock(ThickClientOps.class);
    private final InfobaseReference ib = mock(InfobaseReference.class);
    private final SetInfobaseClusterFlagsTool tool = new SetInfobaseClusterFlagsTool(registry, flags, ops);

    private void server() {
        when(ib.getConnectionString()).thenReturn(mock(ServerConnectionString.class));
        when(ib.getName()).thenReturn("Demo");
        when(registry.findByName("Demo")).thenReturn(Optional.of(ib));
    }

    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> args = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) args.put((String) kv[i], kv[i + 1]);
        return args;
    }

    private static ClusterFlags.Change change(Boolean before, boolean after) {
        return new ClusterFlags.Change(Optional.ofNullable(before), after);
    }

    /** Явный инструмент: без единого флага нет «значения по умолчанию», вызов отказывает и ничего не трогает. */
    @Test
    public void noFlag_refused_noImplicitDefault() throws Exception {
        server();
        try {
            tool.call(args("infobase", "Demo"));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("хотя бы один флаг"));
        }
        verifyZeroInteractions(flags);
    }

    @Test
    public void infobaseRequired() {
        try {
            tool.call(args("scheduledJobsDenied", true));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("infobase"));
        }
    }

    @Test
    public void unknownInfobase_refused() {
        when(registry.findByName("Нет")).thenReturn(Optional.empty());
        try {
            tool.call(args("infobase", "Нет", "scheduledJobsDenied", true));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not found"));
        }
    }

    @Test
    public void fileInfobase_refused() throws Exception {
        when(ib.getConnectionString()).thenReturn(mock(FileConnectionString.class));
        when(registry.findByName("Demo")).thenReturn(Optional.of(ib));
        try {
            tool.call(args("infobase", "Demo", "sessionsDenied", true));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не серверная"));
        }
        verifyZeroInteractions(flags);
    }

    @Test
    public void onlyTheRequestedFlag_isTouched_andStateIsReportedAsConfirmed() throws Exception {
        server();
        when(flags.setScheduledJobsDenied(eq(ib), eq(true), any())).thenReturn(change(false, true));

        Map<String, Object> out = tool.call(args("infobase", "Demo", "scheduledJobsDenied", true));

        assertEquals(true, out.get("scheduledJobsDenied"));
        assertEquals(false, out.get("scheduledJobsDeniedBefore"));
        assertEquals(true, out.get("scheduledJobsDeniedChanged"));
        assertFalse(out.containsKey("sessionsDenied"));
        verify(flags, never()).setSessionsDenied(any(), anyBoolean(), any());
    }

    @Test
    public void bothFlags_andAllowingIsExplicitFalse() throws Exception {
        server();
        when(flags.setScheduledJobsDenied(eq(ib), eq(false), any())).thenReturn(change(true, false));
        when(flags.setSessionsDenied(eq(ib), eq(true), any())).thenReturn(change(null, true));

        Map<String, Object> out = tool.call(args("infobase", "Demo", "scheduledJobsDenied", false,
            "sessionsDenied", true));

        assertEquals(false, out.get("scheduledJobsDenied"));
        assertEquals(true, out.get("sessionsDenied"));
        assertEquals(null, out.get("sessionsDeniedBefore"));
        assertEquals(true, out.get("sessionsDeniedChanged"));
    }

    /** Источник учётки один — настройки доступа EDT; новых параметров с паролем у инструмента нет. */
    @Test
    public void usesSavedEdtCredentials_andSchemaHasNoPasswordField() throws Exception {
        server();
        when(ops.credentials(ib)).thenReturn(new ThickClientOps.Credentials("Админ", "пароль-из-EDT"));
        when(flags.setScheduledJobsDenied(eq(ib), eq(true), any())).thenReturn(change(false, true));

        tool.call(args("infobase", "Demo", "scheduledJobsDenied", true));

        ArgumentCaptor<ClusterFlags.Access> access = ArgumentCaptor.forClass(ClusterFlags.Access.class);
        verify(flags).setScheduledJobsDenied(eq(ib), eq(true), access.capture());
        assertEquals("Админ", access.getValue().infobaseUser());
        assertEquals("пароль-из-EDT", access.getValue().infobasePassword());
        String schema = String.valueOf(tool.inputSchema());
        assertFalse(schema, schema.toLowerCase().contains("password"));
    }

    @Test
    public void secondFlagFails_firstStateIsNamed() throws Exception {
        server();
        when(flags.setScheduledJobsDenied(eq(ib), eq(true), any())).thenReturn(change(false, true));
        when(flags.setSessionsDenied(eq(ib), eq(true), any())).thenThrow(new ToolException("rac не ответил"));

        try {
            tool.call(args("infobase", "Demo", "scheduledJobsDenied", true, "sessionsDenied", true));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("rac не ответил"));
            assertTrue(e.getMessage(), e.getMessage().contains("scheduledJobsDenied уже установлен"));
        }
    }

    @Test
    public void rasUnavailable_refusedWithoutWorkaround() throws Exception {
        server();
        when(flags.setScheduledJobsDenied(eq(ib), eq(true), any()))
            .thenThrow(new ToolException("ras недоступен на srv:2545; запустите ras вручную"));

        try {
            tool.call(args("infobase", "Demo", "scheduledJobsDenied", true));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ras недоступен на srv:2545"));
            assertFalse(e.getMessage(), e.getMessage().contains("lockScheduledJobs"));
        }
    }
}
