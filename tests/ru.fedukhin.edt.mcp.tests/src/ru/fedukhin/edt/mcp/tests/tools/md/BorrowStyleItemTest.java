package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertThrows;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.w3c.dom.Element;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectBorrower;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

public class BorrowStyleItemTest {
    private static Element object(String attributes, String contents) throws Exception {
        String xml = "<md:StyleItem xmlns:md='http://g5.1c.ru/v8/dt/metadata/mdclass' " + attributes + ">"
                + "<name>Проверка</name>" + contents + "</md:StyleItem>";
        return XmlFiles.read(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }

    @Test public void typeChecked() throws Exception {
        var base = object("uuid='base'", "<type>Font</type>");
        var result = object("uuid='ext' extendedConfigurationObject='base'", "<objectBelonging>Adopted</objectBelonging>"
                + "<extension><type>Checked</type></extension><type>Font</type>");
        MdObjectBorrower.verifyNativeAdoption(base, result);
        result.getElementsByTagName("type").item(0).setTextContent("Unchecked");
        assertThrows(ToolException.class, () -> MdObjectBorrower.verifyNativeAdoption(base, result));
        result.getElementsByTagName("type").item(0).setTextContent("Checked");
        result.getElementsByTagName("type").item(1).setTextContent("Color");
        assertThrows(ToolException.class, () -> MdObjectBorrower.verifyNativeAdoption(base, result));
    }
}
