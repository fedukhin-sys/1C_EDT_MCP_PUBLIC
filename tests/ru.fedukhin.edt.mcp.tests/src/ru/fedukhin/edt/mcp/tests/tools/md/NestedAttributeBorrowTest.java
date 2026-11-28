package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;

import java.io.StringReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.NestedAdoption;

public class NestedAttributeBorrowTest {
    private static Element root(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader(xml))).getDocumentElement();
    }

    @Test public void typeExtension() throws Exception {
        var source = root("""
                <object><tabularSections uuid="section"><producedTypes><rowType typeId="base" valueTypeId="value"/></producedTypes>
                <name>Строки</name><attributes uuid="attr"><name>Цена</name><type><types>Number</types>
                <numberQualifiers><precision>12</precision><scale>2</scale></numberQualifiers>
                </type></attributes></tabularSections></object>
                """);
        var target = root("<object/>");
        var chain = NestedAdoption.sources(source, "DataProcessor.Тест.TabularSection.Строки.Attribute.Цена".split("\\."));
        var first = NestedAdoption.apply(target, chain);
        assertTrue(first.changed());
        assertFalse(NestedAdoption.apply(target, chain).changed());
        assertEquals(first.uuid(), ((Element) target.getElementsByTagName("attributes").item(0)).getAttribute("uuid"));
        assertEquals("Number", target.getElementsByTagName("type").item(0).getTextContent());
        assertEquals("Checked", target.getElementsByTagName("state").item(0).getTextContent());
        assertEquals("2", target.getElementsByTagName("scale").item(0).getTextContent());
        assertNotEquals("base", ((Element) target.getElementsByTagName("rowType").item(0)).getAttribute("typeId"));
    }

    @Test public void conflictingSectionName_rejectsAttribute() throws Exception {
        var source = root("<object><attributes uuid='a'><name>Строки</name><type><types>String</types></type></attributes></object>");
        var target = root("<object><tabularSections><name>СТРОКИ</name></tabularSections></object>");
        var chain = NestedAdoption.sources(source, "DataProcessor.Тест.Attribute.Строки".split("\\."));
        assertThrows(ToolException.class, () -> NestedAdoption.apply(target, chain));
        assertEquals(0, target.getElementsByTagName("attributes").getLength());
    }

    @Test public void enumValue_preservesExistingValueAndRejectsCollision() throws Exception {
        var source = root("<enum><enumValues uuid='base'><name>Первый</name></enumValues></enum>");
        var chain = NestedAdoption.sources(source, "Enum.Виды.EnumValue.Первый".split("\\."));
        var target = root("<enum><enumValues uuid='existing'><name>Другой</name></enumValues></enum>");
        assertTrue(NestedAdoption.apply(target, chain).changed());
        assertEquals(2, target.getElementsByTagName("enumValues").getLength());
        var existing = (Element) target.getElementsByTagName("enumValues").item(1);
        assertEquals("base", existing.getAttribute("extendedConfigurationObject"));
        existing.setAttribute("extendedConfigurationObject", "unrelated");
        assertThrows(ToolException.class, () -> NestedAdoption.apply(target, chain));
    }
}
