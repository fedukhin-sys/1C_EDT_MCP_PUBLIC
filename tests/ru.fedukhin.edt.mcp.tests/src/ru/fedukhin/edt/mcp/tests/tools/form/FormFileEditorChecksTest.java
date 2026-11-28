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
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

/**
 * T96: проверки при правке формы (A32, A34): имя элемента уникально по всей форме без учёта регистра,
 * главный реквизит один, ссылка на команду не битая, булево поле это {@code CheckBoxField}, колонка
 * динамического списка регистрируется в {@code notDefaultUseAlwaysAttributes}.
 */
public class FormFileEditorChecksTest {

    private static final String FORM = ""
        + "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<form:Form xmlns:form=\"http://g5.1c.ru/v8/dt/form\""
        + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n"
        + "  <items xsi:type=\"form:FormGroup\">\n"
        + "    <name>ГруппаШапка</name>\n"
        + "    <id>1</id>\n"
        + "    <items xsi:type=\"form:FormField\"><name>Поле</name><id>2</id>"
        + "<contextMenu><name>ПолеКонтекстноеМеню</name><id>20</id></contextMenu></items>\n"
        + "    <type>UsualGroup</type>\n"
        + "  </items>\n"
        + "  <items xsi:type=\"form:Table\">\n"
        + "    <name>СписокТаблица</name>\n"
        + "    <id>3</id>\n"
        + "    <autoCommandBar><name>СписокКоманднаяПанель</name><id>4</id></autoCommandBar>\n"
        + "  </items>\n"
        + "  <autoCommandBar><name>ФормаКоманднаяПанель</name><id>5</id></autoCommandBar>\n"
        + "  <attributes><name>Список</name><id>6</id>"
        + "<valueType><types>DynamicList</types></valueType>"
        + "<view><common>true</common></view><edit><common>true</common></edit>"
        + "<notDefaultUseAlwaysAttributes xsi:type=\"form:DataPath\"><segments>Список.Код</segments>"
        + "</notDefaultUseAlwaysAttributes>"
        + "<main>true</main>"
        + "<extInfo xsi:type=\"form:DynamicListExtInfo\"><queryText>q</queryText></extInfo></attributes>\n"
        + "  <attributes><name>Флаг</name><id>7</id><valueType><types>Boolean</types></valueType></attributes>\n"
        + "  <attributes><name>Текст</name><id>8</id><valueType><types>String</types></valueType></attributes>\n"
        + "  <formCommands><name>Выполнить</name><id>9</id></formCommands>\n"
        + "</form:Form>\n";

    private static IFile formFile(List<byte[]> saved) throws Exception {
        IFile file = mock(IFile.class);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Form.form"));
        when(file.getContents()).thenAnswer(inv -> (InputStream) new ByteArrayInputStream(
            saved.isEmpty() ? FORM.getBytes(StandardCharsets.UTF_8) : saved.get(saved.size() - 1)));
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

    private static Element byName(Document doc, String tag, String name) {
        NodeList all = doc.getElementsByTagName(tag);
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            if (name.equals(child(e, "name"))) return e;
        }
        return null;
    }

    private static String child(Element e, String tag) {
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element c && tag.equals(c.getTagName())) return c.getTextContent();
        }
        return null;
    }

    private static List<String> childTags(Element e) {
        List<String> tags = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element c) tags.add(c.getTagName());
        }
        return tags;
    }

    private static void refused(List<byte[]> saved, String fragment, ThrowingRun run) throws Exception {
        try {
            run.run();
            fail("ожидался отказ: " + fragment);
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(fragment));
        }
        assertTrue("при отказе файл не пишется", saved.isEmpty());
    }

    private interface ThrowingRun { void run() throws Exception; }

    // --- имена элементов ---

    @Test
    public void duplicateName_acrossForm_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        // «Поле» лежит внутри группы, новое поле — в корне: прежняя проверка по соседям пропускала.
        refused(saved, "already exists", () -> new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("Поле", "Текст", null, null)));
    }

    @Test
    public void duplicateName_otherCase_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "case-insensitively", () -> new FormFileEditor().addGroup(formFile(saved),
            new FormFileEditor.GroupSpec("ГРУППАШАПКА", "UsualGroup", null, null)));
    }

    @Test
    public void name_ofCommandBar_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "command bars", () -> new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("СписокКоманднаяПанель", "Текст", null, null)));
    }

    @Test
    public void name_ofContextMenu_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "already exists", () -> new FormFileEditor().addButton(formFile(saved),
            new FormFileEditor.ButtonSpec("ПолеКонтекстноеМеню", "Выполнить", null, null)));
    }

    @Test
    public void attributeAndItem_sameName_allowed() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        // «Текст» — реквизит; элемент с таким именем допустим: области имён разные.
        new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("Текст", "Текст", null, null));
        assertNotNull(byName(parse(saved.get(0)), "items", "Текст"));
    }

    @Test
    public void attribute_sameNameOtherCase_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "case-insensitive", () -> new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("текст", "String(10)", null, false)));
    }

    @Test
    public void itemNamedLikeAttribute_butAttributeNamedLikeItem_allowed() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("Поле", "String(10)", null, false));
        assertNotNull(byName(parse(saved.get(0)), "attributes", "Поле"));
    }

    // --- главный реквизит ---

    @Test
    public void secondMain_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "main attribute 'Список'", () -> new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("Второй", "Boolean", null, true)));
    }

    @Test
    public void secondMain_replaceMain_takesFlagAway() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("Второй", "Boolean", null, true, true));
        Document doc = parse(saved.get(0));
        assertNull("у прежнего признак снят", child(byName(doc, "attributes", "Список"), "main"));
        assertEquals("true", child(byName(doc, "attributes", "Второй"), "main"));
    }

    @Test
    public void replaceMain_removesSavedDataOfPreviousMain() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        IFile file = formFile(saved);
        new FormFileEditor().addAttribute(file, new FormFileEditor.AttributeSpec("Второй", "Boolean", null, true, true));
        new FormFileEditor().addAttribute(file, new FormFileEditor.AttributeSpec("Третий", "Boolean", null, true, true));
        Document doc = parse(saved.get(1));
        Element second = byName(doc, "attributes", "Второй");
        assertNull(child(second, "main"));
        assertNull("savedData шёл вместе с main", child(second, "savedData"));
        assertEquals("true", child(byName(doc, "attributes", "Третий"), "savedData"));
    }

    @Test
    public void adoptedForm_unknownFormCommand_warnsNotRefuses() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<form:Form xmlns:form=\"http://g5.1c.ru/v8/dt/form\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n"
            + "  <objectBelonging>Adopted</objectBelonging>\n"
            + "  <autoCommandBar><name>ФормаКоманднаяПанель</name><id>5</id></autoCommandBar>\n"
            + "</form:Form>\n";
        List<byte[]> saved = new ArrayList<>();
        IFile file = mock(IFile.class);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Form.form"));
        when(file.getContents()).thenAnswer(inv -> (InputStream) new ByteArrayInputStream(
            saved.isEmpty() ? xml.getBytes(StandardCharsets.UTF_8) : saved.get(saved.size() - 1)));
        doAnswer(inv -> {
            saved.add(((InputStream) inv.getArgument(0)).readAllBytes());
            return null;
        }).when(file).setContents(any(InputStream.class), anyBoolean(), anyBoolean(), any());

        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        List<String> warnings;
        try {
            new FormFileEditor().addButton(file, new FormFileEditor.ButtonSpec("К", "КомандаОсновной", null, null));
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals("запись идёт", 1, saved.size());
        assertEquals(warnings.toString(), 1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).contains("adopted"));
    }

    @Test
    public void notMain_addsWithoutConflict() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("Второй", "Boolean", null, false));
        assertNull(child(byName(parse(saved.get(0)), "attributes", "Второй"), "main"));
    }

    @Test
    public void arrayType_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "Array", () -> new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("Массив", "Array", null, false)));
    }

    @Test
    public void structureType_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "Structure", () -> new FormFileEditor().addAttribute(formFile(saved),
            new FormFileEditor.AttributeSpec("Структура", "Structure", null, false)));
    }

    // --- ссылки на команды ---

    @Test
    public void itemStandardCommand_resolved() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        FormFileEditor.ButtonResult res = new FormFileEditor().addButton(formFile(saved),
            new FormFileEditor.ButtonSpec("КнопкаНайти", "Form.Item.СписокТаблица.StandardCommand.Find",
                "ФормаКоманднаяПанель", null));
        assertEquals("ссылка остаётся как есть, без префикса Form.Command.",
            "Form.Item.СписокТаблица.StandardCommand.Find", res.commandName());
        assertEquals("Form.Item.СписокТаблица.StandardCommand.Find",
            child(byName(parse(saved.get(0)), "items", "КнопкаНайти"), "commandName"));
    }

    @Test
    public void itemStandardCommand_unknownItem_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "not found", () -> new FormFileEditor().addButton(formFile(saved),
            new FormFileEditor.ButtonSpec("К", "Form.Item.Нет.StandardCommand.Find", null, null)));
    }

    @Test
    public void unknownCommandForm_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "add_form_command", () -> new FormFileEditor().addButton(formFile(saved),
            new FormFileEditor.ButtonSpec("К", "НетТакой", null, null)));
    }

    @Test
    public void knownCommandForm_ok() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addButton(formFile(saved), new FormFileEditor.ButtonSpec("К", "Выполнить", null, null));
        assertEquals("Form.Command.Выполнить", child(byName(parse(saved.get(0)), "items", "К"), "commandName"));
    }

    // --- вид поля ---

    @Test
    public void booleanAttribute_checkBoxField() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addField(formFile(saved), new FormFileEditor.FieldSpec("ФлагПоле", "Флаг", null, null));
        Element field = byName(parse(saved.get(0)), "items", "ФлагПоле");
        assertEquals("CheckBoxField", child(field, "type"));
        Element ext = null;
        for (Node n = field.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "extInfo".equals(e.getTagName())) ext = e;
        }
        assertNotNull(ext);
        assertEquals("form:CheckBoxFieldExtInfo",
            ext.getAttributeNS("http://www.w3.org/2001/XMLSchema-instance", "type"));
    }

    @Test
    public void stringAttribute_inputField() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addField(formFile(saved), new FormFileEditor.FieldSpec("ТекстПоле", "Текст", null, null));
        assertEquals("InputField", child(byName(parse(saved.get(0)), "items", "ТекстПоле"), "type"));
    }

    @Test
    public void explicitFieldType_used() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        // Реквизит объекта: тип без метаданных неизвестен, явный fieldType решает.
        new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("Активность", "Объект.Активность", null, null, "CheckBoxField"));
        assertEquals("CheckBoxField", child(byName(parse(saved.get(0)), "items", "Активность"), "type"));
    }

    @Test
    public void explicitFieldType_unknown_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        refused(saved, "fieldType", () -> new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("Х", "Текст", null, null, "Слайдер")));
    }

    // --- колонка динамического списка ---

    @Test
    public void dynamicListColumn_registersUseAlways() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("СписокСсылка", "Список.Ссылка", null, null));
        Element list = byName(parse(saved.get(0)), "attributes", "Список");
        List<String> segments = new ArrayList<>();
        for (Node n = list.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "notDefaultUseAlwaysAttributes".equals(e.getTagName())) {
                assertEquals("form:DataPath", e.getAttributeNS("http://www.w3.org/2001/XMLSchema-instance", "type"));
                segments.add(child(e, "segments"));
            }
        }
        assertEquals(List.of("Список.Код", "Список.Ссылка"), segments);
        assertEquals("узлы идут после edit и до main",
            List.of("name", "id", "valueType", "view", "edit", "notDefaultUseAlwaysAttributes",
                "notDefaultUseAlwaysAttributes", "main", "extInfo"), childTags(list));
    }

    @Test
    public void dynamicListColumn_alreadyRegistered_notDuplicated() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addField(formFile(saved), new FormFileEditor.FieldSpec("КодПоле", "Список.Код", null, null));
        Element list = byName(parse(saved.get(0)), "attributes", "Список");
        assertEquals(1, list.getElementsByTagName("notDefaultUseAlwaysAttributes").getLength());
    }

    @Test
    public void nestedRefPath_notRegistered() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("СсылкаНаим", "Список.Ссылка.Наименование", null, null));
        Element list = byName(parse(saved.get(0)), "attributes", "Список");
        assertEquals(1, list.getElementsByTagName("notDefaultUseAlwaysAttributes").getLength());
    }

    @Test
    public void objectAttributePath_notRegistered() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().addField(formFile(saved),
            new FormFileEditor.FieldSpec("Наим", "Объект.Наименование", null, null));
        assertEquals(1, byName(parse(saved.get(0)), "attributes", "Список")
            .getElementsByTagName("notDefaultUseAlwaysAttributes").getLength());
    }
}
