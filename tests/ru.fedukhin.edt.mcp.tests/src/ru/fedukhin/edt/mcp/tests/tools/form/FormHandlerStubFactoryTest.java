package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.*;

import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.form.internal.FormHandlerStubFactory;

/**
 * BUG-06: stub procedure has the correct annotation ({@code &НаСервере}/{@code &НаКлиенте})
 * and the standard parameter signature for the bound event.
 */
public class FormHandlerStubFactoryTest {

    private static final String NL = "\n";

    @Test public void onCreateAtServer_isServerWithCancelAndStandardProcessing() {
        String stub = FormHandlerStubFactory.stub("OnCreateAtServer", "ПриСозданииНаСервере");
        assertTrue(stub, stub.startsWith("&НаСервере\n"));
        assertTrue(stub, stub.contains("Процедура ПриСозданииНаСервере(Отказ, СтандартнаяОбработка)"));
        assertTrue(stub, stub.contains("КонецПроцедуры"));
        assertTrue(FormHandlerStubFactory.isServerEvent("OnCreateAtServer"));
    }

    @Test public void onOpen_isClientWithCancel() {
        String stub = FormHandlerStubFactory.stub("OnOpen", "ПриОткрытии");
        assertTrue(stub, stub.startsWith("&НаКлиенте\n"));
        assertTrue(stub, stub.contains("Процедура ПриОткрытии(Отказ)"));
        assertFalse(FormHandlerStubFactory.isServerEvent("OnOpen"));
    }

    @Test public void beforeWriteAtServer_hasThreeParams() {
        String stub = FormHandlerStubFactory.stub("BeforeWriteAtServer", "ПередЗаписьюНаСервере");
        assertTrue(stub, stub.contains("(Отказ, ТекущийОбъект, ПараметрыЗаписи)"));
        assertTrue(FormHandlerStubFactory.isServerEvent("BeforeWriteAtServer"));
    }

    @Test public void beforeClose_clientWithFourParams() {
        String stub = FormHandlerStubFactory.stub("BeforeClose", "ПередЗакрытием");
        assertTrue(stub, stub.startsWith("&НаКлиенте"));
        assertTrue(stub, stub.contains("(Отказ, ЗавершениеРаботы, ТекстПредупреждения, СтандартнаяОбработка)"));
    }

    @Test public void notificationProcessing_clientWithThreeParams() {
        String stub = FormHandlerStubFactory.stub("NotificationProcessing", "ОбработкаОповещения");
        assertTrue(stub, stub.contains("(ИмяСобытия, Параметр, Источник)"));
    }

    @Test public void itemOnChange_clientWithItem() {
        String stub = FormHandlerStubFactory.stub("OnChange", "ПолеНаименованиеПриИзменении");
        assertTrue(stub, stub.startsWith("&НаКлиенте"));
        assertTrue(stub, stub.contains("(Элемент)"));
    }

    @Test public void buttonClick_clientWithItemAndStandardProcessing() {
        String stub = FormHandlerStubFactory.stub("Click", "КнопкаНажатие");
        assertTrue(stub, stub.contains("(Элемент, СтандартнаяОбработка)"));
    }

    @Test public void command_clientWithCommandParam() {
        String stub = FormHandlerStubFactory.stub("Command", "МояКоманда");
        assertTrue(stub, stub.startsWith("&НаКлиенте"));
        assertTrue(stub, stub.contains("(Команда)"));
    }

    @Test public void unknownEvent_fallsBackToClientItemSignature() {
        String stub = FormHandlerStubFactory.stub("SomeUnknownEvent", "Обработчик");
        assertTrue(stub, stub.startsWith("&НаКлиенте"));
        assertTrue(stub, stub.contains("Процедура Обработчик(Элемент)"));
    }

    @Test public void stub_endsWithKonecProcedureAndNewline() {
        String stub = FormHandlerStubFactory.stub("OnOpen", "ПриОткрытии");
        assertTrue(stub.endsWith("КонецПроцедуры\n"));
    }

    @Test public void stub_containsTodoComment() {
        String stub = FormHandlerStubFactory.stub("OnOpen", "ПриОткрытии");
        assertTrue(stub, stub.contains("// TODO: implement"));
    }

    @Test public void isServerEvent_unknownIsFalse() {
        assertFalse(FormHandlerStubFactory.isServerEvent("Click"));
        assertFalse(FormHandlerStubFactory.isServerEvent("DoesNotExist"));
    }

    /** Событие с суффиксом AtServer — серверное, даже если его нет в таблице сигнатур. */
    @Test public void unknownAtServerEvent_isServer() {
        assertTrue(FormHandlerStubFactory.isServerEvent("OnSaveVariantAtServer"));
        assertTrue(FormHandlerStubFactory.isServerEvent("СовсемНовоеСобытиеAtServer"));
        String stub = FormHandlerStubFactory.stub("OnSaveVariantAtServer", "ПриСохраненииВарианта");
        assertTrue(stub, stub.startsWith("&НаСервере" + NL));
        assertFalse(FormHandlerStubFactory.isServerEvent("OnGetData"));
    }

    /** Все события корпуса UT-Demo (4854 форм): директива по суффиксу, а не по белому списку. */
    @Test public void stubCoversCorpusEvents() {
        String[] corpus = {
            "OnCreateAtServer", "OnOpen", "NotificationProcessing", "OnClose", "BeforeClose",
            "FillCheckProcessingAtServer", "ChoiceProcessing", "URLProcessing", "NewWriteProcessing",
            "ExternalEvent", "OnReopen", "BeforeLoadDataFromSettingsAtServer",
            "OnLoadDataFromSettingsAtServer", "OnSaveDataInSettingsAtServer", "NavigationProcessing",
            "OnMainServerAvailabilityChange", "URLGetProcessing", "URLListGetProcessing",
            "OnChangeDisplaySettings", "OnReadAtServer", "AfterWriteAtServer", "AfterWrite",
            "BeforeWriteAtServer", "BeforeWrite", "OnWriteAtServer", "OnLoadUserSettingsAtServer",
            "OnSaveUserSettingsAtServer", "OnLoadVariantAtServer", "OnUpdateUserSettingSetAtServer",
            "BeforeLoadVariantAtServer", "BeforeLoadUserSettingsAtServer", "OnSaveVariantAtServer",
            "OnChange", "StartChoice", "Clearing", "AutoComplete", "Click", "TextEditEnd", "Opening",
            "Creating", "EditTextChange", "OnClick", "Tuning", "DetailProcessing", "Selection",
            "DocumentComplete", "OnActivate", "StartListChoice", "AdditionalDetailProcessing",
            "OnPeriodOutput", "Drag", "MultipleValueOpening", "OnChangeAreaContent", "DragCheck",
            "BeforePrint", "OnActivateRow", "BeforeAddRow", "BeforeDeleteRow", "OnStartEdit",
            "BeforeRowChange", "AfterDeleteRow", "OnEditEnd", "OnActivateCell", "ValueChoice",
            "DragStart", "BeforeEditEnd", "BeforeExpand", "DragEnd", "BeforeCollapse",
            "OnActivateField", "RefreshRequestProcessing", "OnCurrentParentChange",
            "OnGetDataAtServer", "OnCurrentPageChange"};
        for (String event : corpus) {
            String stub = FormHandlerStubFactory.stub(event, "Обработчик");
            boolean server = event.endsWith("AtServer");
            assertEquals(event, server, FormHandlerStubFactory.isServerEvent(event));
            String directive = event.equals("OnGetDataAtServer") ? "&НаСервереБезКонтекста"
                : server ? "&НаСервере" : "&НаКлиенте";
            assertTrue(event + ": " + stub, stub.startsWith(directive + NL));
            assertTrue(event + ": " + stub, stub.contains("Процедура Обработчик("));
        }
        // сигнатуры событий поля: не запасная (Элемент)
        assertTrue(FormHandlerStubFactory.stub("StartChoice", "Н")
            .contains("(Элемент, ДанныеВыбора, СтандартнаяОбработка)"));
        assertTrue(FormHandlerStubFactory.stub("Clearing", "Н").contains("(Элемент, СтандартнаяОбработка)"));
        assertTrue(FormHandlerStubFactory.stub("Selection", "Н")
            .contains("(Элемент, ВыбраннаяСтрока, Поле, СтандартнаяОбработка)"));
    }

    /**
     * Синтакс-помощник, «Расширение таблицы формы для динамического списка.ПриПолученииДанныхНаСервере»:
     * директива обязана быть {@code &НаСервереБезКонтекста}, параметры — имя элемента, настройки, строки.
     */
    @Test public void onGetDataAtServer_contextlessDirectiveAndSignature() {
        assertEquals("&НаСервереБезКонтекста" + NL
            + "Процедура СписокПриПолученииДанныхНаСервере(ИмяЭлемента, Настройки, Строки)" + NL
            + "\t// TODO: implement" + NL + "КонецПроцедуры" + NL,
            FormHandlerStubFactory.stub("OnGetDataAtServer", "СписокПриПолученииДанныхНаСервере"));
        assertTrue("серверное, хоть и без контекста", FormHandlerStubFactory.isServerEvent("OnGetDataAtServer"));
    }
}
