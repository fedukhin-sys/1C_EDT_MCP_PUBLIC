package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRights;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRightsEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

public class SetRoleRightsToolTest {
    @Test public void writesObjectAndRight() throws Exception {
        var doc = XmlFiles.read(new ByteArrayInputStream(RoleRights.bytes(RoleRights.minimalXml())));
        var edit = RoleRightsEditor.apply(doc, "Subsystem.Доставка", Set.of("View"),
                Map.of("View", true), null, false);
        assertTrue(edit.changed());
        assertEquals(1, edit.rights());
        assertEquals(0, edit.conditions());
        assertEquals("Subsystem.Доставка", doc.getElementsByTagNameNS(RoleRights.NAMESPACE, "name").item(0).getTextContent());
        assertEquals("View", doc.getElementsByTagNameNS(RoleRights.NAMESPACE, "name").item(1).getTextContent());
        assertFalse(RoleRightsEditor.apply(doc, "Subsystem.Доставка", Set.of("View"),
                Map.of("View", true), null, false).changed());
    }

    @Test public void unknownRight_refused() throws Exception {
        var doc = XmlFiles.read(new ByteArrayInputStream(RoleRights.bytes(RoleRights.minimalXml())));
        byte[] before = XmlFiles.serialize(doc);
        assertThrows(ToolException.class, () -> RoleRightsEditor.apply(doc, "Subsystem.Доставка",
                Set.of("View"), Map.of("View", true, "Read", true), null, true));
        assertArrayEquals(before, XmlFiles.serialize(doc));
    }

    @Test public void patchPreservesRlsAndRejectsInvalidConditionBeforeGrant() throws Exception {
        var original = new RoleRights.Grant("Catalog.Товары", List.of("Read"), Map.of("Read", "ГДЕ Истина"));
        var doc = XmlFiles.read(new ByteArrayInputStream(RoleRights.bytes(RoleRights.toXml(List.of(original)))));
        var rights = Set.of("View", "Read");
        byte[] before = XmlFiles.serialize(doc);
        assertThrows(ToolException.class, () -> RoleRightsEditor.apply(doc, original.object(), rights,
                Map.of("View", true, "Read", true), Map.of("View", "ГДЕ Истина"), true));
        assertArrayEquals(before, XmlFiles.serialize(doc));
        RoleRightsEditor.apply(doc, original.object(), rights, Map.of("View", true), null, null);
        assertEquals("ГДЕ Истина", doc.getElementsByTagNameNS(RoleRights.NAMESPACE, "condition").item(0).getTextContent());
        var update = RoleRightsEditor.apply(doc, original.object(), rights, Map.of("Read", true),
                Map.of("Read", "ГДЕ Ложь"), null);
        assertEquals(1, update.conditions());
        assertEquals("ГДЕ Ложь", doc.getElementsByTagNameNS(RoleRights.NAMESPACE, "condition").item(0).getTextContent());
    }
    @Test public void taskAndJournalSupportReadRestrictions() throws Exception {
        var doc = XmlFiles.read(new ByteArrayInputStream(RoleRights.bytes(RoleRights.minimalXml())));
        for (String fqn : List.of("Task.Задача", "DocumentJournal.Взаимодействия")) {
            assertEquals(1, RoleRightsEditor.apply(doc, fqn, Set.of("Read"), Map.of("Read", true),
                    Map.of("Read", "ГДЕ Истина"), null).conditions());
        }
    }
}
