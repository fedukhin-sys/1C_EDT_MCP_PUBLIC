package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.QueryInputs;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.QueryValidationService.Check;

public class ValidateQueryToolTest {
    @Test public void moduleUnavailable_reportsUnsupported() {
        var error = assertThrows(ToolException.class, () ->
            ru.fedukhin.edt.mcp.tools.bslsem.internal.QueryValidationService.languageInjector("missing.edt.ql", "Ql"));
        assertTrue(error.getMessage().contains("отсутствует поддержка языка Ql"));
    }
    @Test public void modelNotReady_verdictNull() {
        var check = new Check();
        assertNull(check.verdict(true));
    }
    @Test public void unresolvedSource_partial() {
        var check = new Check(); check.modelReady = true;
        check.unresolvedSources.add(Map.of("source","&List","reason","unknown"));
        check.errors.add(Map.of("code","Field not found"));
        assertEquals("PARTIAL", check.verdict(true));
        check.errors.add(Map.of("code","Field not found","sourceResolved",true));
        assertEquals("INVALID", check.verdict(true));
        check.errors.clear();
        check.syntaxProblem = true;
        assertEquals("INVALID", check.verdict(true));
    }
    @Test public void pathMethodExtractsAll_queriesWithSourceLines() throws Exception {
        String source = "Процедура Другая()\nКонецПроцедуры\nФункция Выборка()\n"
            + "А = \"SELECT\n|1\";\nБ = \"ВЫБРАТЬ\n|2\";\nКонецФункции";
        var inputs = QueryInputs.module(source,"выборка");
        assertEquals(2, inputs.size());
        assertEquals(4, inputs.get(0).line());
        assertEquals(6, inputs.get(1).line());
        assertTrue(inputs.get(1).complete());
    }
    @Test public void xmlSelectsNamedDcsDatasetOrDynamicList() throws Exception {
        String dcs = "<DataCompositionSchema xmlns='urn:test'><dataSet><name>A</name><query>SELECT 1</query></dataSet>"
            + "<dataSet><name>B</name><query>SELECT &amp;X</query></dataSet></DataCompositionSchema>";
        assertEquals("SELECT &X",QueryInputs.xml(dcs,"b",false));
        assertEquals("ВЫБРАТЬ &Параметр",QueryInputs.xml("<?xml version='1.0' encoding='windows-1251'?>"
            + "<DataCompositionSchema><dataSet><dataSet><name>Вложенный</name><query>ВЫБРАТЬ &amp;Параметр</query>"
            + "</dataSet></dataSet></DataCompositionSchema>","Вложенный",false));
        String form = "<Form><attributes><name>Список</name><extInfo><queryText>ВЫБРАТЬ 1</queryText></extInfo></attributes></Form>";
        assertEquals("ВЫБРАТЬ 1",QueryInputs.xml(form,"Список",true));
        assertThrows(ToolException.class, () -> QueryInputs.xml(form,"ЧужоеИмя",true));
    }
}
