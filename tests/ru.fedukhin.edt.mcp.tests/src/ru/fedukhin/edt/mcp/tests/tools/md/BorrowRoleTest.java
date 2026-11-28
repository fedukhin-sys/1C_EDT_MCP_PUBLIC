package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertThrows;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.w3c.dom.Element;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectBorrower;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

public class BorrowRoleTest {
    private static Element object(String attributes, String contents) throws Exception {
        String xml = "<md:Role xmlns:md='http://g5.1c.ru/v8/dt/metadata/mdclass' " + attributes + ">"
                + "<name>Проверка</name>" + contents + "</md:Role>";
        return XmlFiles.read(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }

    @Test public void rightsExtended() throws Exception {
        var base = object("uuid='base'", "");
        var result = object("uuid='ext' extendedConfigurationObject='base'", "<objectBelonging>Adopted</objectBelonging>"
                + "<extension><rights>Extended</rights></extension>");
        MdObjectBorrower.verifyNativeAdoption(base, result);
        result.getElementsByTagName("rights").item(0).setTextContent("Unchecked");
        assertThrows(ToolException.class, () -> MdObjectBorrower.verifyNativeAdoption(base, result));
    }
}
