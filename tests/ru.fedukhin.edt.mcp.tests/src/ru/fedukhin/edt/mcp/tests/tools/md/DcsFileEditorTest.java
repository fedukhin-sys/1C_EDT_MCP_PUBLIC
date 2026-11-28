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
import ru.fedukhin.edt.mcp.tools.md.CreateDataCompositionSchemaTool;
import ru.fedukhin.edt.mcp.tools.md.internal.DcsFileEditor;

/**
 * Unit-тесты pure-DOM helper'ов {@link DcsFileEditor}. Используем тот же
 * skeleton .dcs ({@link CreateDataCompositionSchemaTool#DCS_SKELETON}), что
 * генерирует {@code create_data_composition_schema} — реалистичный fixture.
 */
public class DcsFileEditorTest {

    private static final String SKELETON = CreateDataCompositionSchemaTool.DCS_SKELETON;

    @Test
    public void addDataSetQuery_addsNewDataSet() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddDataSetQuery(doc, "НаборЗапрос", null,
                "ВЫБРАТЬ * ИЗ Справочник.Номенклатура");
        assertTrue(added);
        Element ds = findChildByNameTag(doc.getDocumentElement(), "dataSet", "НаборЗапрос");
        assertNotNull(ds);
        assertEquals("DataSetQuery", ds.getAttribute("xsi:type"));
        assertEquals("ИсточникДанных",
                firstChild(ds, "dataSource").getTextContent());
        assertEquals("ВЫБРАТЬ * ИЗ Справочник.Номенклатура",
                firstChild(ds, "query").getTextContent());
    }

    @Test
    public void addDataSetQuery_idempotent() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddDataSetQuery(doc, "Набор2", null, "SELECT 1");
        boolean again = DcsFileEditor.applyAddDataSetQuery(doc, "Набор2", null, "SELECT 1");
        assertFalse("second call must be no-op", again);
    }

    @Test
    public void addDataSetQuery_acceptsEmptyQuery() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddDataSetQuery(doc, "Пустой", "ИсточникДанных", "");
        assertTrue(added);
        Element ds = findChildByNameTag(doc.getDocumentElement(), "dataSet", "Пустой");
        assertEquals("", firstChild(ds, "query").getTextContent());
    }

    @Test
    public void addDataSetField_addsFieldToExistingDataSet() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddDataSetField(doc, "НаборДанных1", "Код", "Код");
        assertTrue(added);
        Element ds = findChildByNameTag(doc.getDocumentElement(), "dataSet", "НаборДанных1");
        // Найти <field> с <dataPath>Код</dataPath>
        Element f = null;
        NodeList fields = ds.getChildNodes();
        for (int i = 0; i < fields.getLength(); i++) {
            Node k = fields.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && "field".equals(k.getNodeName())) {
                Element fe = (Element) k;
                Element dp = firstChild(fe, "dataPath");
                if (dp != null && "Код".equals(dp.getTextContent())) {
                    f = fe;
                    break;
                }
            }
        }
        assertNotNull("field 'Код' must be present", f);
        assertEquals("DataSetFieldField", f.getAttribute("xsi:type"));
        assertEquals("Код", firstChild(f, "field").getTextContent());
        // Title should be present
        Element title = firstChild(f, "title");
        assertNotNull(title);
        assertEquals("v8:LocalStringType", title.getAttribute("xsi:type"));
    }

    @Test
    public void addDataSetField_idempotent() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddDataSetField(doc, "НаборДанных1", "Поле1", null);
        boolean again = DcsFileEditor.applyAddDataSetField(doc, "НаборДанных1", "Поле1", "Иное");
        assertFalse("duplicate field must be skipped", again);
    }

    @Test(expected = ru.fedukhin.edt.mcp.core.api.ToolException.class)
    public void addDataSetField_failsIfDataSetNotFound() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddDataSetField(doc, "НетТакого", "X", null);
    }

    @Test
    public void addParameter_addsTypedParameter() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddParameter(doc, "Период", "xs:dateTime", "Период");
        assertTrue(added);
        Element p = findChildByNameTag(doc.getDocumentElement(), "parameter", "Период");
        assertNotNull(p);
        Element vt = firstChild(p, "valueType");
        assertNotNull("valueType must be present", vt);
        assertEquals("xs:dateTime", firstChild(vt, "v8:Type").getTextContent());
        assertEquals("false", firstChild(p, "useRestriction").getTextContent());
    }

    @Test
    public void addParameter_acceptsUntypedNoTitle() throws Exception {
        Document doc = parse(SKELETON);
        boolean added = DcsFileEditor.applyAddParameter(doc, "Untyped", null, null);
        assertTrue(added);
        Element p = findChildByNameTag(doc.getDocumentElement(), "parameter", "Untyped");
        assertNotNull(p);
        assertNull("no valueType expected", firstChild(p, "valueType"));
        assertNull("no title expected", firstChild(p, "title"));
    }

    @Test
    public void addParameter_idempotent() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddParameter(doc, "X", "xs:string", null);
        boolean again = DcsFileEditor.applyAddParameter(doc, "X", "xs:string", null);
        assertFalse(again);
    }

    @Test
    public void addParameter_insertedBeforeSettingsVariant() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddParameter(doc, "Тест", "xs:boolean", null);
        // Parameter должен идти ПЕРЕД settingsVariant в каноне.
        Element root = doc.getDocumentElement();
        int paramIdx = -1, svIdx = -1;
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE) continue;
            if ("parameter".equals(k.getNodeName())) paramIdx = i;
            if ("settingsVariant".equals(k.getNodeName())) svIdx = i;
        }
        assertTrue("parameter must come before settingsVariant",
                paramIdx >= 0 && svIdx >= 0 && paramIdx < svIdx);
    }

    // --- T62: формат как в реальных схемах (dcs.1, dcs.2, dcs.3) ---

    private static final String D4P1_NS = "http://v8.1c.ru/8.1/data/enterprise/current-config";

    @Test
    public void dateParameter_writesXsDateTime() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddParameter(doc, "Начало", "Date", null);
        DcsFileEditor.applyAddParameter(doc, "Конец", "DateTime", null);
        DcsFileEditor.applyAddParameter(doc, "Обычный", "xs:dateTime", null);
        Element root = doc.getDocumentElement();

        Element vtDate = firstChild(findChildByNameTag(root, "parameter", "Начало"), "valueType");
        assertEquals("xs:dateTime", firstChild(vtDate, "v8:Type").getTextContent());
        assertEquals("Date", firstChild(firstChild(vtDate, "v8:DateQualifiers"),
                "v8:DateFractions").getTextContent());

        Element vtTime = firstChild(findChildByNameTag(root, "parameter", "Конец"), "valueType");
        assertEquals("xs:dateTime", firstChild(vtTime, "v8:Type").getTextContent());
        assertEquals("DateTime", firstChild(firstChild(vtTime, "v8:DateQualifiers"),
                "v8:DateFractions").getTextContent());

        // явный xs:dateTime пишется как DateTime: тип без квалификатора в корпусе не встречается
        Element vtPlain = firstChild(findChildByNameTag(root, "parameter", "Обычный"), "valueType");
        assertEquals("xs:dateTime", firstChild(vtPlain, "v8:Type").getTextContent());
        assertEquals("DateTime", firstChild(firstChild(vtPlain, "v8:DateQualifiers"),
                "v8:DateFractions").getTextContent());
    }

    @Test
    public void catalogRefParameter_writesNamespace() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddParameter(doc, "Склад", "v8:CatalogRef.Склады", null);
        DcsFileEditor.applyAddParameter(doc, "Статус", "EnumRef.СтатусыЗаказов", null);
        Element root = doc.getDocumentElement();

        Element t1 = firstChild(firstChild(findChildByNameTag(root, "parameter", "Склад"),
                "valueType"), "v8:Type");
        assertEquals("d4p1:CatalogRef.Склады", t1.getTextContent());
        assertEquals(D4P1_NS, t1.getAttribute("xmlns:d4p1"));

        Element t2 = firstChild(firstChild(findChildByNameTag(root, "parameter", "Статус"),
                "valueType"), "v8:Type");
        assertEquals("d4p1:EnumRef.СтатусыЗаказов", t2.getTextContent());
        assertEquals(D4P1_NS, t2.getAttribute("xmlns:d4p1"));
    }

    @Test
    public void standardTypeParameter_hasNoNamespaceDeclaration() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddParameter(doc, "Период", "v8:StandardPeriod", null);
        Element t = firstChild(firstChild(findChildByNameTag(doc.getDocumentElement(), "parameter",
                "Период"), "valueType"), "v8:Type");
        assertEquals("v8:StandardPeriod", t.getTextContent());
        assertFalse(t.hasAttribute("xmlns:d4p1"));
    }

    @Test
    public void dataSetInsertedBeforeParameters() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddDataSetQuery(doc, "Первый", null, "ВЫБРАТЬ 1");
        DcsFileEditor.applyAddParameter(doc, "П1", "xs:string", null);
        DcsFileEditor.applyAddTotalField(doc, "Сумма", "Сумма(Сумма)", null);
        DcsFileEditor.applyAddDataSetQuery(doc, "Второй", null, "ВЫБРАТЬ 2");

        java.util.List<String> order = new java.util.ArrayList<>();
        NodeList kids = doc.getDocumentElement().getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i).getNodeType() == Node.ELEMENT_NODE) order.add(kids.item(i).getNodeName());
        }
        assertEquals(java.util.List.of("dataSource", "dataSet", "dataSet", "totalField", "parameter",
                "settingsVariant"), order);
        // второй набор встал сразу после первого
        Element second = findChildByNameTag(doc.getDocumentElement(), "dataSet", "Второй");
        Node prev = second.getPreviousSibling();
        while (prev != null && prev.getNodeType() != Node.ELEMENT_NODE) prev = prev.getPreviousSibling();
        assertEquals("Первый", firstChild((Element) prev, "name").getTextContent());
    }

    @Test
    public void firstQuerySet_replacesEmptySkeletonSet() throws Exception {
        Document doc = parse(SKELETON);
        assertTrue(DcsFileEditor.applyAddDataSetQuery(doc, "Остатки", null, "ВЫБРАТЬ 1"));
        Element root = doc.getDocumentElement();
        assertNull("пустой скелетный набор должен исчезнуть",
                findChildByNameTag(root, "dataSet", "НаборДанных1"));
        assertNotNull(findChildByNameTag(root, "dataSet", "Остатки"));
        assertEquals(1, root.getElementsByTagName("dataSet").getLength());
        // второй набор ничего не заменяет
        DcsFileEditor.applyAddDataSetQuery(doc, "Обороты", null, "ВЫБРАТЬ 2");
        assertEquals(2, root.getElementsByTagName("dataSet").getLength());
        assertNotNull(findChildByNameTag(root, "dataSet", "Остатки"));
    }

    @Test
    public void firstQuerySet_keepsSkeletonSetWithFields() throws Exception {
        Document doc = parse(SKELETON);
        DcsFileEditor.applyAddDataSetField(doc, "НаборДанных1", "Код", null);
        DcsFileEditor.applyAddDataSetQuery(doc, "Остатки", null, "ВЫБРАТЬ 1");
        Element root = doc.getDocumentElement();
        assertNotNull("набор с полями — не скелетный, остаётся",
                findChildByNameTag(root, "dataSet", "НаборДанных1"));
        assertEquals(2, root.getElementsByTagName("dataSet").getLength());
    }

    @Test
    public void firstQuerySet_keepsSkeletonSetReferencedByLink() throws Exception {
        String link = "\t<dataSetLink><sourceDataSet>НаборДанных1</sourceDataSet>"
                + "<destinationDataSet>Другой</destinationDataSet>"
                + "<sourceExpression>A</sourceExpression><destinationExpression>B</destinationExpression>"
                + "</dataSetLink>\n\t<settingsVariant>";
        Document doc = parse(SKELETON.replace("\t<settingsVariant>", link));
        DcsFileEditor.applyAddDataSetQuery(doc, "Остатки", null, "ВЫБРАТЬ 1");
        Element root = doc.getDocumentElement();
        assertNotNull("скелетный набор со связью не заменяется",
                findChildByNameTag(root, "dataSet", "НаборДанных1"));
        assertEquals(2, root.getElementsByTagName("dataSet").getLength());
    }

    @Test
    public void querySetNamedLikeSkeleton_replacesSkeleton() throws Exception {
        Document doc = parse(SKELETON);
        assertTrue("запрос с именем скелета заменяет его, а не даёт added=false",
                DcsFileEditor.applyAddDataSetQuery(doc, "НаборДанных1", null, "ВЫБРАТЬ 1"));
        Element ds = findChildByNameTag(doc.getDocumentElement(), "dataSet", "НаборДанных1");
        assertEquals("DataSetQuery", ds.getAttribute("xsi:type"));
        assertEquals(1, doc.getDocumentElement().getElementsByTagName("dataSet").getLength());
        // теперь это настоящий набор: повтор - no-op
        assertFalse(DcsFileEditor.applyAddDataSetQuery(doc, "НаборДанных1", null, "ВЫБРАТЬ 1"));
    }

    @Test
    public void firstQuerySet_keepsForeignObjectSet() throws Exception {
        String xml = SKELETON.replace("<name>НаборДанных1</name>", "<name>Чужой</name>")
                .replace("<objectName>НаборДанных1</objectName>", "<objectName>Чужой</objectName>");
        Document doc = parse(xml);
        DcsFileEditor.applyAddDataSetQuery(doc, "Остатки", null, "ВЫБРАТЬ 1");
        Element root = doc.getDocumentElement();
        assertNotNull(findChildByNameTag(root, "dataSet", "Чужой"));
        assertEquals(2, root.getElementsByTagName("dataSet").getLength());
    }

    // ---

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        // Match DcsFileEditor: namespaceAware=false для лексического разбора.
        dbf.setNamespaceAware(false);
        DocumentBuilder db = dbf.newDocumentBuilder();
        return db.parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
    }

    private static Element findChildByNameTag(Element parent, String tag, String name) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !tag.equals(k.getNodeName())) continue;
            Element e = (Element) k;
            Element n = firstChild(e, "name");
            if (n != null && name.equals(n.getTextContent())) return e;
        }
        return null;
    }

    private static Element firstChild(Element parent, String tag) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) return (Element) k;
        }
        return null;
    }
}
