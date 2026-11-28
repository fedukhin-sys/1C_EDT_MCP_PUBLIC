package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import ru.fedukhin.edt.mcp.tools.infobase.GetAgentLogTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;

public class GetAgentLogToolTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void readsOnlyFileReportedByRequestedConnection() throws Exception {
        var registry = mock(InfobaseRegistry.class);
        var ref = mock(InfobaseReference.class);
        var other = mock(InfobaseReference.class);
        when(registry.unique("A")).thenReturn(ref);
        when(registry.unique("B")).thenReturn(other);
        var associations = mock(IInfobaseAssociationManager.class);
        when(associations.getAssociation(any(InfobaseReference.class))).thenReturn(Optional.empty());
        var ops = mock(ThickClientOps.class);
        var path = temp.newFile().toPath();
        Files.writeString(path, "операция A\nконтакт agent@example.com\n/N \"ИмяСеанса\"\npassword=pass1\n"
            + "{\"access_token\":\"token1\"}\nDBUID=ЛогинБазы;Usr=ИмяПриложения;\nАктивны сеансы:\n\nУчастникТеста\n");
        when(ops.existingAgentLog(null, ref)).thenReturn(path);
        var tool = new GetAgentLogTool(registry, associations, ops);
        assertTrue(tool.returnsInfobaseData());
        assertNull(tool.privacyInfobaseKey(Map.of("name", "B")));
        assertEquals(List.of("операция A"), tool.call(Map.of("infobase", "A", "grep", "ОПЕРАЦИЯ")).get("lines"));
        for (String hidden : List.of("agent@example.com", "ИмяСеанса", "pass1", "token1", "ЛогинБазы", "ИмяПриложения", "УчастникТеста")) {
            assertEquals(List.of(), tool.call(Map.of("infobase", "A", "grep", hidden)).get("lines"));
        }
        assertEquals(false, tool.call(Map.of("infobase", "B")).get("available"));
        assertEquals(List.of(), tool.call(Map.of("infobase", "A", "sinceMs", Long.MAX_VALUE)).get("lines"));
        Files.writeString(path, "Активны сеансы:\n" + " ".repeat(1024 * 1024) + "\nСкрытаяСтрока\n");
        assertEquals(List.of(), tool.call(Map.of("infobase", "A", "grep", "СкрытаяСтрока")).get("lines"));
        Files.writeString(path, "\ufeffСобытие агента\nUsr=Кириллица;\n",
            java.nio.charset.StandardCharsets.UTF_16LE);
        assertEquals(List.of("Событие агента"), tool.call(Map.of("infobase", "A", "grep", "событие")).get("lines"));
        assertEquals(List.of(), tool.call(Map.of("infobase", "A", "grep", "Кириллица")).get("lines"));
        Files.writeString(path, "DETAIL: Key (_fld1)=(Иванов\n!ENTRY mock 1 0 2026-11-27 12:00:00.000\nИван Иванович)");
        assertFalse(tool.call(Map.of("infobase", "A")).toString().contains("Иван"));
        assertEquals(List.of(), tool.call(Map.of("infobase", "A", "grep", "Иван")).get("lines"));
        Files.delete(path);
        assertEquals(false, tool.call(Map.of("infobase", "A")).get("available"));
    }
}
