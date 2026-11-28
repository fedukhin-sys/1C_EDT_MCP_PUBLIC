package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.eclipse.core.resources.*;
import org.junit.*;
import ru.fedukhin.edt.mcp.tools.bslsem.SearchCodeTool;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

public class SearchCodeToolTest {
    private IProject project;
    private final EditorBuffers editor = org.mockito.Mockito.mock(EditorBuffers.class);
    @Before public void open() throws Exception {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject("Search83-" + UUID.randomUUID());
        project.create(null);
        project.open(null);
        add("src", "A.bsl", "Ёлка\nёлКА\nДуб");
        add("src", "B.bsl", "Ёлка");
        add("src", "Q.dcs", "&amp;Период &lt; 5");
        add("target", "Copy.bsl", "Ёлка");
        add("bin", "Copy.bsl", "Ёлка");
    }
    @After public void close() throws Exception { if (project != null && project.exists()) project.delete(true, true, null); }
    private void add(String folder, String name, String content) throws Exception {
        var dir = project.getFolder(folder);
        if (!dir.exists()) dir.create(true, true, null);
        dir.getFile(name).create(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), true, null);
        dir.getFile(name).setCharset("UTF-8", null);
    }
    private Map<String,Object> search(Map<String,Object> args) throws Exception {
        return new SearchCodeTool().search(project, args, editor, Duration.ofSeconds(10));
    }
    @Test public void cyrillicCaseInsensitive_excludesTargetAndBin() throws Exception {
        var result = search(Map.of("query","ёлка"));
        assertEquals(3, ((Number)result.get("total")).intValue());
        assertEquals(true, result.get("complete"));
    }
    @Test public void limitOffset_consistent() throws Exception {
        var result = search(Map.of("query","ёлка","limit",1,"offset",2));
        assertEquals(List.of(Map.of("path","src/B.bsl","line",1,"text","Ёлка")),result.get("matches"));
    }
    @Test public void countMode_noText() throws Exception {
        var result = search(Map.of("query","ёлка","mode","count"));
        assertEquals(List.of(),result.get("matches"));
        assertEquals(3,((Number)result.get("total")).intValue());
    }
    @Test public void xmlEntitiesDecodedOnce() throws Exception {
        var result = search(Map.of("query","&Период < 5","scope","dcs"));
        assertEquals(1,((Number)result.get("total")).intValue());
    }
    @Test public void unsavedBufferSearched() throws Exception {
        var file = project.getFile("src/A.bsl");
        org.mockito.Mockito.when(editor.read(file)).thenReturn(java.util.Optional.of(new EditorBuffers.BufferState("Из редактора",true,false)));
        assertEquals(1, ((Number)search(Map.of("query","Из редактора")).get("total")).intValue());
    }
    @Test public void xmlLineNumbersAndCdata() throws Exception {
        add("src", "Rows.form", "&#10;\n<![CDATA[\n&amp;Период\n]]> &amp;Период");
        var result = search(Map.of("query","&Период","scope","forms"));
        var rows = (List<?>)result.get("matches");
        assertEquals(1, rows.size());
        assertEquals(4, ((Map<?,?>)rows.get(0)).get("line"));
    }
    @Test public void regexLineTimeout_refused() throws Exception {
        var failure = assertThrows(ru.fedukhin.edt.mcp.core.api.ToolException.class, () ->
            new SearchCodeTool().search(project, Map.of("query","[а-я]","regex",true), editor,
                Duration.ofSeconds(10), Duration.ZERO));
        assertTrue(failure.getMessage().contains("регулярным выражением"));
    }
    @Test public void regexTimeout_cannotReportComplete() throws Exception {
        var r = new SearchCodeTool().search(project, Map.of("query","[а-я]","regex",true), editor, Duration.ZERO);
        assertEquals(false,r.get("complete"));
    }
}
