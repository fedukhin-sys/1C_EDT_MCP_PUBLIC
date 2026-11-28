package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.io.StringReader;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.xml.sax.InputSource;
import ru.fedukhin.edt.mcp.tools.md.internal.ExtendedModuleMetadata;

public class ExtendedModuleMetadataTest {
    @Test public void overrideTool_setsModuleExtended() throws Exception {
        for (var entry : java.util.Map.of("module","CommonModuleExtension", "objectModule","DocumentExtension",
                "managerModule","CatalogExtension", "recordSetModule","InformationRegisterExtension",
                "valueManagerModule","ConstantExtension").entrySet()) {
            String name = entry.getKey();
            var xml = "<root xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><objectBelonging>Adopted</objectBelonging><extension xsi:type='mdclassExtension:" + entry.getValue() + "'>"
                + "<extendedConfigurationObject>Checked</extendedConfigurationObject></extension></root>";
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            var doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            assertTrue(ExtendedModuleMetadata.mark(doc, name));
            assertEquals("Extended", doc.getElementsByTagName(name).item(0).getTextContent());
            assertFalse(ExtendedModuleMetadata.mark(doc, name));
            if ("ConstantExtension".equals(entry.getValue())) {
                assertThrows(ru.fedukhin.edt.mcp.core.api.ToolException.class, () -> ExtendedModuleMetadata.mark(doc, "objectModule"));
            }
        }
    }
}
