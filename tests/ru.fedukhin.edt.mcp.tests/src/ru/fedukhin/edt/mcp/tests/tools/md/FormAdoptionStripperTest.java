package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import java.io.StringReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.xml.sax.InputSource;
import ru.fedukhin.edt.mcp.tools.md.internal.FormAdoptionStripper;

public class FormAdoptionStripperTest {
    @Test
    public void reportReferencesAreRemovedWhileTitlesAndUnrelatedPropertiesSurvive() throws Exception {
        String xml = """
                <form xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:f="urn:form">
                  <attributes/><formCommands/><parameters/><functionalOptions/>
                  <item><titleDataPath>Title</titleDataPath><footerDataPath/><handlers/><functionalOptions/></item>
                  <extInfo xsi:type="f:ReportFormExtInfo" detailsInformation="Details">
                    <reportResult/><detailsInformation/><currentVariantPresentationField/><userSettingsGroup/>
                  </extInfo>
                  <other><attributes/><reportResult>preserved</reportResult></other>
                </form>""";
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        FormAdoptionStripper.strip(doc);
        FormAdoptionStripper.strip(doc);
        for (String tag : new String[]{"functionalOptions", "footerDataPath", "handlers", "parameters",
                "formCommands", "detailsInformation", "currentVariantPresentationField", "userSettingsGroup"}) {
            assertEquals(tag, 0, doc.getElementsByTagName(tag).getLength());
        }
        assertEquals(1, doc.getElementsByTagName("attributes").getLength());
        assertEquals("preserved", doc.getElementsByTagName("reportResult").item(0).getTextContent());
        assertEquals("Title", doc.getElementsByTagName("titleDataPath").item(0).getTextContent());
        assertEquals(null, doc.getElementsByTagName("extInfo").item(0).getAttributes().getNamedItem("detailsInformation"));
    }
}
