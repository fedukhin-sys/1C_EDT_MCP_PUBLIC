package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com._1c.g5.designer.ssh.client.IDesignerSession;
import com._1c.g5.designer.ssh.client.operation.IDesignerOperation;
import com._1c.g5.designer.ssh.client.operation.IExtensionProperties;
import com._1c.g5.designer.ssh.client.operation.ISetExtensionPropertiesStep;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ExtensionProtections;

public class ExtensionProtectionsTest {
    private static final String NAME = "ПроверкаФлагов";
    private final IDesignerSession session = mock(IDesignerSession.class, RETURNS_DEEP_STUBS);
    @SuppressWarnings("unchecked")
    private final IDesignerOperation<List<IExtensionProperties>> read = mock(IDesignerOperation.class);

    @Before public void readNamedExtension() {
        var select = session.extensions().properties().get();
        doReturn(read).when(select).extension(NAME);
    }

    private ISetExtensionPropertiesStep writer() {
        var select = session.extensions().properties().set();
        ISetExtensionPropertiesStep write = mock(ISetExtensionPropertiesStep.class);
        when(write.safeMode(false)).thenReturn(write);
        when(write.unsafeActionProtection(false)).thenReturn(write);
        doReturn(write).when(select).extension(NAME);
        return write;
    }

    private IExtensionProperties state(String name, boolean safe, boolean protection) {
        IExtensionProperties result = mock(IExtensionProperties.class);
        when(result.getName()).thenReturn(name);
        when(result.isSafeMode()).thenReturn(safe);
        when(result.isUnsafeActionProtected()).thenReturn(protection);
        return result;
    }

    @Test public void alreadyClearSkipsWrite() throws Exception {
        var properties = session.extensions().properties();
        var clear = List.of(state(NAME, false, false));
        when(read.exec()).thenReturn(clear);
        ExtensionProtections.clearAndVerify(session, NAME);
        verify(properties, never()).set();
    }

    @Test public void setsBothAndVerifiesByName() throws Exception {
        var protectedState = List.of(state(NAME, false, true));
        var clear = List.of(state(NAME, false, false));
        when(read.exec()).thenReturn(protectedState).thenReturn(clear);
        ISetExtensionPropertiesStep write = writer();
        ExtensionProtections.clearAndVerify(session, NAME);
        verify(write).safeMode(false);
        verify(write).unsafeActionProtection(false);
        verify(write).exec();
        verifyNoMoreInteractions(write);
        verify(read, times(2)).exec();
    }

    @Test public void missingOrForeignExtensionIsNeverWritten() throws Exception {
        var properties = session.extensions().properties();
        var foreign = List.of(state("Другое", true, true));
        when(read.exec()).thenReturn(List.of()).thenReturn(foreign);
        assertThrows(IllegalStateException.class, () -> ExtensionProtections.clearAndVerify(session, NAME));
        assertThrows(IllegalStateException.class, () -> ExtensionProtections.clearAndVerify(session, NAME));
        verify(properties, never()).set();
    }

    @Test public void onlyGivenFlagChanges() throws Exception {
        var old = state(NAME, true, true);
        var updated = state(NAME, true, true);
        when(updated.isActive()).thenReturn(true);
        when(read.exec()).thenReturn(List.of(old)).thenReturn(List.of(updated));
        var write = writer();
        assertEquals(updated, ExtensionProtections.setAndVerify(session, NAME, null, null, true));
        verify(write).active(true);
        verify(write).exec();
        verifyNoMoreInteractions(write);
    }

    @Test public void incompleteReadbackFails() throws Exception {
        var protectedState = List.of(state(NAME, true, false));
        when(read.exec()).thenReturn(protectedState);
        writer();
        assertThrows(IllegalStateException.class, () -> ExtensionProtections.clearAndVerify(session, NAME));
    }
}
