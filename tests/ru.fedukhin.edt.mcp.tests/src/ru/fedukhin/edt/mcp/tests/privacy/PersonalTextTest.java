package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.privacy.PersonalText;

/** Изолированные проверки свободного текста на вымышленных значениях. */
public class PersonalTextTest {
    @Test public void keepsTechnicalDiagnosticsAndObjectNames() {
        assertNull(PersonalText.mask(null));
        for (String text : List.of("", "Поле объекта не обнаружено (Контрагент)",
                "Справочник.Контрагенты.Форма.ФормаЭлемента, строка 7",
                "Ошибка компиляции: переменная не определена (Организация)",
                "Документ.ЗаказКлиента.Контрагент = Неопределено",
                "Catalog.Контрагенты, Контрагент.ИНН, Тип: СправочникСсылка.Контрагенты",
                "Приход 72.50, расход 4, код 17. Версия 1.39.0.202612221533",
                "2026-12-22T18:39:49.000Z jobId=12345678-9abc-4def-b012-123456789012")) {
            assertEquals(text, PersonalText.mask(text));
        }
    }

    @Test public void queryComparisonsKeepReferencesButNotContactValues() {
        for (String line : List.of("ГДЕ Контрагент = Источник.Контрагент",
                "|ПО Организация = Выборка.Организация И ИНН = Т.ИНН",
                "WHERE Customer = Row.Customer AND Employee = Row.Employee")) {
            assertEquals(line, PersonalText.mask(line));
        }
        for (String value : List.of("maket.test@example.invalid", "И.О. Тестоградов", "Тестоградов И.О.")) {
            assertEquals("ГДЕ Контрагент = [скрыто:контрагент]", PersonalText.mask("ГДЕ Контрагент = " + value));
        }
        assertEquals("Контрагент = [скрыто:контрагент]", PersonalText.mask("Контрагент = Макет.Сервис"));
    }

    @Test public void keepsIsoFractionalSecondsButMasksSeparateBankCode() {
        String timestamp = "2026-12-22T16:48:21.049462600Z";
        assertEquals(timestamp, PersonalText.mask(timestamp));
        assertEquals("Задание завершено " + timestamp + ", код [скрыто:бик]",
            PersonalText.mask("Задание завершено " + timestamp + ", код 049462600"));
        assertEquals("Начало 2026-12-22T19:48:21.050000000+03:00",
            PersonalText.mask("Начало 2026-12-22T19:48:21.050000000+03:00"));
    }

    @Test public void redactsFullNamesAndInitialsInFreeText() {
        for (String name : List.of("Тестов Пётр Сергеевич", "Анна Петровна Тестова",
                "Тестова-Макетова А. В.", "А.В. Тестова", "А.В.Тестова", "ТЕСТОВ ИВАН ПЕТРОВИЧ", "Тестов Иван")) {
            String result = PersonalText.mask("Ошибка 43: " + name + " не найден.");
            assertEquals("Ошибка 43: [скрыто:фио] не найден.", result);
        }
    }

    @Test public void detectsGivenNameFollowedBySurnameWithoutMaskingProjectTitles() {
        for (String name : List.of("Вымысл Туманчиков", "Дмитрий Туманчиков", "Елена Мгликова",
                "Анна Янтарёва", "Марк Инейский", "Аркадий Небесенко")) {
            assertEquals("[скрыто:фио]", PersonalText.mask(name));
            assertEquals("Проект '[скрыто:фио]' не найден", PersonalText.mask("Проект '" + name + "' не найден"));
        }
        for (String label : List.of("Контактное лицо", "Ф.И.О.", "Получатель")) {
            assertEquals(label + " [скрыто:фио]", PersonalText.mask(label + " Дмитрий Туманчиков"));
        }
        for (String technical : List.of("Список Документов", "Настройка Отчетов", "Обновление Данных",
                "Выбор Пользователей", "Список товаров", "Каталог Товаров", "Проверка Проектов",
                "Количество Объектов", "Поиск Контрагентов", "Импорт Справочников", "Форма Списка")) {
            assertEquals(technical, PersonalText.mask(technical));
        }
    }

    @Test public void protectsPatronymicsAndNamesWithUncommonSurnames() {
        for (String name : List.of("Яросвет Тимофеевич", "Ярослава Тимофеевна", "Фёдор Луноверфь",
                "Федор Луноверфь", "Елена Луноверфь")) {
            assertEquals("[скрыто:фио]", PersonalText.mask(name));
        }
        assertEquals("Менеджер [скрыто:фио], код 17",
            PersonalText.mask("Менеджер Фёдор Луноверфь, код 17"));
        for (String raw : List.of("Менеджер Обмена Данными", "Менеджер Временных Таблиц",
                "Складской Кирпич", "Проверка Сборки <код E7>", "Менеджер не определён")) {
            assertEquals(raw, PersonalText.mask(raw));
        }
    }

    @Test public void mailboxDisplayNameIsProtectedEvenAfterEmailMasking() {
        for (String name : List.of("Фёдор Луноверфь", "Яросвет Луноверфь")) {
            String expected = "Сбой 17: [скрыто:фио] <[скрыто:email]>; строка 5";
            for (String mail : List.of("test-cedar@example.invalid", "[скрыто:email]")) {
                assertEquals(expected, PersonalText.mask("Сбой 17: " + name + " <" + mail + ">; строка 5"));
            }
            assertEquals(expected, PersonalText.mask(expected));
        }
    }

    @Test public void detectsShortInitialAndLowercaseFullNamesInDiagnostics() {
        for (String name : List.of("Тестоградов Ф.", "тестоградов феликс макетович")) {
            assertEquals("Ошибка E17: [скрыто:фио] не найден.", PersonalText.mask("Ошибка E17: " + name + " не найден."));
        }
        assertEquals("Ответственный: [скрыто:фио]; Имя: [скрыто:фио]; код 17",
            PersonalText.mask("Ответственный: Тестоградов; Имя: Феликс; код 17"));
        assertEquals("Ошибка сборки проекта, код 17", PersonalText.mask("Ошибка сборки проекта, код 17"));
    }

    @Test public void redactsInternationalEmailAndPreservesBusinessIndicators() {
        assertEquals("Почта: [скрыто:реквизит]; код 17", PersonalText.mask("Почта: тест.517@пример.рф; код 17"));
        for (String mail : List.of("тест.517@пример.рф", "maket.517@пример.рф", "макет.517@example.invalid")) {
            assertEquals("[скрыто:email]", PersonalText.mask(mail));
            assertEquals("Сбой 43: [скрыто:email]", PersonalText.mask("Сбой 43: " + mail));
        }
        String summary = "Дата 2026-12-23, время 15:06:07, сумма 1234567890.12, количество 517";
        assertEquals(summary + ", ИНН [скрыто:инн]", PersonalText.mask(summary + ", ИНН 7700000012"));
    }

    @Test public void redactsQuotedAndUnquotedCompanyNames() {
        for (String name : List.of("ООО «Маяк, демонстрация»", "ПАО \"Маяк-Тест\"", "АО Маяк Пример",
                "ип Тестов Иван Сергеевич", "ООО«Маяк»", "ЗАО Маяк-Тест", "ИП Тестов И.И.",
                "Общество с ограниченной ответственностью «Маяк»", "Макетзонт ООО", "Макетзонт, ООО",
                "Макетзонт-Сервис (ООО)")) {
            String result = PersonalText.mask("Не найден " + name + "; счёт 25.");
            assertEquals("Не найден [скрыто:организация]; счёт 25.", result);
        }
    }

    @Test public void masksPublicInstitutionsAndMultiwordCompanyNames() {
        for (String form : List.of("ФГБУ", "ФГБОУ ВО", "ГБУЗ", "ГБОУ", "МБОУ", "ГБПОУ", "МАДОУ", "ФГАОУ")) {
            assertEquals("Ошибка 17: [скрыто:организация]; код 5",
                PersonalText.mask("Ошибка 17: " + form + " «Мглистый Маяк»; код 5"));
        }
        for (String value : List.of("Мглистый Маяк ООО", "Мглистый Маяк, ООО", "Мглистый Маяк (ООО)")) {
            assertEquals("[скрыто:организация]", PersonalText.mask(value));
            assertEquals("Проект '[скрыто:организация]' не найден", PersonalText.mask("Проект '" + value + "' не найден"));
        }
    }

    @Test public void masksQuotedCompaniesAndTheirBranches() {
        for (String label : List.of("Компания", "Банк", "Контрагент")) {
            String expected = label.equals("Контрагент") ? "[скрыто:контрагент]" : "[скрыто:организация]";
            assertEquals(label + " «" + expected + "»", PersonalText.mask(label + " «Мглистый Маяк»"));
        }
        assertEquals("[скрыто:организация] (обособленное подразделение «[скрыто:организация]»)",
            PersonalText.mask("ООО «Мглистый Маяк» (обособленное подразделение «Лунный Фонарь»)"));
    }

    @Test public void protectsShopNamesAndPostalAddressesWithStreetTypeAfterName() {
        assertEquals("Магазин «[скрыто:организация]»", PersonalText.mask("Магазин «Тесторубеж»"));
        for (String address : List.of("000000, Тестомирск, Синедубовая ул., 18",
                "000000, г. Тестомирск, Синедубовая ул., д. 18",
                "000000, г. Тестомирск, Верхняя Синедубовая улица, дом 18А, кв. 6")) {
            assertEquals("Доставка: [скрыто:реквизит], сумма 517",
                PersonalText.mask("Доставка: " + address + ", сумма 517"));
        }
        for (String raw : List.of("Код 000000, Модуль, Сборка, 18", "Магазин: не указан",
                "Справочник.Магазин.Форма", "Сверка 000000, значение 18")) {
            assertEquals(raw, PersonalText.mask(raw));
        }
    }

    @Test public void onlyLabeledBankCodesAndMessengerContactsAreMasked() {
        assertEquals("БИК [скрыто:бик], сумма 517", PersonalText.mask("БИК 000123456, сумма 517"));
        for (String label : List.of("Telegram @", "Telegram: @", "Телеграм @", "ТГ: @", "https://t.me/")) {
            assertEquals("Ошибка E7. " + label.replace("@", "") + "[скрыто:реквизит]; код 17",
                PersonalText.mask("Ошибка E7. " + label + "lampa765test; код 17"));
        }
        for (String technical : List.of("Код 000123456", "Справочник.БИК", "БИК не указан",
                "Справочник.Организации.Банк", "Проверка ГБОУ.Модуль", "Telegram недоступен", "@Override")) {
            assertEquals(technical, PersonalText.mask(technical));
        }
    }

    @Test public void dotBeforeIdentifyingTextDoesNotHideItFromTheFilter() {
        assertEquals("Справочник.БИК [скрыто:бик]", PersonalText.mask("Справочник.БИК 000123456"));
        assertEquals("Слово.[скрыто:фио]", PersonalText.mask("Слово.Яросвет Тимофеевич"));
        assertEquals("Слово.[скрыто:организация]", PersonalText.mask("Слово.ООО «Маяк»"));
        assertEquals("Слово.[скрыто:организация]", PersonalText.mask("Слово.Мглистый Маяк ООО"));
        String query = "Т.Контрагент = Документ.Организация";
        assertEquals(query, PersonalText.mask(query));
    }

    @Test public void suffixAndStatusRespectSurroundingQuotesAndJson() {
        for (String value : List.of("Макетзонт ООО", "Макетзонт, ООО", "Макетзонт-Сервис (ООО)",
                "«Макетзонт» ООО")) {
            assertEquals("Задание '[скрыто:организация]' не найдено",
                PersonalText.mask("Задание '" + value + "' не найдено"));
            assertEquals("{\"name\":\"[скрыто:организация]\",\"code\":517}",
                PersonalText.mask("{\"name\":\"" + value + "\",\"code\":517}"));
            assertEquals("«[скрыто:организация]»", PersonalText.mask("«" + value + "»"));
            assertEquals("[[скрыто:организация]]", PersonalText.mask("[" + value + "]"));
        }
        assertEquals("{\"name\":\"[скрыто:организация]\",\"code\":517}",
            PersonalText.mask("{\"name\":\"\\\"Макетзонт\\\" ООО\",\"code\":517}"));
        for (String raw : List.of("Задание 'Контрагент: не указан' не найдено",
                "Задание 'Значение поля Организация: не заполнено' не найдено",
                "Задание 'Телефон: не заполнен' не найдено", "Задание 'Контрагент: не указан.' не найдено",
                "{\"Контрагент\":\"не указан\"}")) {
            assertEquals(raw, PersonalText.mask(raw));
        }
    }

    @Test public void redactsUnincorporatedPartiesAndLeavesFollowingFields() {
        String text = "Контрагент: Северный маяк; Поставщик=Без формы, сумма=45.60\n"
            + "Организация: Служба доставки Код=17\nФИО: Человек Для Теста; ошибка 123";
        String result = PersonalText.mask(text);
        assertEquals("Контрагент: [скрыто:контрагент]; Поставщик=[скрыто:контрагент], сумма=45.60\n"
            + "Организация: [скрыто:организация] Код=17\nФИО: [скрыто:фио]; ошибка 123", result);
        assertEquals(result, PersonalText.mask(result));
    }

    @Test public void masksIdentifiersWithoutDestroyingCompactJson() {
        String raw = "{\"Контрагент\":\"Маяк, демонстрация\",\"КПП\":\"123456789\",\"Сумма\":235.2}";
        assertEquals("{\"Контрагент\":\"[скрыто:контрагент]\",\"КПП\":\"[скрыто:реквизит]\",\"Сумма\":235.2}",
            PersonalText.mask(raw));
    }

    @Test public void handlesFirmQuotesAfterFieldLabelOrTradeAbbreviation() {
        for (String value : List.of("Контрагент=ООО \"Маяк\"", "Поставщик: АО «Маяк, тест»",
                "ООО ТД \"Маяк\"", "Контрагент=ООО«Маяк»")) {
            String result = PersonalText.mask(value + "; статус=готов");
            assertFalse(result, result.contains("Маяк"));
            assertTrue(result, result.endsWith("]; статус=готов"));
        }
    }

    @Test public void recognizesNullsParametersAndNumericTimestamps() {
        for (String text : List.of("Контрагент = &Контрагент", "Контрагент = Неопределено",
                "Организация: СправочникСсылка.Организации", "Контрагент: не заполнен",
                "Контрагент: не указан", "Значение поля Организация: не заполнено", "Телефон: не заполнен",
                "{\"Контрагент\":null,\"timestamp\":1700000000000}", "timestamp=1700000000",
                "Количество: 1000000000, сумма=1234567890.75")) {
            assertEquals(text, PersonalText.mask(text));
        }
        assertEquals("{\"ИНН\":\"[скрыто:реквизит]\"}", PersonalText.mask("{\"ИНН\":1234567890}"));
    }

    @Test public void labelAddressesMayContainCommas() {
        String out = PersonalText.mask("Адрес: г. Тестоград, ул. Синтетическая, д. 4; код=5");
        assertEquals("Адрес: [скрыто:реквизит]; код=5", out);
        assertEquals("Адрес доставки: [скрыто:реквизит]; Фирма: [скрыто:организация]",
            PersonalText.mask("Адрес доставки: г. Тестоград, ул. Макетная, д. 517, кв. 8; Фирма: Макетзонт"));
    }

    @Test public void preservesBuiltInProtections() {
        String result = PersonalText.mask("Контакт demo@example.org, +7 (000) 111-22-33. /P TestPwd\n"
            + "DETAIL: Key (name)=(SensitiveFixture) already exists.");
        for (String value : List.of("demo@", "111-22-33", "TestPwd", "SensitiveFixture")) {
            assertFalse(result, result.contains(value));
        }
        assertTrue(result.contains("Key (name)"));
    }

    @Test(timeout = 5000) public void longMinifiedTextIsNotTruncatedOrQuadratic() {
        String prefix = "{\"source\":\"" + "A".repeat(150_000) + "\",";
        String suffix = ",\"quantity\":12}";
        String out = PersonalText.mask(prefix + "\"Покупатель\":\"Маяк-Тест\"" + suffix);
        assertEquals(prefix + "\"Покупатель\":\"[скрыто:контрагент]\"" + suffix, out);
        String fragment = "я".repeat(150_000) + "@локальный";
        assertEquals(fragment, PersonalText.mask(fragment));
    }
}
