package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.assertEquals;

import java.util.List;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.privacy.PersonalText;

/** Вымышленные реквизиты в диагностике EDT и представлениях документов. */
public class RequisiteTextTest {
    private static final String MASK = "[скрыто:реквизит]";

    @Test public void masksRegistrationCodesWithBlankSeparators() {
        assertEquals("КПП " + MASK + ", ОКПО " + MASK + "; код 517",
            PersonalText.mask("КПП 001201001, ОКПО 00001234; код 517"));
        assertEquals("кпп\u00a0" + MASK, PersonalText.mask("кпп\u00a00012AB001"));
    }

    @Test public void keepsDocumentKindAndDate() {
        for (String label : List.of("Договор № ", "По договору № ", "Из договора № ", "Заказ клиента № ", "Счёт № ", "Счет-фактура №",
                "Счет на оплату № ", "Накладная № ", "УПД № ", "Номер договора: ")) {
            String expected = "Ошибка E517. " + label + MASK + " от 23.12.2026, сумма 451.75";
            String raw = "Ошибка E517. " + label + "ТСТ-00517/26 от 23.12.2026, сумма 451.75";
            assertEquals(expected, PersonalText.mask(raw));
            assertEquals(expected, PersonalText.mask(expected));
        }
        assertEquals("Заказ клиента " + MASK + " от 23.12.2026 10:11:12",
            PersonalText.mask("Заказ клиента ТС-00000517 от 23.12.2026 10:11:12"));
        assertEquals("Реализация товаров и услуг " + MASK + " от 01.02.2026",
            PersonalText.mask("Реализация товаров и услуг 0000-000517 от 01.02.2026"));
    }

    @Test public void masksLocalPhoneAndDoesNotStopAtClosingAreaCode() {
        for (String phone : List.of("555-01-23", "5550123", "+7 (999) 000-00-00", "8 (999) 000 00 00",
                "(000) 555-23-71", "(000)5552371")) {
            for (String prefix : List.of("Тел. ", "Телефон: ", "тел.: ")) {
                assertEquals(prefix + MASK + ", строка 7", PersonalText.mask(prefix + phone + ", строка 7"));
            }
        }
        assertEquals("Телефон " + MASK + " доб. " + MASK + ", код=7",
            PersonalText.mask("Телефон +7 (000) 555-01-89 доб. 991, код=7"));
        assertEquals("[скрыто:телефон], добавочный " + MASK + "; ошибка 57",
            PersonalText.mask("+7 (000) 555-01-89, добавочный 991; ошибка 57"));
    }

    @Test public void masksPassportSeriesTogetherWithNumber() {
        for (String label : List.of("Паспорт РФ ", "Паспорт ", "Паспорт серии ", "Паспорт РФ серия ")) {
            for (String number : List.of("0000 № 654321", "00 00 №654321", "00 00 номер 654321")) {
                assertEquals(label + MASK + ", код 7", PersonalText.mask(label + number + ", код 7"));
            }
        }
        assertEquals("Версия 2026 № 555123", PersonalText.mask("Версия 2026 № 555123"));
        assertEquals("Паспорт не указан", PersonalText.mask("Паспорт не указан"));
    }

    @Test public void handlesStrongIndicatorsAfterMetadataPrefix() {
        assertEquals("Справочник.КПП " + MASK, PersonalText.mask("Справочник.КПП 000149301"));
        assertEquals("Catalog.Договор № " + MASK + " от 01.02.2034",
            PersonalText.mask("Catalog.Договор № ТР-8907 от 01.02.2034"));
        assertEquals("Т.Договор = С.Договор", PersonalText.mask("Т.Договор = С.Договор"));
    }

    @Test public void masksVehicleNumberOnlyInVehicleContext() {
        assertEquals("Госномер: " + MASK + ", код=517", PersonalText.mask("Госномер: А123АА77, код=517"));
        assertEquals("Госномер " + MASK, PersonalText.mask("Госномер А123АА777"));
        assertEquals("Гос. номер " + MASK, PersonalText.mask("Гос. номер А 123 АА 77"));
        assertEquals("Код проверки A123AA77", PersonalText.mask("Код проверки A123AA77"));
    }

    @Test public void recognizesCityAndStreetWithoutAddressLabel() {
        String street = "г. Тестоград, ул. Макетная, д. 517, кв. 8";
        assertEquals("Доставка в " + MASK + "; код=5", PersonalText.mask("Доставка в " + street + "; код=5"));
        assertEquals("Адрес доставки: " + MASK + ", сумма 7", PersonalText.mask("Адрес доставки: " + street + ", сумма 7"));
        assertEquals(MASK, PersonalText.mask("000000, г. Тест-город, пер. Модельный, дом 8А, корп. 2"));
    }

    @Test public void retainsTechnicalValuesAndGenericNumbers() {
        for (String s : List.of("КПП не указан", "Проверка № 517. Ошибка № 17",
                "Справочник.Организации.КПП", "г. Тестирование успешно", "Количество 12345678, строка 4",
                "Телефон не указан", "Счёт № не указан", "Заказ клиента от 23.12.2026",
                "Период с 2026 г. по 2027 г.", "Документ.ЗаказКлиента.Номер")) {
            assertEquals(s, PersonalText.mask(s));
        }
    }
}
