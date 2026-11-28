package ru.fedukhin.edt.mcp.tests.tools.quality;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerBaselines;

public class MarkerBaselinesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static CheckMarker marker(String id, int line, String message, boolean syntax) {
        return new CheckMarker(id,"P","src/CommonModules/M/Module.bsl",line,syntax ? "error" : "warning",
            syntax ? "BslEditor" : "Style","edt",message,null,syntax ? "ERRORS" : "MINOR",
            syntax ? "syntax-error" : "style",syntax,null);
    }

    @Test public void lineShiftWhitespaceAndMarkerIdDoNotMakeNewButExtraDuplicateDoes() throws Exception {
        var dir = temp.newFolder().toPath();
        MarkerBaselines.save(dir,List.of(marker("a",3,"Длинная строка",false),marker("b",4,"Старое",false)));
        var a = marker("c",13," Длинная   строка ",false);
        var b = marker("d",14,"Длинная строка",false);
        var delta = MarkerBaselines.compare(dir,List.of(a,b));
        assertEquals(1,delta.added());
        assertEquals(1,delta.fixed());
        assertEquals(List.of(b),delta.visible());
        assertTrue(delta.ageSeconds()>=0);
    }

    @Test public void existingCompileBlockerRemainsVisible() throws Exception {
        var dir = temp.newFolder().toPath();
        var blocker = marker("x",1,"Ожидается имя переменной",true);
        MarkerBaselines.save(dir,List.of(blocker));
        var delta = MarkerBaselines.compare(dir,List.of(blocker));
        assertEquals(0,delta.added());
        assertEquals(List.of(blocker),delta.visible());
    }

    @Test public void missingOrInvalidSnapshotIsRefusedAndCapPreservesOldSnapshot() throws Exception {
        var dir = temp.newFolder().toPath();
        assertThrows(ToolException.class,()->MarkerBaselines.compare(dir,List.of()));
        var m = marker("x",1,"Пример",false);
        MarkerBaselines.save(dir,List.of(m));
        assertThrows(ToolException.class,()->MarkerBaselines.save(dir,java.util.Collections.nCopies(MarkerBaselines.MAX_MARKERS,m)));
        assertEquals(0,MarkerBaselines.compare(dir,List.of(m)).added());
        Files.writeString(dir.resolve(".mcp/marker-baseline.json"),"{\"version\":33}");
        assertThrows(ToolException.class,()->MarkerBaselines.compare(dir,List.of()));
    }
}
