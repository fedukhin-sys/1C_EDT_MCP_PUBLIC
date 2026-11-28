package ru.fedukhin.edt.mcp.tools.quality.internal;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Перевод слова вида объекта метаданных между английским («Catalog»), русским («Справочник»)
 * и именем папки в {@code src/} («Catalogs»). Нужен посегментному сравнению полного имени
 * объекта: клиент пишет {@code Catalog.Товары}, а EDT показывает {@code Справочник.Товары}.
 *
 * <p>Сравнение без учёта регистра; английское слово принимается и во множественном числе
 * (имя папки). Имена самих объектов не переводятся.
 */
public final class MdTypeNames {

    /** Описание вида: каноническое английское имя и папка {@code src/<Folder>}. */
    public record Kind(String english, String russian, String folder) {}

    private static final Map<String, Kind> BY_KEY = new LinkedHashMap<>();

    private static void add(String en, String ru, String folder) {
        Kind k = new Kind(en, ru, folder);
        BY_KEY.put(en.toLowerCase(Locale.ROOT), k);
        BY_KEY.put(folder.toLowerCase(Locale.ROOT), k);
        BY_KEY.put(ru.toLowerCase(Locale.ROOT), k);
    }

    static {
        add("Catalog", "Справочник", "Catalogs");
        add("Document", "Документ", "Documents");
        add("Enum", "Перечисление", "Enums");
        add("ChartOfCharacteristicTypes", "ПланВидовХарактеристик", "ChartsOfCharacteristicTypes");
        add("ChartOfAccounts", "ПланСчетов", "ChartsOfAccounts");
        add("ChartOfCalculationTypes", "ПланВидовРасчета", "ChartsOfCalculationTypes");
        add("InformationRegister", "РегистрСведений", "InformationRegisters");
        add("AccumulationRegister", "РегистрНакопления", "AccumulationRegisters");
        add("AccountingRegister", "РегистрБухгалтерии", "AccountingRegisters");
        add("CalculationRegister", "РегистрРасчета", "CalculationRegisters");
        add("BusinessProcess", "БизнесПроцесс", "BusinessProcesses");
        add("Task", "Задача", "Tasks");
        add("ExchangePlan", "ПланОбмена", "ExchangePlans");
        add("Constant", "Константа", "Constants");
        add("CommonModule", "ОбщийМодуль", "CommonModules");
        add("Role", "Роль", "Roles");
        add("Subsystem", "Подсистема", "Subsystems");
        add("DataProcessor", "Обработка", "DataProcessors");
        add("Report", "Отчет", "Reports");
        add("DocumentJournal", "ЖурналДокументов", "DocumentJournals");
        add("CommonForm", "ОбщаяФорма", "CommonForms");
        add("CommonPicture", "ОбщаяКартинка", "CommonPictures");
        add("CommonCommand", "ОбщаяКоманда", "CommonCommands");
        add("CommonTemplate", "ОбщийМакет", "CommonTemplates");
        add("HTTPService", "HTTPСервис", "HTTPServices");
        add("WebService", "WebСервис", "WebServices");
        add("SessionParameter", "ПараметрСеанса", "SessionParameters");
        add("ScheduledJob", "РегламентноеЗадание", "ScheduledJobs");
        add("EventSubscription", "ПодпискаНаСобытие", "EventSubscriptions");
        add("FunctionalOption", "ФункциональнаяОпция", "FunctionalOptions");
        add("DefinedType", "ОпределяемыйТип", "DefinedTypes");
        add("XDTOPackage", "ПакетXDTO", "XDTOPackages");
        // Вариант написания с «ё».
        BY_KEY.put("отчёт", BY_KEY.get("report"));
    }

    private MdTypeNames() {}

    /** Вид по слову на любом из трёх языков; пусто, если слово не вид объекта. */
    public static Optional<Kind> find(String word) {
        if (word == null) return Optional.empty();
        return Optional.ofNullable(BY_KEY.get(word.trim().toLowerCase(Locale.ROOT)));
    }
}
