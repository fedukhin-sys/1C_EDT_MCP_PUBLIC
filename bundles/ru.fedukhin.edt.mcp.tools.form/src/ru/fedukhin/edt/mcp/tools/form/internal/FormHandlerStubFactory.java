package ru.fedukhin.edt.mcp.tools.form.internal;

import java.util.Map;

/**
 * BUG-06 follow-up: генерация BSL-stub'а для form event handler'а.
 *
 * <p>На вход — EDT-API имя события (e.g. {@code OnCreateAtServer}). На выходе —
 * BSL-фрагмент с правильной аннотацией ({@code &НаСервере} / {@code &НаКлиенте})
 * и стандартной сигнатурой параметров (русские имена для Russian-конфигураций).
 *
 * <p>Неизвестные события (item-level handlers с произвольными именами в EDT)
 * получают fallback {@code &НаКлиенте Процедура Name(Элемент) КонецПроцедуры} —
 * самая частая сигнатура item-обработчика.
 *
 * <p>Stub-тело — комментарий {@code // TODO: implement} (минимально, чтобы не мешал
 * Xtext'у и не вызывал warning'и unused variable).
 */
public final class FormHandlerStubFactory {

    /**
     * Сигнатура: список русских имён параметров. Пустой = процедура без параметров.
     * Директива ({@code &НаСервере}/{@code &НаКлиенте}) в сигнатуре не хранится: её задаёт
     * суффикс {@code AtServer} имени события, см. {@link #isServerEvent(String)}, и исключение
     * {@link #CONTEXTLESS_SERVER_EVENTS}.
     */
    private static record EventSpec(String[] params) {}

    /**
     * Whitelist частых form-level и item-level events. Содержит и form-module
     * события (OnCreateAtServer, OnOpen и т.п.), и item-level (OnChange, Click).
     * Неизвестные имена — fallback на {@link #ITEM_DEFAULT}.
     */
    private static final Map<String, EventSpec> EVENTS = Map.ofEntries(
        // ─── Form module — server side ───
        Map.entry("OnCreateAtServer",                       sig("Отказ", "СтандартнаяОбработка")),
        Map.entry("OnReadAtServer",                         sig("ТекущийОбъект")),
        Map.entry("BeforeWriteAtServer",                    sig("Отказ", "ТекущийОбъект", "ПараметрыЗаписи")),
        Map.entry("OnWriteAtServer",                        sig("ТекущийОбъект", "ПараметрыЗаписи")),
        Map.entry("AfterWriteAtServer",                     sig("ТекущийОбъект", "ПараметрыЗаписи")),
        Map.entry("FillCheckProcessingAtServer",            sig("Отказ", "ПроверяемыеРеквизиты")),
        Map.entry("BeforeLoadDataFromSettingsAtServer",     sig("Настройки")),
        Map.entry("OnLoadDataFromSettingsAtServer",         sig("Настройки")),
        Map.entry("OnSaveDataInSettingsAtServer",           sig("Настройки")),
        Map.entry("OnLoadUserSettingsAtServer",             sig("ПользовательскиеНастройки")),
        Map.entry("OnSaveUserSettingsAtServer",             sig("ПользовательскиеНастройки")),
        Map.entry("BeforeLoadVariantAtServer",              sig("НастройкиВарианта")),
        Map.entry("OnLoadVariantAtServer",                  sig("Настройки")),
        Map.entry("OnGetDataAtServer",                      sig("ИмяЭлемента", "Настройки", "Строки")),

        // ─── Form module — client side ───
        Map.entry("OnOpen",                                 sig("Отказ")),
        Map.entry("OnClose",                                sig("ЗавершениеРаботы")),
        Map.entry("BeforeClose",                            sig("Отказ", "ЗавершениеРаботы", "ТекстПредупреждения", "СтандартнаяОбработка")),
        Map.entry("BeforeWrite",                            sig("Отказ", "ПараметрыЗаписи")),
        Map.entry("OnWrite",                                sig("ПараметрыЗаписи")),
        Map.entry("AfterWrite",                             sig("ПараметрыЗаписи")),
        Map.entry("NotificationProcessing",                 sig("ИмяСобытия", "Параметр", "Источник")),
        Map.entry("ChoiceProcessing",                       sig("ВыбранноеЗначение", "ИсточникВыбора")),
        Map.entry("URLProcessing",                          sig("Элемент", "ФорматированнаяСтрока", "СтандартнаяОбработка")),
        Map.entry("ExternalEvent",                          sig("Источник", "Событие", "Данные")),

        // ─── Item-level (most common) ───
        Map.entry("OnChange",                               sig("Элемент")),
        Map.entry("OnEditEnd",                              sig("Элемент", "НовыеДанные", "ОтменаРедактирования")),
        Map.entry("BeforeRowChange",                        sig("Элемент", "Отказ")),
        Map.entry("OnActivateRow",                          sig("Элемент")),
        Map.entry("OnActivate",                             sig("Элемент")),
        Map.entry("OnStartEdit",                            sig("Элемент", "НоваяСтрока", "Копирование")),
        Map.entry("OnEndEdit",                              sig("Элемент", "НоваяСтрока", "ОтменаРедактирования")),
        Map.entry("Click",                                  sig("Элемент", "СтандартнаяОбработка")),
        Map.entry("AutoComplete",                           sig("Элемент", "Текст", "ДанныеВыбора", "ПараметрыПолученияДанных", "Ожидание", "СтандартнаяОбработка")),
        Map.entry("ChoiceStart",                            sig("Элемент", "ДанныеВыбора", "СтандартнаяОбработка")),
        Map.entry("Choice",                                 sig("Элемент", "ВыбранноеЗначение", "СтандартнаяОбработка")),
        Map.entry("ClearingTextStart",                      sig("Элемент", "СтандартнаяОбработка")),
        Map.entry("EditingTextChange",                      sig("Элемент", "Текст", "СтандартнаяОбработка")),
        Map.entry("Tuning",                                 sig("Элемент", "Направление", "СтандартнаяОбработка")),

        // ─── События из extInfo элементов (корпус UT-Demo) ───
        Map.entry("StartChoice",                            sig("Элемент", "ДанныеВыбора", "СтандартнаяОбработка")),
        Map.entry("Clearing",                               sig("Элемент", "СтандартнаяОбработка")),
        Map.entry("TextEditEnd",                            sig("Элемент", "Текст", "ДанныеВыбора", "ПараметрыПолученияДанных", "СтандартнаяОбработка")),
        Map.entry("EditTextChange",                         sig("Элемент", "Текст", "СтандартнаяОбработка")),
        Map.entry("Opening",                                sig("Элемент", "СтандартнаяОбработка")),
        Map.entry("Creating",                               sig("Элемент", "СтандартнаяОбработка")),
        Map.entry("OnCurrentPageChange",                    sig("Элемент", "ТекущаяСтраница")),

        // ─── Table ───
        Map.entry("Selection",                              sig("Элемент", "ВыбраннаяСтрока", "Поле", "СтандартнаяОбработка")),
        Map.entry("BeforeAddRow",                           sig("Элемент", "Отказ", "Копирование", "Родитель", "Группа", "Параметр")),
        Map.entry("BeforeDeleteRow",                        sig("Элемент", "Отказ")),
        Map.entry("AfterDeleteRow",                         sig("Элемент")),

        // ─── Commands ───
        Map.entry("Command",                                sig("Команда"))
    );

    private static final EventSpec ITEM_DEFAULT = sig("Элемент");

    /**
     * Серверные события без контекста формы. Синтакс-помощник, «Расширение таблицы формы для динамического
     * списка.ПриПолученииДанныхНаСервере»: «Обработчик данного события должен иметь директиву
     * &НаСервереБезКонтекста».
     */
    private static final java.util.Set<String> CONTEXTLESS_SERVER_EVENTS = java.util.Set.of("OnGetDataAtServer");

    private FormHandlerStubFactory() {}

    /**
     * Возвращает BSL-stub для процедуры с заданным именем, привязанной к событию
     * {@code event}. Включает аннотацию и стандартные параметры. Хвостовой
     * перевод строки гарантирован.
     */
    public static String stub(String event, String handlerName) {
        EventSpec spec = EVENTS.getOrDefault(event, ITEM_DEFAULT);
        StringBuilder sb = new StringBuilder();
        sb.append(directive(event)).append('\n');
        sb.append("Процедура ").append(handlerName).append('(');
        for (int i = 0; i < spec.params().length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(spec.params()[i]);
        }
        sb.append(")\n");
        sb.append("\t// TODO: implement\n");
        sb.append("КонецПроцедуры\n");
        return sb.toString();
    }

    /**
     * {@code true} если событие — серверное (требует {@code &НаСервере}). Директива по суффиксу
     * {@code AtServer}, а не по белому списку: в корпусе все такие события серверные
     * ({@code OnSaveVariantAtServer}...), а список всегда неполон.
     */
    public static boolean isServerEvent(String event) {
        return event != null && event.endsWith("AtServer");
    }

    private static String directive(String event) {
        if (CONTEXTLESS_SERVER_EVENTS.contains(event)) return "&НаСервереБезКонтекста";
        return isServerEvent(event) ? "&НаСервере" : "&НаКлиенте";
    }

    private static EventSpec sig(String... params) { return new EventSpec(params); }
}
