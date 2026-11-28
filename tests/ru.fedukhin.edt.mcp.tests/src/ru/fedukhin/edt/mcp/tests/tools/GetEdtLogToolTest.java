package ru.fedukhin.edt.mcp.tests.tools;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.edt.workspace.GetEdtLogTool;

public class GetEdtLogToolTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private GetEdtLogTool log(String text) throws Exception {
        Path path = temp.newFile().toPath();
        Files.writeString(path, text);
        return new GetEdtLogTool(() -> path);
    }

    @Test public void selectsMatchingLinesInEntryOrderAndResetsAtSessionBoundary() throws Exception {
        var tool = log("!SESSION ...\r\narguments\r\n!ENTRY plugin 4 0 2020-01-01 00:00:00.000\r\n"
            + "!MESSAGE Поиск старый\r\n!ENTRY plugin 4 0 2026-11-26 08:00:00.000\r\n"
            + "!MESSAGE Поиск первый\r\nПоиск второй\r\nПоиск третий\r\n"
            + "!SUBENTRY 1 plugin 2 0 2026-11-26 08:00:01.000\r\n!MESSAGE Поиск предупреждение\r\n"
            + "!SESSION ...\r\nПоиск вне записи\r\n");
        var result = tool.call(Map.of("sinceMs", 1700000000000L, "severity", "error",
            "grep", "поиск", "maxLines", 2));
        assertEquals(List.of("Поиск второй", "Поиск третий"), result.get("lines"));
        assertEquals(true, result.get("truncated"));
    }

    @Test public void protectsCredentialsAndPersonalDataBeforeSearching() throws Exception {
        var tool = log("!ENTRY plugin 1 0 2026-01-01 00:00:00.000\n"
            + "!MESSAGE data test@example.com /Psecret\nAuthorization: Bearer sensitive\n"
            + "!MESSAGE /N \"ТестовыйПользователь\" /Psecret\npassword=hidden1\n{\"access_token\":\"hidden2\"}\n"
            + "C:\\Users\\profile123\\work\nSUsr=СлужебноеИмя;SPwd=test\nАктивны сеансы:\n\nПерсональныйТест\n");
        assertTrue(tool.returnsInfobaseData());
        assertNull(tool.privacyInfobaseKey(Map.of("name", "чужая база")));
        assertTrue(tool.call(Map.of()).toString().contains("!MESSAGE data"));
        for (String secret : List.of("test@example.com", "secret", "sensitive", "ТестовыйПользователь",
                "hidden1", "hidden2", "profile123", "СлужебноеИмя", "ПерсональныйТест")) {
            assertEquals(List.of(), tool.call(Map.of("grep", secret)).get("lines"));
        }
    }

    @Test public void databaseDetailIsHiddenAcrossLinesUntilNextEntry() throws Exception {
        for (String start : List.of("DETAIL: Key (_fld1)=(Иванов",
                "ПОДРОБНОСТИ: Ошибочная строка содержит (Иванов")) {
            var tool = log("!ENTRY plugin 4 0 2026-11-27 12:00:00.000\n!MESSAGE " + start
                + "\n\nИван Иванович) already exists.\n!ENTRY plugin 1 0 2026-11-27 12:00:01.000\n!MESSAGE готово\n");
            var result = tool.call(Map.of()).toString();
            assertFalse(result.contains("Иван"));
            assertTrue(result.contains("готово"));
            assertEquals(List.of(), tool.call(Map.of("grep", "Иван")).get("lines"));
        }
    }

    @Test public void skipsPartialEntryAtWindowBoundary() throws Exception {
        var tool = log("!ENTRY plugin 4 0 2023-01-01 00:00:00.000\n" + "щ".repeat(530000)
            + "\nunknown continuation\n!ENTRY plugin 1 0 2026-01-01 00:00:00.000\n!MESSAGE конец\n");
        var result = tool.call(Map.of());
        assertEquals(List.of("!ENTRY plugin 1 0 2026-01-01 00:00:00.000", "!MESSAGE конец"), result.get("lines"));
        assertEquals(true, result.get("truncated"));
    }

    @Test public void rejectsInvalidBounds() throws Exception {
        var tool = log("");
        for (var args : List.<Map<String,Object>>of(Map.of("maxLines", 0), Map.of("sinceMs", -1),
                Map.of("maxLines", 1.5), Map.of("grep", true), Map.of("severity", 42))) {
            assertThrows(ToolException.class, () -> tool.call(args));
        }
    }
}
