package ru.fedukhin.edt.mcp.tests.tools.bsl;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.eclipse.core.resources.IFile;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;

public class PostWriteMarkersTest {
    private static Map<String, Object> collect(long stamp, Callable<Object> check) throws Exception {
        var file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getModificationStamp()).thenReturn(11L);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("written", true);
        var method = PostWriteMarkers.class.getDeclaredMethod("collect", IFile.class, long.class, Map.class, Callable.class, java.time.Instant.class);
        method.setAccessible(true);
        method.invoke(null, file, stamp, out, check, java.time.Instant.now().plusSeconds(2));
        assertEquals(true, out.get("written"));
        return out;
    }

    @Test public void incompleteSourcesNeverReportACleanFile() throws Exception {
        var pending = collect(11, () -> Map.of("markers", List.of(), "completed", false, "modelReady", true));
        assertEquals("validationPending", pending.get("markersIncompleteReason"));
        var changed = collect(10, () -> Map.of("markers", List.of("устаревший маркер"), "completed", true, "modelReady", true));
        assertEquals(List.of(), changed.get("markers"));
        assertEquals("fileChanged", changed.get("markersIncompleteReason"));
        assertEquals("readFailed", collect(11, () -> { throw new IllegalStateException(); }).get("markersIncompleteReason"));
        Map<String, Object> missing = new LinkedHashMap<>();
        PostWriteMarkers.collect(null, missing);
        assertEquals("objectUnresolved", missing.get("markersIncompleteReason"));
    }

    @Test public void preservesPageAndDistinguishesTruncation() throws Exception {
        var page = new LinkedHashMap<String, Object>(Map.of("markers", List.of("маркер"), "modelReady", true, "completed", true));
        assertEquals(false, collect(11, () -> page).get("markersIncomplete"));
        page.put("total", 2);
        var out = collect(11, () -> page);
        assertEquals("resultLimit", out.get("markersIncompleteReason"));
        assertEquals(2L, out.get("markersTotal"));
        assertEquals(List.of("маркер"), out.get("markers"));
    }
}
