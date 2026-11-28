package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.assertEquals;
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
import java.util.concurrent.TimeoutException;
import org.eclipse.core.resources.IFile;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors;

/** T75: запись формы не затирает несохранённые правки в открытом редакторе форм. */
public class FormFileEditorTest {

    private static final String XML = ""
        + "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<form:Form xmlns:form=\"http://g5.1c.ru/v8/dt/form\""
        + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n"
        + "  <attributes><name>Объект</name><id>1</id></attributes>\n"
        + "  <extInfo xsi:type=\"form:CatalogFormExtInfo\">\n"
        + "    <useForFoldersAndItems>Items</useForFoldersAndItems>\n"
        + "  </extInfo>\n"
        + "</form:Form>\n";

    private static IFile formFile(List<byte[]> saved) throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        var workspace = mock(org.eclipse.core.resources.IWorkspace.class);
        when(file.getWorkspace()).thenReturn(workspace);
        doAnswer(inv -> {
            inv.<org.eclipse.core.runtime.ICoreRunnable>getArgument(0).run(new org.eclipse.core.runtime.NullProgressMonitor());
            return null;
        }).when(workspace).run(any(org.eclipse.core.runtime.ICoreRunnable.class), any(), org.mockito.ArgumentMatchers.anyInt(), any());
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Form.form"));
        when(file.getContents()).thenAnswer(inv -> (InputStream) new ByteArrayInputStream(
            saved.isEmpty() ? XML.getBytes(StandardCharsets.UTF_8) : saved.get(saved.size() - 1)));
        doAnswer(inv -> {
            saved.add(((InputStream) inv.getArgument(0)).readAllBytes());
            return null;
        }).when(file).setContents(any(InputStream.class), anyBoolean(), anyBoolean(), any());
        return file;
    }

    private static OpenEditors probing(boolean dirty) {
        return new OpenEditors() {
            @Override
            protected java.util.Optional<EditorBuffers.BufferState> probe(IFile file) {
                return dirty ? java.util.Optional.of(new EditorBuffers.BufferState(null, true, false))
                    : java.util.Optional.empty();
            }
        };
    }

    private static final FormFileEditor.HandlerSpec SPEC = new FormFileEditor.HandlerSpec(null, "OnWriteAtServer", "ПриЗаписи");

    private static final FormFileEditor.FieldSpec EXT_FIELD = new FormFileEditor.FieldSpec(
            "Поле", "Объект.знд_Флаг", null, "Мой флаг", "CheckBoxField");

    @Test
    public void borrowedForm_extensionAttributePath_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        IFile file = formFile(saved);
        var editor = new FormFileEditor(null, null, probing(false));
        try {
            editor.addCheckedField(file, EXT_FIELD, () -> true);
            fail("EDT пропустил бы путь при экспорте");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ПриСозданииНаСервере"));
        }
        org.junit.Assert.assertArrayEquals(XML.getBytes(StandardCharsets.UTF_8), saved.get(saved.size() - 1));
    }

    @Test
    public void ownAttribute_passes() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        IFile file = formFile(saved);
        new FormFileEditor(null, null, probing(false)).addCheckedField(file, EXT_FIELD, () -> false);
        org.junit.Assert.assertEquals(1, saved.size());
        assertTrue(new String(saved.get(0), StandardCharsets.UTF_8).contains("знд_Флаг"));
    }

    @Test
    public void generateProgrammaticField_writesHandler() throws Exception {
        List<byte[]> formWrites = new ArrayList<>(), moduleWrites = new ArrayList<>();
        IFile form = formFile(formWrites);
        IFile module = formFile(moduleWrites);
        when(module.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Module.bsl"));
        when(module.exists()).thenReturn(true);
        when(module.getContents()).thenAnswer(inv -> new ByteArrayInputStream(moduleWrites.isEmpty() ? new byte[0] : moduleWrites.get(moduleWrites.size() - 1)));
        var editor = new FormFileEditor(null, null, probing(false));
        editor.addProgrammaticField(form, module, EXT_FIELD);
        String xml = new String(formWrites.get(0), StandardCharsets.UTF_8);
        String bsl = new String(moduleWrites.get(0), StandardCharsets.UTF_8);
        assertTrue(xml.contains("EventHandlerExtension") && xml.contains("OnCreateAtServer") && xml.contains("After"));
        assertTrue(bsl.contains("Элементы.Добавить") && bsl.contains("Объект.знд_Флаг") && bsl.contains("ВидПоляФормы.ПолеФлажка"));
        org.junit.Assert.assertFalse(xml.contains("Объект.знд_Флаг"));
        editor.addProgrammaticField(form, module, EXT_FIELD);
        org.junit.Assert.assertEquals(1, formWrites.size());
        org.junit.Assert.assertEquals(1, moduleWrites.size());
        var conflict = new FormFileEditor.FieldSpec("поле", "Объект.Другое", null, null, "InputField");
        try {
            editor.addProgrammaticField(form, module, conflict);
            fail("Имена полей платформы нечувствительны к регистру");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("уже создаётся"));
        }
    }

    @Test
    public void concurrentModuleSave_restoresBindingAndPreservesUserModule() throws Exception {
        List<byte[]> formWrites = new ArrayList<>(), moduleWrites = new ArrayList<>();
        IFile form = formFile(formWrites), module = formFile(moduleWrites);
        when(module.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Module.bsl"));
        when(module.getContents()).thenAnswer(inv -> new ByteArrayInputStream(new byte[0]));
        when(module.getModificationStamp()).thenReturn(10L, 11L);
        try {
            new FormFileEditor(null, null, probing(false)).addProgrammaticField(form, module, EXT_FIELD);
            fail("Сохранение модуля пользователем должно отменить привязку");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("изменился"));
        }
        assertTrue(moduleWrites.isEmpty());
        org.junit.Assert.assertArrayEquals(XML.getBytes(StandardCharsets.UTF_8), formWrites.get(formWrites.size() - 1));
    }

    @Test
    public void existingAfterHandler_keepsItsBodyAndReceivesArguments() throws Exception {
        List<byte[]> formWrites = new ArrayList<>(), moduleWrites = new ArrayList<>();
        IFile form = formFile(formWrites), module = formFile(moduleWrites);
        String binding = "<handlers xsi:type=\"form:EventHandlerExtension\"><event>OnCreateAtServer</event>"
                + "<name>МойПосле</name><callType>After</callType></handlers>";
        formWrites.add(XML.replace("<extInfo ", binding + "<extInfo ").getBytes(StandardCharsets.UTF_8));
        String previous = "&НаСервере\nПроцедура МойПосле(А, Б)\n    Возврат;\nКонецПроцедуры\n";
        when(module.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/Catalogs/X/Forms/Y/Module.bsl"));
        when(module.getContents()).thenAnswer(inv -> new ByteArrayInputStream(previous.getBytes(StandardCharsets.UTF_8)));
        String handler = new FormFileEditor(null, null, probing(false)).addProgrammaticField(form, module, EXT_FIELD);
        String source = new String(moduleWrites.get(0), StandardCharsets.UTF_8);
        assertTrue(source.contains(previous));
        assertTrue(source.contains("МойПосле(Отказ, СтандартнаяОбработка);"));
        assertTrue(new String(formWrites.get(1), StandardCharsets.UTF_8).contains("<name>" + handler + "</name>"));
    }

    private static String attributeXml(FormFileEditor.AttributeSpec spec) throws Exception {
        List<byte[]> writes = new ArrayList<>();
        new FormFileEditor(null, null, probing(false)).addAttribute(formFile(writes), spec);
        return new String(writes.get(0), StandardCharsets.UTF_8);
    }

    @Test public void valueTable_withColumns() throws Exception {
        for (String type : List.of("ValueTable", "ValueTree")) {
            var column = new FormFileEditor.ColumnSpec("Сумма", "Number(10,2)", "Сумма");
            String xml = attributeXml(new FormFileEditor.AttributeSpec("Строки", type, null, false, false,
                    List.of(column), List.of(), null));
            assertTrue(xml.contains("<columns>") && xml.contains("<name>Сумма</name>") && xml.contains("<scale>2</scale>"));
        }
    }

    @Test public void valueList_withItemType() throws Exception {
        String xml = attributeXml(new FormFileEditor.AttributeSpec("Значения", "ValueList", null, false, false,
                List.of(), List.of("String(40)", "CatalogRef.Контрагенты"), null));
        assertTrue(xml.contains("form:ValueListExtInfo") && xml.contains("<itemValueType>")
                && xml.contains("<types>CatalogRef.Контрагенты</types>") && xml.contains("<length>40</length>"));
    }

    @Test public void definedType_accepted() throws Exception {
        for (String type : List.of("DefinedType.Представление", "FormattedString")) {
            assertTrue(attributeXml(new FormFileEditor.AttributeSpec("Значение", type, null, false))
                    .contains("<types>" + type + "</types>"));
        }
    }

    @Test public void dynamicList_hasExtInfo() throws Exception {
        var spec = new FormFileEditor.AttributeSpec("Список", "DynamicList", null, false, false,
                List.of(), List.of(), "Catalog.Товары");
        String xml = attributeXml(spec);
        assertTrue(xml.contains("form:DynamicListExtInfo") && xml.contains("<mainTable>Catalog.Товары</mainTable>")
                && xml.contains("<autoFillAvailableFields>true</autoFillAvailableFields>"));
    }

    @Test public void table_hasAllCompanions() throws Exception {
        List<byte[]> writes = new ArrayList<>();
        IFile file = formFile(writes);
        var editor = new FormFileEditor(null, null, probing(false));
        editor.addTable(file, new FormFileEditor.TableSpec("Таблица", "Строки", null, null));
        var doc = ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles.read(file);
        var table = (org.w3c.dom.Element) doc.getElementsByTagName("items").item(0);
        for (String tag : List.of("autoCommandBar", "searchStringAddition", "viewStatusAddition", "searchControlAddition",
                "contextMenu", "extendedTooltip", "header")) {
            assertTrue(tag, table.getElementsByTagName(tag).getLength() > 0);
        }
        for (String tag : List.of("headerHeight", "footerHeight")) {
            assertEquals("1", table.getElementsByTagName(tag).item(0).getTextContent());
        }
        var ids = doc.getElementsByTagName("id");
        var used = new java.util.HashSet<String>();
        for (int i = 0; i < ids.getLength(); i++) assertTrue(used.add(ids.item(i).getTextContent()));
        editor.addField(file, new FormFileEditor.FieldSpec("Колонка", "Строки.Сумма", "Таблица", null));
        assertTrue(new String(writes.get(1), StandardCharsets.UTF_8).contains("<editMode>Auto</editMode>"));
    }

    @Test public void invalidCollectionOptions_leaveFormUntouched() throws Exception {
        var name = new FormFileEditor.ColumnSpec("Цена", "Number", null);
        var duplicate = new FormFileEditor.ColumnSpec("цена", "String", null);
        for (var spec : List.of(
                new FormFileEditor.AttributeSpec("X", "ValueTable", null, false, false, List.of(name, duplicate), List.of(), null),
                new FormFileEditor.AttributeSpec("X", "String", null, false, false, List.of(name), List.of(), null),
                new FormFileEditor.AttributeSpec("X", "DynamicList", null, false),
                new FormFileEditor.AttributeSpec("X", " DynamicList ", null, false),
                new FormFileEditor.AttributeSpec("X", "DynamicList()", null, false),
                new FormFileEditor.AttributeSpec("X", "ValueTable", null, false, false,
                        List.of(new FormFileEditor.ColumnSpec("Код", "String(буквы)", null)), List.of(), null),
                new FormFileEditor.AttributeSpec("X", "ValueList", null, false, false, List.of(), List.of("Number(10,два)"), null),
                new FormFileEditor.AttributeSpec("X", "ValueTable", null, false, false, List.of(), List.of("Date"), null))) {
            List<byte[]> writes = new ArrayList<>();
            try {
                new FormFileEditor(null, null, probing(false)).addAttribute(formFile(writes), spec);
                fail("Некорректный состав реквизита принят");
            } catch (ToolException expected) {
                assertTrue(writes.isEmpty());
            }
        }
    }

    @Test public void tableCompanionNameConflict_refusesWholeTable() throws Exception {
        List<byte[]> writes = new ArrayList<>();
        IFile file = formFile(writes);
        var editor = new FormFileEditor(null, null, probing(false));
        editor.addField(file, new FormFileEditor.FieldSpec("таблицаСтрокаПоиска", "Объект", null, null));
        try {
            editor.addTable(file, new FormFileEditor.TableSpec("Таблица", "Строки", null, null));
            fail("Таблица создала бы повторное имя дополнения");
        } catch (ToolException expected) {
            org.junit.Assert.assertEquals(1, writes.size());
        }
    }

    @Test public void pages_hasTabsOnTop() throws Exception {
        List<byte[]> writes = new ArrayList<>();
        new FormFileEditor(null, null, probing(false)).addGroup(formFile(writes),
                new FormFileEditor.GroupSpec("Разделы", "Pages", null, null));
        assertTrue(new String(writes.get(0), StandardCharsets.UTF_8).contains("<pagesRepresentation>TabsOnTop</pagesRepresentation>"));
    }

    @Test
    public void openDirtyFormEditor_refused() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        try {
            new FormFileEditor(null, null, probing(true)).setHandler(formFile(saved), SPEC);
            fail("форма с несохранёнными правками в редакторе обязана давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Form.form"));
            assertTrue(e.getMessage(), e.getMessage().contains("unsaved"));
        }
        assertTrue("файл не должен записываться при отказе", saved.isEmpty());
    }

    @Test
    public void closedOrCleanFormEditor_writes() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor(null, null, probing(false)).setHandler(formFile(saved), SPEC);
        assertEquals(1, saved.size());
    }

    @Test
    public void probeTimeout_refusedNothingWritten() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        OpenEditors busyUi = new OpenEditors() {
            @Override
            protected java.util.Optional<EditorBuffers.BufferState> probe(IFile file) throws TimeoutException {
                throw new TimeoutException("UI занят");
            }
        };
        try {
            new FormFileEditor(null, null, busyUi).setHandler(formFile(saved), SPEC);
            fail("занятый интерфейс: запись вслепую запрещена");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("повторите"));
        }
        assertTrue(saved.isEmpty());
    }

    @Test
    public void workbenchBundleMissing_writes() throws Exception {
        List<byte[]> saved = new ArrayList<>();
        OpenEditors noBundle = new OpenEditors() {
            @Override
            protected java.util.Optional<EditorBuffers.BufferState> probe(IFile file) {
                throw new NoClassDefFoundError("org/eclipse/ui/PlatformUI");
            }
        };
        new FormFileEditor(null, null, noBundle).setHandler(formFile(saved), SPEC);
        assertEquals(1, saved.size());
    }

    @Test
    public void defaultProbe_headless_doesNotBlockOrFail() throws Exception {
        // Без окна workbench открытых редакторов нет: запись проходит, пробник не виснет.
        List<byte[]> saved = new ArrayList<>();
        new FormFileEditor().setHandler(formFile(saved), SPEC);
        assertEquals(1, saved.size());
    }
}
