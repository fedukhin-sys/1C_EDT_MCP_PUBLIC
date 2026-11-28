package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.privacy.*;

public class PrivacyRedactorTest {

    private PrivacyRedactor redactor(PiiCatalog cat) {
        return new PrivacyRedactor(
            () -> cat,
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)),
            new InfobaseFlagStore(new HashMap<>()),   // дефолт true
            new AuditLog());
    }

    @SuppressWarnings("unchecked")
    @Test public void masksVariableOfSensitiveRefType() {
        PiiCatalog cat = PiiCatalog.builder()
            .object("Справочник.Контрагенты", Sensitivity.COUNTERPARTY).build();
        List<Map<String,Object>> vars = new ArrayList<>();
        vars.add(new LinkedHashMap<>(Map.of("name","Контр","type","СправочникСсылка.Контрагенты","value","ООО Ромашка")));
        Object out = redactor(cat).redact("get_variables", null, vars);
        Map<String,Object> m = ((List<Map<String,Object>>) out).get(0);
        assertEquals("СправочникСсылка.Контрагенты", m.get("type")); // тип не трогаем
        assertTrue(((String) m.get("value")).startsWith("Контрагент#"));
        assertFalse(((String) m.get("value")).contains("Ромашка"));
    }

    @SuppressWarnings("unchecked")
    @Test public void masksVariableByAttributeName() {
        List<Map<String,Object>> vars = new ArrayList<>();
        vars.add(new LinkedHashMap<>(Map.of("name","СНИЛС","type","Строка","value","112-233-445 95")));
        Object out = redactor(PiiCatalog.builder().build()).redact("get_variables", null, vars);
        String v = (String) ((List<Map<String,Object>>) out).get(0).get("value");
        assertTrue(v.startsWith("Физлицо#"));
    }

    @SuppressWarnings("unchecked")
    @Test public void eventLogUserAlwaysPseudonymised() {
        Map<String,Object> ev = new LinkedHashMap<>();
        ev.put("user","ИвановИИ"); ev.put("comment","звонил ivan@mail.ru");
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("events", new ArrayList<>(List.of(ev)));
        Object out = redactor(PiiCatalog.builder().build()).redact("query_event_log", "Demo", result);
        assertTrue(((Number) ((Map<?, ?>) out).get("maskedCount")).intValue() > 0);
        Map<String,Object> e = ((List<Map<String,Object>>)((Map<String,Object>) out).get("events")).get(0);
        assertTrue(((String) e.get("user")).startsWith("Физлицо#"));
        assertFalse(((String) e.get("comment")).contains("ivan@mail.ru")); // regex-слой
    }

    @SuppressWarnings("unchecked")
    @Test public void skipsWhenInfobaseFlaggedNoPii() {
        InfobaseFlagStore flags = new InfobaseFlagStore(new HashMap<>());
        flags.setFlag("TestBase", false);
        PrivacyRedactor r = new PrivacyRedactor(
            () -> PiiCatalog.builder().build(),
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)), flags, new AuditLog());
        Map<String,Object> ev = new LinkedHashMap<>(); ev.put("user","ИвановИИ");
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("events", new ArrayList<>(List.of(ev)));
        Object out = r.redact("query_event_log", "TestBase", result);
        assertEquals("ИвановИИ",
            ((List<Map<String,Object>>)((Map<String,Object>) out).get("events")).get(0).get("user"));
    }

    /**
     * Запись ЖР без metadata (объект не в каталоге) — regex-сеть обязана дойти до data.value:
     * там представления ссылок, ФИО и телефоны из журнала регистрации.
     */
    @SuppressWarnings("unchecked")
    @Test public void masksEventLogDataValueWithoutMetadata() {
        Map<String,Object> data = new LinkedHashMap<>();
        data.put("type", "S");
        data.put("value", "Иванов, тел. +7 912 345-67-89");
        Map<String,Object> ev = new LinkedHashMap<>();
        ev.put("user", "ИвановИИ");
        ev.put("data", data);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("events", new ArrayList<>(List.of(ev)));

        Object out = redactor(PiiCatalog.builder().build()).redact("query_event_log", "Demo", result);

        Map<String,Object> e = ((List<Map<String,Object>>)((Map<String,Object>) out).get("events")).get(0);
        String dv = (String) ((Map<String,Object>) e.get("data")).get("value");
        assertFalse("телефон утёк через data.value: " + dv, dv.contains("912 345-67-89"));
    }

    // ---- evaluate и get_variables: строка без классификации (T93, решение «строго, с флагом») ----

    private static Map<String,Object> evalOk(String value, String type) {
        Map<String,Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("value", value);
        res.put("type", type);
        return res;
    }

    private static PrivacyRedactor redactorWithFlags(InfobaseFlagStore flags) {
        return new PrivacyRedactor(() -> PiiCatalog.builder().build(),
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)), flags, new AuditLog());
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> evaluate(String expression, String value, String type) {
        return (Map<String,Object>) redactor(PiiCatalog.builder().build()).redact(
            "evaluate", null, evalOk(value, type), Map.of("expression", expression));
    }

    @Test public void evaluate_expressionSuffixIsName() {
        Map<String,Object> m = evaluate("Сотрудник.ФИО", "Иванов Иван", "Строка");
        assertTrue(String.valueOf(m.get("value")), ((String) m.get("value")).startsWith("Физлицо#"));
    }

    @Test public void evaluate_indexExpression_notCrashed() {
        Map<String,Object> m = evaluate("Массив[0].ИНН", "7707083893", "Строка");
        assertTrue(String.valueOf(m.get("value")), ((String) m.get("value")).startsWith("Контрагент#"));
        assertFalse(String.valueOf(evaluate("Массив[0]", "Иванов", "Строка").get("value")).contains("Иванов"));
        assertFalse(String.valueOf(evaluate("", "Иванов", "Строка").get("value")).contains("Иванов"));
    }

    /** Спец-категория скрывается целиком, даже если она не последняя в выражении и есть литерал. */
    @Test public void evaluate_specialCategoryInsideExpression_fullyHidden() {
        assertEquals("[спец. категория ПДн скрыта]",
            evaluate("Сотрудник.Диагноз.Наименование + \" (код)\"", "Астма", "Строка").get("value"));
        assertEquals("[спец. категория ПДн скрыта]",
            evaluate("Сотрудник[\"Диагноз\"]", "Астма", "Строка").get("value"));
    }

    @Test public void evaluateString_flaggedBase_passes() {
        InfobaseFlagStore flags = new InfobaseFlagStore(new HashMap<>());
        flags.setFlag("Тест", false);
        Object out = redactorWithFlags(flags).redact("evaluate", "Тест", evalOk("Иванов Иван", "Строка"),
            Map.of("expression", "Стр"));
        assertEquals("Иванов Иван", ((Map<?,?>) out).get("value"));
        assertFalse(((Map<?,?>) out).containsKey("maskedBecause"));
    }

    @Test public void evaluateString_unknownBase_masked() {
        Map<String,Object> m = evaluate("Стр", "Иванов Иван", "Строка");
        assertFalse(String.valueOf(m.get("value")), String.valueOf(m.get("value")).contains("Иванов"));
        assertEquals("тип не меняем", "Строка", m.get("type"));
        assertTrue(String.valueOf(m.get("maskedBecause")),
            String.valueOf(m.get("maskedBecause")).contains("set_infobase_pii_flag"));
    }

    @SuppressWarnings("unchecked")
    @Test public void evaluateString_realDataBase_masked() {
        InfobaseFlagStore flags = new InfobaseFlagStore(new HashMap<>());
        flags.setFlag("Бой", true);
        Map<String,Object> m = (Map<String,Object>) redactorWithFlags(flags).redact("evaluate", "Бой",
            evalOk("Иванов Иван", "Строка"), Map.of("expression", "Стр"));
        assertFalse(String.valueOf(m.get("value")).contains("Иванов"));
        assertTrue("подсказка называет базу: " + m.get("maskedBecause"),
            String.valueOf(m.get("maskedBecause")).contains("Бой"));
    }

    /** Без аргументов и без типа значение считается строкой: неизвестность — это ПДн. */
    @SuppressWarnings("unchecked")
    @Test public void evaluateString_noTypeNoExpression_masked() {
        Map<String,Object> m = (Map<String,Object>) redactor(PiiCatalog.builder().build())
            .redact("evaluate", null, evalOk("Иванов Иван", null));
        assertFalse(String.valueOf(m.get("value")).contains("Иванов"));
    }

    @Test public void nonStringValue_notMasked() {
        Map<String,Object> m = evaluate("Заказ.Сумма", "1500", "Число");
        assertEquals("1500", m.get("value"));
        assertFalse(m.containsKey("maskedBecause"));
        assertEquals("Истина", evaluate("Заказ.Проведен", "Истина", "Булево").get("value"));
        assertFalse("латиницей тоже строка",
            String.valueOf(evaluate("Стр", "Иванов", "String").get("value")).contains("Иванов"));
    }

    /** Имя типа присылает сервер: незнакомое считается текстом, открыты только подтверждённые нестроки. */
    @Test public void unknownTypeName_masked() {
        for (String type : new String[] {"Текст", "Строка ", "", "  ", "CatalogRef.Сотрудники", "Структура"}) {
            assertFalse("тип '" + type + "'",
                String.valueOf(evaluate("Стр", "Иванов", type).get("value")).contains("Иванов"));
        }
    }

    @Test public void confirmedNonString_anyCaseAndSpaces_notMasked() {
        for (String type : new String[] {"Число", "NUMBER", " дата ", "Date", "булево", "Boolean",
                                         "Неопределено", "Undefined", "null", "Тип", "type"}) {
            assertEquals("тип '" + type + "'", "значение", evaluate("Стр", "значение", type).get("value"));
        }
    }

    /** Ссылка вне каталога остаётся на слое 1: известное ограничение, см. спеку. */
    @Test public void referenceOutsideCatalog_staysOnLayerOne() {
        assertEquals("Товар", evaluate("Стр", "Товар", "СправочникСсылка.Номенклатура").get("value"));
    }

    /** Нестрока с говорящим именем идёт по словарю, но посторонний идентификатор её не закрывает. */
    @Test public void nonStringValue_onlyLastIdentifierCounts() {
        assertEquals("3", evaluate("МассивТелефонов.Количество()", "3", "Число").get("value"));
    }

    @SuppressWarnings("unchecked")
    @Test public void getVariables_unclassifiedString_masked() {
        List<Map<String,Object>> vars = new ArrayList<>();
        vars.add(new LinkedHashMap<>(Map.of("name","Стр","type","Строка","value","Иванов Иван")));
        vars.add(new LinkedHashMap<>(Map.of("name","Сч","type","Число","value","5")));
        List<Map<String,Object>> out = (List<Map<String,Object>>) redactor(PiiCatalog.builder().build())
            .redact("get_variables", null, vars);
        assertFalse(String.valueOf(out.get(0).get("value")).contains("Иванов"));
        assertTrue(String.valueOf(out.get(0).get("maskedBecause")).contains("set_infobase_pii_flag"));
        assertEquals("5", out.get(1).get("value"));
        assertFalse(out.get(1).containsKey("maskedBecause"));
    }

    // ---- run_tests / run_test_method ----

    private static Map<String,Object> testRun() {
        Map<String,Object> test = new LinkedHashMap<>();
        test.put("module", "Тесты");
        test.put("name", "ТестСоздания");
        test.put("status", "failed");
        test.put("durationMs", 5L);
        test.put("message", "Ожидали Иванов Иван, тел. +7 912 345-67-89");
        Map<String,Object> res = new LinkedHashMap<>();
        res.put("passed", 0);
        res.put("failed", 1);
        res.put("tests", new ArrayList<>(List.of(test)));
        res.put("warning", "клиент 1С не закрылся сам");
        res.put("foreignSessionErrors", "сеанс 9 (2026-11-07): абонент Сидоров Сидор недоступен");
        return res;
    }

    @SuppressWarnings("unchecked")
    @Test public void testRun_messageRegexOnly_foreignErrorsHidden() {
        Map<String,Object> m = (Map<String,Object>) redactor(PiiCatalog.builder().build())
            .redact("run_tests", "База", testRun());
        String json = m.toString();
        assertFalse(json, json.contains("Сидоров"));
        assertFalse(json, json.contains("912 345-67-89"));
        assertTrue("причина падения видна: " + json, json.contains("Ожидали Иванов Иван"));
        Map<String,Object> t = ((List<Map<String,Object>>) m.get("tests")).get(0);
        assertEquals("ТестСоздания", t.get("name"));
        assertEquals("failed", t.get("status"));
        assertEquals(1, m.get("failed"));
        assertEquals("свой текст плагина остаётся", "клиент 1С не закрылся сам", m.get("warning"));
        assertTrue(String.valueOf(m.get("maskedBecause")), String.valueOf(m.get("maskedBecause")).contains("set_infobase_pii_flag"));
    }

    @Test public void testRun_flaggedBase_textPasses() {
        InfobaseFlagStore flags = new InfobaseFlagStore(new HashMap<>());
        flags.setFlag("Тест", false);
        String json = redactorWithFlags(flags).redact("run_test_method", "Тест", testRun()).toString();
        assertTrue(json, json.contains("Иванов"));
        assertTrue(json, json.contains("Сидоров"));
    }

    @Test public void testRun_noForeignErrors_noHint() {
        Map<String,Object> res = testRun();
        res.remove("foreignSessionErrors");
        Object out = redactor(PiiCatalog.builder().build()).redact("run_tests", "База", res);
        assertFalse(((Map<?,?>) out).containsKey("maskedBecause"));
    }

    @Test public void freeText_regexOnly_untilFlagRemoved() {
        InfobaseFlagStore flags = new InfobaseFlagStore(new HashMap<>());
        flags.setFlag("Тест", false);
        PrivacyRedactor r = redactorWithFlags(flags);
        String masked = r.redactFreeText("run_tests", null, "Неопознанный оператор, ivan@mail.ru");
        assertTrue(masked, masked.contains("Неопознанный оператор"));
        assertFalse(masked, masked.contains("ivan@mail.ru"));
        assertEquals("ivan@mail.ru", r.redactFreeText("run_tests", "Тест", "ivan@mail.ru"));
    }

    @SuppressWarnings("unchecked")
    @Test public void masksEvaluateErrorViaRegex() {
        Map<String,Object> res = new LinkedHashMap<>();
        res.put("ok", false);
        res.put("error", "Ошибка: адрес ivan@mail.ru не найден");
        Object out = redactor(PiiCatalog.builder().build()).redact("evaluate", null, res);
        String err = (String) ((Map<String,Object>) out).get("error");
        assertFalse(err.contains("ivan@mail.ru"));
        assertTrue(err.contains("Ошибка")); // не-ПДн текст сохранён
    }
}
