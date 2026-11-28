package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.eclipse.core.resources.IFile;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

/**
 * set_form_handler: {@code <handlers>} пишется в тот узел, где его держит EDT.
 *
 * <p>Фикстура повторяет разметку корпуса UT-Demo: события записи формы объекта, события
 * поля (кроме {@code OnChange}), декорации и группы лежат в {@code <extInfo>}; позиция внутри
 * {@code extInfo} — перед остальными свойствами, после уже имеющихся {@code <handlers>}.
 */
public class FormFileEditorHandlerTest {

    private static final String HEAD = ""
        + "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<form:Form xmlns:form=\"http://g5.1c.ru/v8/dt/form\""
        + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n";

    private static final String ITEMS = ""
        + "  <items xsi:type=\"form:FormField\">\n"
        + "    <name>Артикул</name>\n"
        + "    <id>1</id>\n"
        + "    <type>InputField</type>\n"
        + "    <extInfo xsi:type=\"form:InputFieldExtInfo\">\n"
        + "      <handlers><event>StartChoice</event><name>АртикулНачалоВыбора</name></handlers>\n"
        + "      <maxWidth>10</maxWidth>\n"
        + "    </extInfo>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:FormField\">\n"
        + "    <name>Код</name>\n"
        + "    <id>2</id>\n"
        + "    <type>InputField</type>\n"
        + "    <extInfo xsi:type=\"form:InputFieldExtInfo\">\n"
        + "      <autoMaxWidth>true</autoMaxWidth>\n"
        + "    </extInfo>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:FormField\">\n"
        + "    <name>БезExtInfo</name>\n"
        + "    <id>3</id>\n"
        + "    <type>InputField</type>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:FormField\">\n"
        + "    <name>Картинка</name>\n"
        + "    <id>4</id>\n"
        + "    <type>PictureField</type>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:Decoration\">\n"
        + "    <name>Надпись</name>\n"
        + "    <id>5</id>\n"
        + "    <type>Label</type>\n"
        + "    <extInfo xsi:type=\"form:LabelDecorationExtInfo\">\n"
        + "      <horizontalAlign>Left</horizontalAlign>\n"
        + "    </extInfo>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:FormGroup\">\n"
        + "    <name>Страницы</name>\n"
        + "    <id>6</id>\n"
        + "    <type>Pages</type>\n"
        + "    <extInfo xsi:type=\"form:PagesGroupExtInfo\">\n"
        + "      <pagesRepresentation>None</pagesRepresentation>\n"
        + "    </extInfo>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:Table\">\n"
        + "    <name>Список</name>\n"
        + "    <id>7</id>\n"
        + "    <items xsi:type=\"form:FormField\">\n"
        + "      <name>СписокКод</name>\n"
        + "      <id>8</id>\n"
        + "      <type>InputField</type>\n"
        + "      <extInfo xsi:type=\"form:InputFieldExtInfo\"><width>5</width></extInfo>\n"
        + "    </items>\n"
        + "    <handlers><event>Selection</event><name>СписокВыбор</name></handlers>\n"
        + "    <extInfo xsi:type=\"form:DynamicListTableExtInfo\">\n"
        + "      <autoRefreshPeriod>60</autoRefreshPeriod>\n"
        + "    </extInfo>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:Table\">\n"
        + "    <name>Товары</name>\n"
        + "    <id>9</id>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:Button\">\n"
        + "    <name>Кнопка</name>\n"
        + "    <id>10</id>\n"
        + "  </items>\n";

    private static String form(String rootExtInfo, String rootHandlers) {
        return HEAD + ITEMS + rootHandlers + "  <attributes><name>Объект</name><id>1</id></attributes>\n"
            + rootExtInfo + "</form:Form>\n";
    }

    private static final String CATALOG_EXT = ""
        + "  <extInfo xsi:type=\"form:CatalogFormExtInfo\">\n"
        + "    <handlers><event>OnReadAtServer</event><name>ПриЧтении</name></handlers>\n"
        + "    <useForFoldersAndItems>Items</useForFoldersAndItems>\n"
        + "  </extInfo>\n";

    private static IFile formFile(String xml, List<byte[]> saved) throws Exception {
        IFile file = mock(IFile.class);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Form.form"));
        when(file.getContents()).thenAnswer(inv -> (InputStream) new ByteArrayInputStream(
            saved.isEmpty() ? xml.getBytes(StandardCharsets.UTF_8) : saved.get(saved.size() - 1)));
        doAnswer(inv -> {
            saved.add(((InputStream) inv.getArgument(0)).readAllBytes());
            return null;
        }).when(file).setContents(any(InputStream.class), anyBoolean(), anyBoolean(), any());
        return file;
    }

    private static Document parse(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    private static List<Element> kids(Element parent, String tag) {
        List<Element> r = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && tag.equals(n.getNodeName())) r.add((Element) n);
        }
        return r;
    }

    private static List<String> childNames(Element e) {
        List<String> r = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE) r.add(n.getNodeName());
        }
        return r;
    }

    private static String text(Element e, String tag) {
        List<Element> k = kids(e, tag);
        return k.isEmpty() ? null : k.get(0).getTextContent();
    }

    private static Element item(Document d, String name) {
        for (Element it : kids(d.getDocumentElement(), "items")) {
            if (name.equals(text(it, "name"))) return it;
        }
        throw new AssertionError("нет элемента " + name);
    }

    private static List<String> events(Element host) {
        List<String> r = new ArrayList<>();
        for (Element h : kids(host, "handlers")) r.add(text(h, "event"));
        return r;
    }

    private static Element extInfo(Element host) {
        List<Element> k = kids(host, "extInfo");
        return k.isEmpty() ? null : k.get(0);
    }

    private static Document set(String xml, String itemPath, String event, String name) throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().setHandler(formFile(xml, saved),
            new FormFileEditor.HandlerSpec(itemPath, event, name));
        assertEquals(1, saved.size());
        return parse(saved.get(0));
    }

    private static String refusal(String xml, String itemPath, String event) throws Exception {
        List<byte[]> saved = new ArrayList<>();
        try {
            new FormFileEditor().setHandler(formFile(xml, saved),
                new FormFileEditor.HandlerSpec(itemPath, event, "Обработчик"));
        } catch (ToolException e) {
            assertTrue("файл не должен записываться при отказе", saved.isEmpty());
            return e.getMessage();
        }
        fail("ожидался отказ для " + itemPath + "/" + event);
        return null;
    }

    @Test public void extensionHandler_preservesEolAndWritesCallTypeBeforeExtInfo() throws Exception {
        for (String eol : List.of("\n", "\r\n")) {
            List<byte[]> saved = new ArrayList<>();
            IFile target = formFile(form(CATALOG_EXT, "").replace("\n", eol), saved);
            var folder = mock(org.eclipse.core.resources.IFolder.class);
            when(target.getParent()).thenReturn(folder);
            when(folder.findMember("BaseForm/Form.form")).thenReturn(mock(IFile.class));
            new FormFileEditor().setHandler(target, new FormFileEditor.HandlerSpec(null, "OnOpen", "ПриОткрытии", "After"));
            String xml = new String(saved.get(0), StandardCharsets.UTF_8);
            assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + eol));
            assertTrue(!xml.replace(eol, "").contains("\r") && !xml.replace(eol, "").contains("\n"));
            Element root = parse(saved.get(0)).getDocumentElement();
            Element handler = kids(root, "handlers").get(0);
            assertEquals("form:EventHandlerExtension", handler.getAttribute("xsi:type"));
            assertEquals("After", kids(handler, "callType").get(0).getTextContent());
            assertTrue(childNames(root).indexOf("handlers") < childNames(root).indexOf("extInfo"));
        }
    }

    @Test public void writeEvent_goesToExtInfo() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), null, "OnWriteAtServer", "ПриЗаписи");
        Element root = d.getDocumentElement();
        assertEquals(List.of(), events(root));
        assertEquals(List.of("OnReadAtServer", "OnWriteAtServer"), events(extInfo(root)));
    }

    @Test public void rootEvent_staysInRoot() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), null, "OnOpen", "ПриОткрытии");
        Element root = d.getDocumentElement();
        assertEquals(List.of("OnOpen"), events(root));
        assertEquals(List.of("OnReadAtServer"), events(extInfo(root)));
    }

    @Test public void fieldOnChange_staysOnItem() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Код", "OnChange", "КодПриИзменении");
        Element field = item(d, "Код");
        assertEquals(List.of("OnChange"), events(field));
        assertEquals(List.of(), events(extInfo(field)));
    }

    @Test public void fieldStartChoice_goesToExtInfo() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Код", "StartChoice", "КодНачалоВыбора");
        Element field = item(d, "Код");
        assertEquals(List.of(), events(field));
        assertEquals(List.of("StartChoice"), events(extInfo(field)));
    }

    @Test public void decorationClick_goesToExtInfo() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Надпись", "Click", "НадписьНажатие");
        Element deco = item(d, "Надпись");
        assertEquals(List.of(), events(deco));
        assertEquals(List.of("Click"), events(extInfo(deco)));
    }

    @Test public void groupPageChange_goesToExtInfo() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Страницы", "OnCurrentPageChange", "СтраницыПриСменеСтраницы");
        Element g = item(d, "Страницы");
        assertEquals(List.of(), events(g));
        assertEquals(List.of("OnCurrentPageChange"), events(extInfo(g)));
    }

    @Test public void tableSelection_staysOnItem() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Товары", "Selection", "ТоварыВыбор");
        Element t = item(d, "Товары");
        assertEquals(List.of("Selection"), events(t));
        assertNull(extInfo(t));
    }

    @Test public void tableOnGetData_goesToExtInfo() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Список", "OnGetDataAtServer", "СписокПриПолученииДанных");
        Element t = item(d, "Список");
        assertEquals(List.of("Selection"), events(t));
        assertEquals(List.of("OnGetDataAtServer"), events(extInfo(t)));
    }

    @Test public void tableOnGetData_withoutDynamicListExtInfo_refused() throws Exception {
        String msg = refusal(form(CATALOG_EXT, ""), "Товары", "OnGetDataAtServer");
        assertTrue(msg, msg.contains("DynamicListTableExtInfo"));
    }

    /** У формы без главного реквизита extInfo формы нет: отказ объясняет почему. */
    @Test public void writeEvent_noExtInfo_refused() throws Exception {
        String msg = refusal(form("", ""), null, "BeforeWrite");
        assertTrue(msg, msg.contains("extInfo"));
        assertTrue(msg, msg.contains("main attribute"));
        assertTrue(msg, msg.contains("BeforeWrite"));
    }

    /** Форма списка: у её extInfo нет событий записи, в корень их класть нельзя. */
    @Test public void writeEvent_dynamicListForm_refused() throws Exception {
        String msg = refusal(form("  <extInfo xsi:type=\"form:DynamicListFormExtInfo\"/>\n", ""),
            null, "OnWriteAtServer");
        assertTrue(msg, msg.contains("DynamicListFormExtInfo"));
    }

    /** Отчётные события: ключ — вид extInfo формы. */
    @Test public void reportEvent_requiresReportExtInfo() throws Exception {
        String report = "  <extInfo xsi:type=\"form:ReportFormExtInfo\">\n"
            + "    <reportResult>Результат</reportResult>\n  </extInfo>\n";
        Document d = set(form(report, ""), null, "OnLoadVariantAtServer", "ПриЗагрузкеВарианта");
        Element ext = extInfo(d.getDocumentElement());
        assertEquals(List.of("OnLoadVariantAtServer"), events(ext));
        assertEquals(List.of("handlers", "reportResult"), childNames(ext));
        String msg = refusal(form(CATALOG_EXT, ""), null, "OnLoadVariantAtServer");
        assertTrue(msg, msg.contains("CatalogFormExtInfo"));
    }

    @Test public void duplicateInExtInfo_refused() throws Exception {
        String msg = refusal(form(CATALOG_EXT, ""), null, "OnReadAtServer");
        assertTrue(msg, msg.contains("already exists"));
        msg = refusal(form(CATALOG_EXT, ""), "Артикул", "StartChoice");
        assertTrue(msg, msg.contains("already exists"));
    }

    /** Форма, испорченная прежней версией: событие записи лежит в корне, а должно быть в extInfo. */
    @Test public void duplicate_inWrongContainer_reported() throws Exception {
        String damaged = form(CATALOG_EXT,
            "  <handlers><event>OnWriteAtServer</event><name>ПриЗаписи</name></handlers>\n");
        String msg = refusal(damaged, null, "OnWriteAtServer");
        assertTrue(msg, msg.contains("already exists"));
        assertTrue(msg, msg.contains("not in extInfo"));
        // и наоборот: OnChange поля, лежащий в extInfo
        String damagedField = form(CATALOG_EXT, "").replace(
            "<autoMaxWidth>true</autoMaxWidth>",
            "<handlers><event>OnChange</event><name>КодПриИзменении</name></handlers>");
        msg = refusal(damagedField, "Код", "OnChange");
        assertTrue(msg, msg.contains("already exists"));
        assertTrue(msg, msg.contains("in extInfo"));
    }

    /**
     * Позиция в extInfo как в корпусе: {@code handlers} идут первыми, до остальных свойств
     * (в корпусе перед {@code <handlers>} в extInfo никогда не стоит другое свойство), новый
     * обработчик — после уже имеющихся.
     */
    @Test public void handlerPositionInExtInfo_matchesCorpus() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), null, "AfterWrite", "ПослеЗаписи");
        assertEquals(List.of("handlers", "handlers", "useForFoldersAndItems"),
            childNames(extInfo(d.getDocumentElement())));
        assertEquals(List.of("OnReadAtServer", "AfterWrite"), events(extInfo(d.getDocumentElement())));

        d = set(form(CATALOG_EXT, ""), "Код", "StartChoice", "КодНачалоВыбора");
        assertEquals(List.of("handlers", "autoMaxWidth"), childNames(extInfo(item(d, "Код"))));

        d = set(form(CATALOG_EXT, ""), "Артикул", "Clearing", "АртикулОчистка");
        assertEquals(List.of("handlers", "handlers", "maxWidth"), childNames(extInfo(item(d, "Артикул"))));
        assertEquals(List.of("StartChoice", "Clearing"), events(extInfo(item(d, "Артикул"))));
    }

    @Test public void fieldWithoutExtInfo_inputField_createsInputFieldExtInfo() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "БезExtInfo", "StartChoice", "Н");
        Element ext = extInfo(item(d, "БезExtInfo"));
        assertNotNull(ext);
        assertEquals("form:InputFieldExtInfo",
            ext.getAttributeNS("http://www.w3.org/2001/XMLSchema-instance", "type"));
        assertEquals(List.of("StartChoice"), events(ext));
        assertEquals("handlers", childNames(ext).get(0));
    }

    @Test public void fieldWithoutExtInfo_unknownKind_refused() throws Exception {
        String msg = refusal(form(CATALOG_EXT, ""), "Картинка", "StartChoice");
        assertTrue(msg, msg.contains("extInfo"));
    }

    @Test public void buttonEvent_staysOnItem() throws Exception {
        Document d = set(form(CATALOG_EXT, ""), "Кнопка", "Click", "КнопкаНажатие");
        assertEquals(List.of("Click"), events(item(d, "Кнопка")));
    }
}
