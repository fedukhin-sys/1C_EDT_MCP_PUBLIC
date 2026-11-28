package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.w3c.dom.Document;
import ru.fedukhin.edt.mcp.tools.md.CheckBorrowedFormFreshnessTool;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

public class BorrowedFormFreshnessTest {
    private static Document xml(String text) throws Exception {
        return XmlFiles.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void replacedOrRemovedForm_changesIdentity() throws Exception {
        var base = xml("<root uuid='parent'><forms uuid='form'><name>Форма</name></forms></root>").getDocumentElement();
        var ext = xml("<root extendedConfigurationObject='parent'><objectBelonging>Adopted</objectBelonging>"
                + "<forms extendedConfigurationObject='form'><name>Форма</name><objectBelonging>Adopted</objectBelonging></forms></root>").getDocumentElement();
        assertTrue(CheckBorrowedFormFreshnessTool.sameIdentity(base, ext, "Форма"));
        ((org.w3c.dom.Element) base.getElementsByTagName("forms").item(0)).setAttribute("uuid", "replacement");
        assertFalse(CheckBorrowedFormFreshnessTool.sameIdentity(base, ext, "Форма"));
        assertFalse(CheckBorrowedFormFreshnessTool.sameIdentity(base, ext, "Удаленная"));
        base.setAttribute("uuid", "newOwner");
        assertFalse(CheckBorrowedFormFreshnessTool.sameIdentity(base, ext, null));
    }

    @Test public void changedCaptionDiffersButIndentationDoesNot() throws Exception {
        var base = xml("<form><items><name>Дата</name></items></form>");
        var copy = xml("<form>\n  <items><name>Дата</name></items>\n</form>");
        assertTrue(XmlFiles.sameContent(base, copy));
        copy.getElementsByTagName("name").item(0).setTextContent("ДатаДокумента");
        assertFalse(XmlFiles.sameContent(base, copy));
    }
}
