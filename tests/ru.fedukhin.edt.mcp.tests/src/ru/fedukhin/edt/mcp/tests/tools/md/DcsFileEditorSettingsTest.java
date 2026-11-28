package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.CreateDataCompositionSchemaTool;
import ru.fedukhin.edt.mcp.tools.md.internal.DcsFileEditor;

/**
 * Юнит-тесты Stage 8g (2026-05-31) settingsVariant-editing операций:
 * {@code addSettingsGrouping} / {@code addSettingsFilter} / {@code setSettingsParameterValue}.
 *
 * <p>Все три работают внутри {@code <settingsVariant>/<dcsset:settings>} skeleton'а из
 * {@link CreateDataCompositionSchemaTool#DCS_SKELETON}.
 */
public class DcsFileEditorSettingsTest {

    private static final String SKELETON = CreateDataCompositionSchemaTool.DCS_SKELETON;

    // ----- addSettingsGrouping -----

    @Test
    public void addSettingsGrouping_happy_addsGroupItemField() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddSettingsGrouping(doc, "Основной", "Номенклатура", "Items");
        assertTrue(added);

        Element groupItems = findGroupItems(doc);
        assertNotNull("groupItems must be created", groupItems);
        Element item = firstChildWithXsiType(groupItems, "dcsset:item", "dcsset:GroupItemField");
        assertNotNull(item);
        assertEquals("Номенклатура", firstChild(item, "dcsset:field").getTextContent());
        assertEquals("Items", firstChild(item, "dcsset:groupType").getTextContent());
        assertEquals("None", firstChild(item, "dcsset:periodAdditionType").getTextContent());
    }

    @Test
    public void addSettingsGrouping_defaultGroupType_isItems() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsGrouping(doc, "Основной", "X", null);
        Element item = firstChildWithXsiType(findGroupItems(doc), "dcsset:item", "dcsset:GroupItemField");
        assertEquals("Items", firstChild(item, "dcsset:groupType").getTextContent());
    }

    @Test
    public void addSettingsGrouping_idempotent() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsGrouping(doc, "Основной", "X", "Items");
        boolean again = DcsFileEditor.applyAddSettingsGrouping(doc, "Основной", "X", "Hierarchy");
        assertFalse("duplicate (variant, field) must be no-op", again);
        // и group type не меняется
        Element item = firstChildWithXsiType(findGroupItems(doc), "dcsset:item", "dcsset:GroupItemField");
        assertEquals("Items", firstChild(item, "dcsset:groupType").getTextContent());
    }

    @Test(expected = ToolException.class)
    public void addSettingsGrouping_failsOnMissingVariant() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsGrouping(doc, "НетТакого", "X", "Items");
    }

    // ----- addSettingsFilter -----

    @Test
    public void addSettingsFilter_happy_addsFilterItemComparison() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddSettingsFilter(doc, "Основной",
                "Номенклатура.ВидНоменклатуры", "Equal", false);
        assertTrue(added);

        Element filter = findChildByTag(findSettings(doc), "dcsset:filter");
        assertNotNull(filter);
        Element item = firstChildWithXsiType(filter, "dcsset:item", "dcsset:FilterItemComparison");
        assertNotNull(item);
        assertEquals("false", firstChild(item, "dcsset:use").getTextContent());
        Element left = firstChild(item, "dcsset:left");
        assertEquals("dcscor:Field", left.getAttribute("xsi:type"));
        assertEquals("Номенклатура.ВидНоменклатуры", left.getTextContent());
        assertEquals("Equal", firstChild(item, "dcsset:comparisonType").getTextContent());
    }

    @Test
    public void addSettingsFilter_useTrue_writesTrue() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "X", "Equal", true);
        Element item = firstChildWithXsiType(findChildByTag(findSettings(doc), "dcsset:filter"),
                "dcsset:item", "dcsset:FilterItemComparison");
        assertEquals("true", firstChild(item, "dcsset:use").getTextContent());
    }

    @Test
    public void addSettingsFilter_idempotent() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "X", "Equal", false);
        boolean again = DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "X", "Equal", true);
        assertFalse(again);
    }

    @Test
    public void addSettingsFilter_diffComparisonType_addsSecond() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "X", "Equal", false);
        boolean another = DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "X", "NotEqual", false);
        assertTrue("different comparisonType must be a new filter", another);
        Element filter = findChildByTag(findSettings(doc), "dcsset:filter");
        assertEquals(2, countChildren(filter, "dcsset:item"));
    }

    // ----- setSettingsParameterValue -----

    @Test
    public void setSettingsParameterValue_addsNewValue() throws Exception {
        Document doc = parse(SKELETON);
        boolean changed = DcsFileEditor.applySetSettingsParameterValue(doc, "Основной",
                "Период", "2025-01-01T00:00:00");
        assertTrue(changed);

        Element settings = findSettings(doc);
        Element dp = findChildByTag(settings, "dcsset:dataParameters");
        assertNotNull(dp);
        Element item = firstChildWithXsiType(dp, "dcscor:item", "dcsset:SettingsParameterValue");
        assertEquals("Период", firstChild(item, "dcscor:parameter").getTextContent());
        Element val = firstChild(item, "dcscor:value");
        assertEquals("2025-01-01T00:00:00", val.getTextContent());
        assertFalse(val.hasAttribute("xsi:nil"));
    }

    @Test
    public void setSettingsParameterValue_nullValue_writesXsiNil() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Param", null);
        Element item = firstChildWithXsiType(
                findChildByTag(findSettings(doc), "dcsset:dataParameters"),
                "dcscor:item", "dcsset:SettingsParameterValue");
        Element val = firstChild(item, "dcscor:value");
        assertEquals("true", val.getAttribute("xsi:nil"));
        assertEquals("", val.getTextContent());
    }

    @Test
    public void setSettingsParameterValue_replaceExisting() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "P", "old");
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "P", "new");

        Element dp = findChildByTag(findSettings(doc), "dcsset:dataParameters");
        assertEquals("only one entry for parameter P", 1, countChildren(dp, "dcscor:item"));
        Element item = firstChildWithXsiType(dp, "dcscor:item", "dcsset:SettingsParameterValue");
        assertEquals("new", firstChild(item, "dcscor:value").getTextContent());
    }

    // ----- T62: значения с xsi:type, правое значение отбора, порядок элементов настроек -----

    @Test
    public void settingParameterValue_hasXsiType() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Дата", "2025-01-01T00:00:00");
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Флаг", "true");
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Число", "12.5");
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Текст", "abc");
        Element dp = findChildByTag(findSettings(doc), "dcsset:dataParameters");
        assertEquals("xs:dateTime", valueOf(dp, "Дата").getAttribute("xsi:type"));
        assertEquals("xs:boolean", valueOf(dp, "Флаг").getAttribute("xsi:type"));
        assertEquals("xs:decimal", valueOf(dp, "Число").getAttribute("xsi:type"));
        assertEquals("xs:string", valueOf(dp, "Текст").getAttribute("xsi:type"));
        assertEquals("abc", valueOf(dp, "Текст").getTextContent());
    }

    @Test
    public void settingParameterValue_explicitTypeWinsOverInference() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Код", "123", "xs:string");
        Element v = valueOf(findChildByTag(findSettings(doc), "dcsset:dataParameters"), "Код");
        assertEquals("xs:string", v.getAttribute("xsi:type"));
        assertEquals("123", v.getTextContent());
    }

    @Test(expected = ToolException.class)
    public void settingParameterValue_rejectsMalformedType() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "1", "xs:string\"/><x");
    }

    @Test
    public void settingParameterValue_replaceKeepsPositionAndUpdatesType() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "old");
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "Q", "x");
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "true");
        Element dp = findChildByTag(findSettings(doc), "dcsset:dataParameters");
        assertEquals("П", firstChild(nthChild(dp, "dcscor:item", 0), "dcscor:parameter").getTextContent());
        assertEquals("xs:boolean", valueOf(dp, "П").getAttribute("xsi:type"));
        assertEquals(2, countChildren(dp, "dcscor:item"));
    }

    @Test
    public void settingParameterValue_escapesText() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "a<b>&\"c\"");
        String xml = serialize(doc);
        assertTrue(xml, xml.contains("a&lt;b&gt;&amp;"));
        Document back = parse(xml);
        Element v = valueOf(findChildByTag(findSettings(back), "dcsset:dataParameters"), "П");
        assertEquals("a<b>&\"c\"", v.getTextContent());
    }

    @Test
    public void filter_writesRightValue() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Количество", "Greater", true, "10", null);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Номенклатура", "Equal", true,
                "Справочник.Номенклатура.ПустаяСсылка", "dcscor:DesignTimeValue");
        Element filter = findChildByTag(findSettings(doc), "dcsset:filter");
        Element it1 = nthChild(filter, "dcsset:item", 0);
        Element right1 = firstChild(it1, "dcsset:right");
        assertEquals("xs:decimal", right1.getAttribute("xsi:type"));
        assertEquals("10", right1.getTextContent());
        // правое значение идёт сразу после comparisonType
        assertSame(right1, nextElement(firstChild(it1, "dcsset:comparisonType")));
        Element right2 = firstChild(nthChild(filter, "dcsset:item", 1), "dcsset:right");
        assertEquals("dcscor:DesignTimeValue", right2.getAttribute("xsi:type"));
        assertEquals("Справочник.Номенклатура.ПустаяСсылка", right2.getTextContent());
    }

    @Test
    public void inferredType_isConservativeForCodes() throws Exception {
        Document doc = parse(SKELETON);
        for (String v : new String[] {"0001", "0460123456789", "4601234567890123456", "-007"}) {
            DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П" + v, v);
        }
        for (String v : new String[] {"12", "0.5", "0", "-3.25"}) {
            DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П" + v, v);
        }
        Element dp = findChildByTag(findSettings(doc), "dcsset:dataParameters");
        assertEquals("xs:string", valueOf(dp, "П0001").getAttribute("xsi:type"));
        assertEquals("xs:string", valueOf(dp, "П0460123456789").getAttribute("xsi:type"));
        assertEquals("xs:string", valueOf(dp, "П4601234567890123456").getAttribute("xsi:type"));
        assertEquals("xs:string", valueOf(dp, "П-007").getAttribute("xsi:type"));
        assertEquals("xs:decimal", valueOf(dp, "П12").getAttribute("xsi:type"));
        assertEquals("xs:decimal", valueOf(dp, "П0.5").getAttribute("xsi:type"));
        assertEquals("xs:decimal", valueOf(dp, "П0").getAttribute("xsi:type"));
        assertEquals("xs:decimal", valueOf(dp, "П-3.25").getAttribute("xsi:type"));
    }

    @Test
    public void effectiveValueType_reportsChoice() throws Exception {
        assertEquals("xs:string", DcsFileEditor.effectiveValueType("0001", null));
        assertEquals("xs:decimal", DcsFileEditor.effectiveValueType("12", null));
        assertEquals("xs:decimal", DcsFileEditor.effectiveValueType("0001", "xs:decimal"));
    }

    @Test
    public void compositeTypes_areRejectedWithClearText() throws Exception {
        for (String t : new String[] {"v8:StandardBeginningDate", "v8:StandardPeriod", "v8:ValueListType",
                "dcscor:ChoiceParameters"}) {
            try {
                DcsFileEditor.applySetSettingsParameterValue(parse(SKELETON), "Основной", "П", "x", t);
                fail(t);
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("составное"));
            }
            try {
                DcsFileEditor.applyAddSettingsFilter(parse(SKELETON), "Основной", "Х", "Equal", true, "x", t);
                fail(t);
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("составное"));
            }
        }
    }

    @Test(expected = ToolException.class)
    public void filter_rightTypeWithoutRight_isRejected() throws Exception {
        DcsFileEditor.applyAddSettingsFilter(parse(SKELETON), "Основной", "Х", "Filled", true, null,
                "xs:string");
    }

    @Test
    public void filter_sameRightDifferentType_addsSecond() throws Exception {
        Document doc = parse(SKELETON);
        assertTrue(DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", "xs:decimal"));
        assertTrue(DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", "xs:string"));
        assertFalse(DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", "xs:string"));
    }

    @Test
    public void filter_withoutRight_hasNoRightElement() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Штрихкод", "Filled", true, null, null);
        Element it = nthChild(findChildByTag(findSettings(doc), "dcsset:filter"), "dcsset:item", 0);
        assertNull(firstChild(it, "dcsset:right"));
    }

    @Test
    public void filter_sameFieldDifferentRight_addsSecond() throws Exception {
        Document doc = parse(SKELETON);
        assertTrue(DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", null));
        assertTrue(DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "2", null));
        assertFalse(DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "2", null));
    }

    @Test
    public void filter_escapesRight() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Имя", "Contains", true, "<&>'\"", null);
        String xml = serialize(doc);
        assertTrue(xml, xml.contains("&lt;&amp;&gt;"));
        Document back = parse(xml);
        Element it = nthChild(findChildByTag(findSettings(back), "dcsset:filter"), "dcsset:item", 0);
        assertEquals("<&>'\"", firstChild(it, "dcsset:right").getTextContent());
    }

    @Test(expected = ToolException.class)
    public void filter_rejectsMalformedRightType() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", "bad type");
    }

    @Test
    public void settingsChildren_followCorpusOrder() throws Exception {
        // параметры раньше отбора: dataParameters должен встать после filter, обе перед item
        Document doc = parse(SKELETON);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "1");
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", null);
        assertEquals(java.util.List.of("dcsset:filter", "dcsset:dataParameters", "dcsset:item"),
                childNames(findSettings(doc)));
    }

    @Test
    public void settingsChildren_afterSelection_beforeOrder() throws Exception {
        String xml = SKELETON.replace("<dcsset:settings xmlns:style",
                "<dcsset:settings xmlns:style")
                .replace("\t\t\t<dcsset:item xsi:type=\"dcsset:StructureItemGroup\">",
                        "\t\t\t<dcsset:selection/>\n\t\t\t<dcsset:order/>\n"
                      + "\t\t\t<dcsset:outputParameters/>\n"
                      + "\t\t\t<dcsset:item xsi:type=\"dcsset:StructureItemGroup\">");
        Document doc = parse(xml);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", null);
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "1");
        assertEquals(java.util.List.of("dcsset:selection", "dcsset:filter", "dcsset:dataParameters",
                "dcsset:order", "dcsset:outputParameters", "dcsset:item"), childNames(findSettings(doc)));
    }

    @Test
    public void existingVariantOrder_isNotRearranged() throws Exception {
        // старый вариант: dataParameters первым. Новый filter встаёт по корпусному порядку,
        // уже стоящие элементы остаются на своих местах в прежнем взаимном порядке.
        String xml = SKELETON.replace("\t\t\t<dcsset:item xsi:type=\"dcsset:StructureItemGroup\">",
                "\t\t\t<dcsset:dataParameters/>\n"
              + "\t\t\t<dcsset:item xsi:type=\"dcsset:StructureItemGroup\">");
        Document doc = parse(xml);
        DcsFileEditor.applyAddSettingsFilter(doc, "Основной", "Х", "Equal", true, "1", null);
        assertEquals(java.util.List.of("dcsset:filter", "dcsset:dataParameters", "dcsset:item"),
                childNames(findSettings(doc)));
        // повторная запись параметра не двигает контейнер
        DcsFileEditor.applySetSettingsParameterValue(doc, "Основной", "П", "1");
        assertEquals(java.util.List.of("dcsset:filter", "dcsset:dataParameters", "dcsset:item"),
                childNames(findSettings(doc)));
    }

    // ----- helpers -----

    private static java.util.List<String> childNames(Element parent) {
        java.util.List<String> out = new java.util.ArrayList<>();
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i).getNodeType() == Node.ELEMENT_NODE) out.add(kids.item(i).getNodeName());
        }
        return out;
    }

    private static Element nextElement(Element e) {
        for (Node n = e.getNextSibling(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE) return (Element) n;
        }
        return null;
    }

    private static Element nthChild(Element parent, String tag, int n) {
        NodeList kids = parent.getChildNodes();
        int c = 0;
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) {
                if (c++ == n) return (Element) k;
            }
        }
        return null;
    }

    /** {@code <dcscor:value>} элемента dataParameters с данным именем параметра. */
    private static Element valueOf(Element dataParameters, String parameterName) {
        NodeList kids = dataParameters.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE) continue;
            Element e = (Element) k;
            if (parameterName.equals(firstChild(e, "dcscor:parameter").getTextContent())) {
                return firstChild(e, "dcscor:value");
            }
        }
        return null;
    }

    private static String serialize(Document doc) throws Exception {
        javax.xml.transform.Transformer t =
                javax.xml.transform.TransformerFactory.newInstance().newTransformer();
        java.io.StringWriter w = new java.io.StringWriter();
        t.transform(new javax.xml.transform.dom.DOMSource(doc), new javax.xml.transform.stream.StreamResult(w));
        return w.toString();
    }

    private static Element findGroupItems(Document doc) {
        Element settings = findSettings(doc);
        NodeList kids = settings.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node n = kids.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE || !"dcsset:item".equals(n.getNodeName())) continue;
            Element it = (Element) n;
            if ("dcsset:StructureItemGroup".equals(it.getAttribute("xsi:type"))) {
                return findChildByTag(it, "dcsset:groupItems");
            }
        }
        return null;
    }

    private static Element findSettings(Document doc) {
        Element root = doc.getDocumentElement();
        Element variant = findChildByTag(root, "settingsVariant");
        return findChildByTag(variant, "dcsset:settings");
    }

    private static Element findChildByTag(Element parent, String tag) {
        if (parent == null) return null;
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) return (Element) k;
        }
        return null;
    }

    private static Element firstChild(Element parent, String tag) {
        return findChildByTag(parent, tag);
    }

    private static Element firstChildWithXsiType(Element parent, String tag, String xsiType) {
        if (parent == null) return null;
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !tag.equals(k.getNodeName())) continue;
            Element e = (Element) k;
            if (xsiType.equals(e.getAttribute("xsi:type"))) return e;
        }
        return null;
    }

    private static int countChildren(Element parent, String tag) {
        if (parent == null) return 0;
        NodeList kids = parent.getChildNodes();
        int c = 0;
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) c++;
        }
        return c;
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(false);
        DocumentBuilder db = dbf.newDocumentBuilder();
        return db.parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
    }
}
