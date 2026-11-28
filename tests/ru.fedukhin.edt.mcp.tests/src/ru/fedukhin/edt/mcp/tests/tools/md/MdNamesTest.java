package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdNames;

/** T97 (A35): имя метаданных это идентификатор 1С и уникально в области имён объекта. */
public class MdNamesTest {

    private static final String NS = "xmlns:mdclass='http://g5.1c.ru/v8/dt/metadata/mdclass'";

    private static Document doc(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
    }

    private static void refused(String name, String fragment, Document d) throws Exception {
        try {
            MdNames.requireUniqueIn(d, name);
            fail("ожидался отказ для '" + name + "'");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(fragment));
        }
    }

    @Test
    public void dotInName_refused() {
        try {
            MdNames.requireValid("Реквизит.Один");
            fail("точка в имени обязана давать отказ: она ломает FQN");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not a valid 1C name"));
        }
    }

    @Test
    public void cyrillic_ok() throws Exception {
        MdNames.requireValid("Реквизит");
        MdNames.requireValid("Партнёры");
        MdNames.requireValid("_Служебный1");
        MdNames.requireValid("Attribute_2");
    }

    @Test
    public void startsWithDigit_refused() {
        assertFalse(MdNames.isValid("1Реквизит"));
        assertFalse(MdNames.isValid(""));
        assertFalse(MdNames.isValid(null));
        assertFalse(MdNames.isValid("С пробелом"));
        assertFalse(MdNames.isValid("Тире-имя"));
        try {
            MdNames.requireValid("1Реквизит");
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("'1Реквизит'"));
        }
    }

    @Test
    public void unique_sameNameAcrossTags_caseInsensitive() throws Exception {
        Document d = doc("<mdclass:InformationRegister " + NS + "><name>Продажи</name>"
            + "<dimensions uuid='d'><name>Клиент</name></dimensions>"
            + "<resources uuid='r'><name>Сумма</name></resources>"
            + "<attributes uuid='a'><name>Комментарий</name></attributes>"
            + "<tabularSections uuid='t'><name>Строки</name></tabularSections></mdclass:InformationRegister>");
        refused("Сумма", "a resource", d);
        refused("сумма", "a resource", d);
        refused("КЛИЕНТ", "a dimension", d);
        refused("комментарий", "an attribute", d);
        refused("строки", "a tabular section", d);
        MdNames.requireUniqueIn(d, "Количество");
    }

    @Test
    public void standardAttribute_refusedInEveryLanguage() throws Exception {
        Document catalog = doc("<mdclass:Catalog " + NS + "><name>Товары</name></mdclass:Catalog>");
        refused("Code", "standard attribute", catalog);
        refused("Код", "standard attribute", catalog);
        refused("наименование", "standard attribute", catalog);
        Document register = doc("<mdclass:AccumulationRegister " + NS + "><name>Р</name></mdclass:AccumulationRegister>");
        refused("Период", "standard attribute", register);
        // «Номер» стандартный реквизит документа, но не справочника: ложного отказа быть не должно
        MdNames.requireUniqueIn(catalog, "Номер");
        Document document = doc("<mdclass:Document " + NS + "><name>Д</name></mdclass:Document>");
        refused("Номер", "standard attribute", document);
    }

    @Test
    public void conditionalStandardAttribute_warnsNotRefuses() throws Exception {
        Document catalog = doc("<mdclass:Catalog " + NS + "><name>Товары</name></mdclass:Catalog>");
        Document infoReg = doc("<mdclass:InformationRegister " + NS + "><name>Р</name></mdclass:InformationRegister>");
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        java.util.List<String> warnings;
        try {
            MdNames.requireUniqueIn(catalog, "Родитель");
            MdNames.requireUniqueIn(catalog, "Owner");
            MdNames.requireUniqueIn(infoReg, "Период");
            MdNames.requireUniqueIn(infoReg, "Регистратор");
            MdNames.requireUniqueIn(catalog, "Артикул");
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertTrue(warnings.toString(), warnings.size() == 4);
        assertTrue(warnings.get(0), warnings.get(0).contains("standard attribute"));
    }

    @Test
    public void unknownObjectKind_standardNotChecked() throws Exception {
        Document d = doc("<mdclass:Constant " + NS + "><name>К</name></mdclass:Constant>");
        MdNames.requireUniqueIn(d, "Код");
    }

    @Test
    public void tabularSectionColumns_ownScope() throws Exception {
        Document d = doc("<mdclass:Catalog " + NS + "><name>Т</name>"
            + "<attributes uuid='a'><name>Код2</name></attributes>"
            + "<tabularSections uuid='t'><name>Строки</name>"
            + "<attributes uuid='c'><name>Количество</name></attributes></tabularSections></mdclass:Catalog>");
        org.w3c.dom.Element ts = (org.w3c.dom.Element) d.getDocumentElement().getElementsByTagName("tabularSections").item(0);
        // имя реквизита объекта и «Код» не мешают колонке: у табличной части своя область
        MdNames.requireUniqueIn(ts, "Код2", false);
        MdNames.requireUniqueIn(ts, "Код", false);
        try {
            MdNames.requireUniqueIn(ts, "количество", false);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("already exists"));
        }
    }
}
