package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BaseMethodChecker;

public class BaseMethodCheckerTest {
    private static final String BASE = "Процедура Записать(Знач Объект,\n Режим = \"(,)\") Экспорт\n"
            + "    Сообщить(Объект); // исходная строка\nКонецПроцедуры";
    private static final String BEFORE = "&Перед(\"Записать\")\nПроцедура Расш_Записать()\nКонецПроцедуры";

    @Test public void wrongSignature_refusedBeforeWrite() {
        ToolException ex = assertThrows(ToolException.class,
                () -> BaseMethodChecker.prepare(BASE, BEFORE, false, "", false));
        assertTrue(ex.getMessage(), ex.getMessage().contains("параметр"));
    }

    @Test public void missingMethod_refused() {
        ToolException ex = assertThrows(ToolException.class,
                () -> BaseMethodChecker.prepare(BASE, BEFORE.replace("\"Записать\"", "\"Удалить\""), false, "", false));
        assertTrue(ex.getMessage(), ex.getMessage().contains("Удалить"));
    }

    @Test public void generateFromBase_copiesSignatureAndBody() throws Exception {
        String generated = BaseMethodChecker.prepare(BASE, BEFORE.replace("&Перед", "&ИзменениеИКонтроль"),
                true, "    Сообщить(Режим);", false);
        assertTrue(generated, generated.contains("Расш_Записать(Знач Объект,\n Режим = \"(,)\")"));
        assertTrue(generated, generated.contains("    Сообщить(Объект); // исходная строка"));
        assertTrue(generated, generated.contains("#Вставка\n    Сообщить(Режим);\n#КонецВставки"));
        assertTrue(generated, generated.contains("&ИзменениеИКонтроль(\"Записать\")"));
    }
    @Test public void before_acceptsRenamedPositionalParameters() throws Exception {
        String handler = BEFORE.replace("Расш_Записать()", "Расш_Записать(Знач Первый, Второй)");
        assertEquals(handler, BaseMethodChecker.prepare(BASE, handler, false, "", false));
        ToolException ex = assertThrows(ToolException.class,
                () -> BaseMethodChecker.prepare(BASE, handler.replace("Знач ", ""), false, "", false));
        assertTrue(ex.getMessage(), ex.getMessage().contains("передачи параметра 1"));
    }

    @Test public void aroundPreferenceRecognizesEnglishAndIgnoresComments() throws Exception {
        String base = "Function Total() Export\nReturn 1;\nEndFunction";
        String handler = "&Around(\"Total\")\nFunction Ext_Total()\nReturn 2;\nEndFunction";
        assertEquals(handler, BaseMethodChecker.prepare(base, handler, false, "", false));
        ToolException ex = assertThrows(ToolException.class,
                () -> BaseMethodChecker.prepare(base, handler, false, "", true));
        assertTrue(ex.getMessage(), ex.getMessage().contains("запрещена"));
        String own = "// &Around(\"Missing\")\nProcedure Local()\nEndProcedure";
        assertEquals(own, BaseMethodChecker.prepare(null, own, false, "", true));
    }

    @Test public void generateFromBase_preservesFormContext() throws Exception {
        String template = BEFORE.replace("&Перед", "&ИзменениеИКонтроль");
        String base = "&НаСервереБезКонтекста\n" + BASE;
        assertTrue(BaseMethodChecker.prepare(base, template, true, "", false)
                .contains("&НаСервереБезКонтекста\nПроцедура Расш_Записать"));
        assertThrows(ToolException.class, () -> BaseMethodChecker.prepare(base,
                "&НаКлиенте\n" + template, true, "", false));
    }
}
