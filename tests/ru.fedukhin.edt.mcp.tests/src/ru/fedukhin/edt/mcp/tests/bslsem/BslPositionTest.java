package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslPosition;

public class BslPositionTest {
    @Test public void coordinatesUseEditorLinesAndUtf16() throws Exception {
        String text = "Ж\r\n😀Б\rГ\n";
        assertEquals(text.indexOf('Б'), BslPosition.offset(text, 2, 3));
        assertEquals(text.indexOf('Г'), BslPosition.offset(text, 3, 1));
        assertEquals(text.length(), BslPosition.offset(text, 4, 1));
        assertThrows(ToolException.class, () -> BslPosition.offset(text, 2, 5));
        assertThrows(ToolException.class, () -> BslPosition.offset(text, 5, 1));
    }
}
