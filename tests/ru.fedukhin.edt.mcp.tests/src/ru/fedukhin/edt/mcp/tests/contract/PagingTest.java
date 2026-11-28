package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;

public class PagingTest {
    @Test public void limitOverMax_clamped() throws Exception {
        var page = Paging.of(Map.of("limit", 10), 1, 2).page("values", List.of(4, 5, 6));
        assertEquals(List.of(4, 5), page.get("values"));
        assertEquals(3, page.get("total"));
        assertEquals(2, page.get("nextOffset"));
    }

    @Test public void offsetPastEnd_empty() throws Exception {
        var page = Paging.of(Map.of("offset", Integer.MAX_VALUE), 100, 1000).page("values", List.of(4));
        assertEquals(List.of(), page.get("values"));
        assertNull(page.get("nextOffset"));
        assertEquals(1, page.get("total"));
    }

    @Test public void invalidBoundsRefused() {
        assertThrows(ToolException.class, () -> Paging.of(Map.of("limit", 0), 100, 1000));
        assertThrows(ToolException.class, () -> Paging.of(Map.of("offset", -1), 100, 1000));
        assertThrows(ToolException.class, () -> Paging.of(Map.of("offset", 2.5), 100, 1000));
    }
}
