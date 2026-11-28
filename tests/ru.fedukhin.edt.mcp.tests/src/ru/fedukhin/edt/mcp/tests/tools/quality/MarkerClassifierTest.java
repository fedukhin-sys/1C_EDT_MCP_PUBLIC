package ru.fedukhin.edt.mcp.tests.tools.quality;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerClassifier;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerClassifier.Classified;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerClassifier.Decision;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerClassifier.MarkerCategory;

/** Таблица категорий классификатора (verify-checks.md, уточнение 1). */
public class MarkerClassifierTest {

    private static CheckMarker m(String path, String sourceType, String source, String message,
                                 String raw, String code, boolean syntax) {
        String severity = raw == null ? "error" : switch (raw) {
            case "ERRORS", "BLOCKER", "CRITICAL", "MAJOR" -> "error";
            case "MINOR" -> "warning";
            default -> "info";
        };
        return new CheckMarker("id", "Demo", path, 1, severity, sourceType, source, message, null,
                raw, code, syntax, null);
    }

    private static CheckMarker bsl(String message, String raw, String code) {
        return m("src/CommonModules/X/Module.bsl", "BslEditor", "other", message, raw, code, false);
    }

    /** Живой маркер: код SU241, BLOCKER; блокировать нельзя: платформа выключает только этот перехват. */
    @org.junit.Test
    public void overrideMismatch_shortCode_recognizedByText() {
        CheckMarker live = m("src/CommonModules/M/Module.bsl", "BslEditor", "other",
                "Текст метода имеет отличия от базового метода, что недопустимо в случае расширения \"Изменение и контроль\"",
                "BLOCKER", "SU241", false);
        check(live, MarkerCategory.RUNTIME_RISK, Decision.STRONG_WARN, Decision.STRONG_WARN);
        assertTrue(MarkerClassifier.note(live).contains("выключает"));
    }

    @Test
    public void declaredReturnPropertyWithUndefinedTypeIsDocumentation() {
        String message = "Декларируемое свойство 'ТемператураОт' с типом: 'Число, Неопределено' не возвращается";
        check(bsl(message, "MAJOR", "SU24"), MarkerCategory.STYLE, Decision.WARN, Decision.WARN);
        check(bsl(message, "MAJOR", null), MarkerCategory.STYLE, Decision.WARN, Decision.WARN);
        check(bsl("Переменная 'дэтрн_Настройки' не определена [Сервер]", "ERRORS", "undefined-variable"),
                MarkerCategory.UNDEFINED_SYMBOL, Decision.BLOCK, Decision.BLOCK);
    }

    private static void check(CheckMarker marker, MarkerCategory cat, Decision deploy, Decision build) {
        Classified c = MarkerClassifier.classify(marker);
        assertEquals(marker.message(), cat, c.category());
        assertEquals(marker.message() + " deploy", deploy, c.deploy());
        assertEquals(marker.message() + " build", build, c.build());
    }

    /** По строке на категорию из таблицы. */
    @Test public void table() {
        check(m("src/X/Module.bsl", "BslEditor", "other", "Синтаксическая ошибка. Недопустимая лексема",
                "MAJOR", null, true), MarkerCategory.SYNTAX, Decision.BLOCK, Decision.BLOCK);
        check(bsl("Процедура или функция с таким именем уже определена", "ERRORS", "method-already-defined"),
                MarkerCategory.COMPILE, Decision.BLOCK, Decision.BLOCK);
        check(bsl("Данный модуль может содержать только процедуры и функции", "ERRORS", "only-mehtods-in-module"),
                MarkerCategory.CASCADE, Decision.BLOCK, Decision.BLOCK);
        check(bsl("Переменная 'X' не определена [Тонкий клиент, Сервер]", "ERRORS", "undefined-variable"),
                MarkerCategory.UNDEFINED_SYMBOL, Decision.BLOCK, Decision.BLOCK);
        check(bsl("Тип X не определён [Web-клиент]", "ERRORS", "undefined-type"),
                MarkerCategory.ENV_RISK, Decision.WARN, Decision.WARN);
        check(bsl("Свойство объекта не обнаружено", "MAJOR", "unknown-method-property"),
                MarkerCategory.RUNTIME_RISK, Decision.STRONG_WARN, Decision.WARN);
        check(m("src/Catalogs/C/Forms/F/Form.form", "FormValidationChecker", "other",
                "В форме назначен обработчик \"X\", но метод с таким именем отсутствует в модуле формы",
                "MAJOR", null, false),
                MarkerCategory.FORM_HANDLER, Decision.STRONG_WARN, Decision.BLOCK);
        check(m("src/Configuration/Configuration.mdo", "MdValidationChecker", "other",
                "В поле commonModules установлена потерянная ссылка", "MAJOR", null, false),
                MarkerCategory.DANGLING_REF, Decision.BLOCK, Decision.WARN);
        check(m("src/Catalogs/C/Forms/F/Form.form", "MdValidationChecker", "other",
                "В поле commonModules установлена потерянная ссылка", "MAJOR", null, false),
                MarkerCategory.DANGLING_REF, Decision.STRONG_WARN, Decision.WARN);
        check(m("src/Reports/R/Templates/T/Template.dcs", "MdValidationChecker", "other",
                "Недопустимая лексема \"И\"", "MAJOR", null, false),
                MarkerCategory.QUERY_SYNTAX, Decision.STRONG_WARN, Decision.STRONG_WARN);
        // D7: не запрос в схеме: своя категория с теми же решениями, настоящая ошибка запроса остаётся query-syntax.
        check(m("src/Reports/R/Templates/T/Template.dcs", "MdValidationChecker", "other",
                "Имя варианта отчета \"Основной\" не задано", "MAJOR", null, false),
                MarkerCategory.DCS_SCHEMA, Decision.STRONG_WARN, Decision.STRONG_WARN);
        check(m("src/Reports/R/Templates/T/Template.dcs", "MdValidationChecker", "other",
                "Синтаксическая ошибка в наборе данных", "MAJOR", null, false),
                MarkerCategory.QUERY_SYNTAX, Decision.STRONG_WARN, Decision.STRONG_WARN);
        check(m("src/CommonModules/M/M.mdo", "MdValidationChecker", "other",
                "некорректные настройки: Клиент (обычное приложение)", "MAJOR", null, false),
                MarkerCategory.MD_FLAGS, Decision.WARN, Decision.WARN);
        check(m("src/CommonModules/M/M.mdo", "MdValidationChecker", "other",
                "orphan uuid 1234", "MAJOR", null, false),
                MarkerCategory.MD_ORPHAN, Decision.WARN, Decision.WARN);
        check(bsl("Метод устарел", "MAJOR", "object-deprecated"),
                MarkerCategory.DEPRECATION, Decision.WARN, Decision.WARN);
        check(m("src/X/Module.bsl", "com.e1c.v8codestyle.bsl.check.Safe", "v8codestyle",
                "Отсутствует включение безопасного режима перед вызовом метода Выполнить", "MAJOR", null, false),
                MarkerCategory.SECURITY, Decision.WARN, Decision.WARN);
        check(m("src/X/Module.bsl", "com.e1c.v8codestyle.bsl.check.Loop", "v8codestyle",
                "Цикл содержит вызов метода с запросом", "MAJOR", null, false),
                MarkerCategory.PERFORMANCE, Decision.WARN, Decision.WARN);
        check(m("src/X/Module.bsl", "com.e1c.v8codestyle.bsl.check.Doc", "v8codestyle",
                "Описание экспортируемой функции должно содержать блок", "MAJOR", null, false),
                MarkerCategory.STYLE, Decision.WARN, Decision.WARN);
        check(bsl("Неиспользуемый метод", "MINOR", "unused-local-method"),
                MarkerCategory.QUALITY, Decision.SKIP, Decision.SKIP);
        check(bsl("Совершенно новая диагностика", "ERRORS", null),
                MarkerCategory.UNKNOWN, Decision.BLOCK, Decision.BLOCK);
        check(bsl("Совершенно новая диагностика", "MAJOR", null),
                MarkerCategory.UNKNOWN, Decision.STRONG_WARN, Decision.BLOCK);
        check(m("src/X.mdo", "MdValidationChecker", "other", "Новая диагностика", "MAJOR", null, false),
                MarkerCategory.UNKNOWN, Decision.STRONG_WARN, Decision.WARN);
    }

    /** Английские сообщения и префикс bsl-legacy-: категория по коду, а не по тексту. */
    @Test public void englishMessages_classifiedByCode() {
        check(bsl("Variable 'X' is not defined [Server]", "ERRORS", "bsl-legacy-undefined-variable"),
                MarkerCategory.UNDEFINED_SYMBOL, Decision.BLOCK, Decision.BLOCK);
        check(bsl("Procedure or function with this name is already declared", "ERRORS", "method-already-defined"),
                MarkerCategory.COMPILE, Decision.BLOCK, Decision.BLOCK);
        check(bsl("The method is obsolete", "MAJOR", "bsl-legacy-object-deprecated"),
                MarkerCategory.DEPRECATION, Decision.WARN, Decision.WARN);
        check(bsl("Unused method", "MINOR", "unused-local-method"),
                MarkerCategory.QUALITY, Decision.SKIP, Decision.SKIP);
    }

    /** Признак syntaxError сильнее серьёзности и текста. */
    @Test public void syntaxFlag_winsOverSeverity() {
        Classified c = MarkerClassifier.classify(
                m("src/X/Module.bsl", "BslEditor", "other", "Unexpected token", "TRIVIAL", null, true));
        assertEquals(MarkerCategory.SYNTAX, c.category());
        assertEquals(Decision.BLOCK, c.deploy());
        assertEquals(Decision.BLOCK, c.build());
        assertTrue(c.blocksCompile());
    }

    /** Вкладчик v8codestyle - никогда не компиляция, даже при ERRORS и тексте про неопределённость. */
    @Test public void v8codestyleContributor_neverBlocks() {
        for (String raw : new String[] {"ERRORS", "BLOCKER", "CRITICAL", "MAJOR"}) {
            Classified c = MarkerClassifier.classify(
                    m("src/X/Module.bsl", "com.e1c.v8codestyle.bsl.strict.check.X", "v8codestyle",
                            "Переменная 'X' не определена", raw, null, false));
            assertFalse(raw, c.blocksCompile());
            assertEquals(raw, MarkerCategory.STYLE, c.category());
            assertEquals(raw, Decision.WARN, c.build());
            assertEquals(raw, Decision.WARN, c.deploy());
        }
        // Вкладчик определяется и по полному идентификатору, если каталог не знает проверку.
        Classified c = MarkerClassifier.classify(
                m("src/X/Module.bsl", "com.e1c.v8codestyle.bsl.check.Y", "other", "что-то", "ERRORS", null, false));
        assertFalse(c.blocksCompile());
    }

    /** Подстрока «безопасн» не должна снимать блокировку: это имя переменной. */
    @Test public void unsafeVariableName_stillBlocks() {
        Classified c = MarkerClassifier.classify(
                bsl("Переменная 'НебезопасныйВызов' не определена", "ERRORS", null));
        assertEquals(MarkerCategory.UNDEFINED_SYMBOL, c.category());
        assertTrue(c.blocksCompile());
        // И то же без сырой серьёзности и кода (старый DTO, info).
        CheckMarker old = new CheckMarker("i", "Demo", "", 1, "info", "BslEditor", "other",
                "Функция 'НебезопасныйВызов' не определена", null);
        assertTrue(MarkerClassifier.classify(old).blocksCompile());
    }

    @Test public void undefinedContexts_envRiskOnlyWhenAllContextsAreEnv() {
        assertEquals(MarkerCategory.ENV_RISK, MarkerClassifier.classify(
                bsl("Переменная 'X' не определена [Web-клиент, Мобильный клиент]", "ERRORS", "undefined-variable"))
                .category());
        assertEquals(MarkerCategory.UNDEFINED_SYMBOL, MarkerClassifier.classify(
                bsl("Переменная 'X' не определена [Web-клиент, Сервер]", "ERRORS", "undefined-variable"))
                .category());
        assertEquals(MarkerCategory.UNDEFINED_SYMBOL, MarkerClassifier.classify(
                bsl("Переменная 'X' не определена", "ERRORS", "undefined-variable")).category());
        assertEquals(MarkerCategory.UNDEFINED_SYMBOL, MarkerClassifier.classify(bsl(
                "Переменная 'X' не определена [Толстый клиент (управляемое приложение)]", "ERRORS",
                "undefined-variable")).category());
    }

    /** Блок только деплоя или только сборки тоже считается блокировкой компиляции. */
    @Test public void blocksCompile_isAnyBlock() {
        Classified dangling = MarkerClassifier.classify(
                m("src/Configuration/Configuration.mdo", "MdValidationChecker", "other",
                        "В поле commonModules установлена потерянная ссылка", "MAJOR", null, false));
        assertTrue(dangling.blocksDeploy());
        assertFalse(dangling.blocksBuild());
        assertTrue(dangling.blocksCompile());
        Classified form = MarkerClassifier.classify(
                m("src/Catalogs/C/Forms/F/Form.form", "FormValidationChecker", "other",
                        "В форме назначен обработчик \"X\", но метод отсутствует", "MAJOR", null, false));
        assertFalse(form.blocksDeploy());
        assertTrue(form.blocksBuild());
        assertTrue(form.blocksCompile());
        Classified foreign = MarkerClassifier.classify(
                m("src/X.mdo", "MdValidationChecker", "other", "Новая диагностика", "ERRORS", null, false));
        assertTrue(foreign.blocksDeploy());
        assertFalse(foreign.blocksBuild());
        assertTrue(foreign.blocksCompile());
    }

    /** Нераспознанное замечание проверки форм с MAJOR и выше: сильное предупреждение в обеих операциях. */
    @Test public void unknownFormCheckerMajor_isStrongWarnEverywhere() {
        for (String raw : new String[] {"MAJOR", "ERRORS", "CRITICAL"}) {
            check(m("src/Catalogs/C/Forms/F/Form.form", "FormValidationChecker", "other",
                    "Совсем новая диагностика формы", raw, null, false),
                    MarkerCategory.UNKNOWN, Decision.STRONG_WARN, Decision.STRONG_WARN);
        }
    }

    /** Суффикс [Web-клиент] без неопределённости не делает ERRORS риском окружения. */
    @Test public void webSuffixWithoutUndefined_keepsBlock() {
        Classified c = MarkerClassifier.classify(
                bsl("Что-то неожиданное в контексте [Web-клиент]", "ERRORS", null));
        assertEquals(MarkerCategory.UNKNOWN, c.category());
        assertTrue(c.blocksCompile());
    }

    @Test public void wireNames() {
        assertEquals("undefined-symbol", MarkerCategory.UNDEFINED_SYMBOL.wire());
        assertEquals("form-handler", MarkerCategory.FORM_HANDLER.wire());
        assertEquals("syntax", MarkerCategory.SYNTAX.wire());
    }

    /** Расхождение текста перехвата с базовым методом: платформа выключает перехват, не блокирует загрузку. */
    @Test public void overrideTextDiffersFromBase_isRuntimeRiskStrongWarnEverywhere() {
        CheckMarker marker = bsl("Текст метода отличается от базового", "ERRORS", "method-text-has-differences-base-method");
        check(marker, MarkerCategory.RUNTIME_RISK, Decision.STRONG_WARN, Decision.STRONG_WARN);
        assertFalse(MarkerClassifier.classify(marker).blocksCompile());
        String note = MarkerClassifier.note(marker);
        assertTrue(note, note.contains("выключает этот перехват") && note.contains("типовой код"));
        assertEquals(null, MarkerClassifier.note(bsl("x", "MAJOR", "unknown-method-property")));
    }
}
