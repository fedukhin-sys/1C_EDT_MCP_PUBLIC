package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.ModuleStructure;

public class GetModuleStructureToolTest {
    @Test public void astUnavailable_fallsBackToRegex_asyncAnnotationAndNestedRegions() throws Exception {
        String text = "#Область Верх\n#Область Внутри\nПерем Корень Экспорт;\n"
            + "&НаКлиенте\n&После(\"Событие\")\nАсинх Процедура Приём() Экспорт\n"
            + "Перем Локальная;\nКонецПроцедуры\n#КонецОбласти\n#КонецОбласти";
        var result = ModuleStructure.describe(text, null);
        assertEquals("regex", result.get("source"));
        var method = (Map<?,?>)((List<?>)result.get("methods")).get(0);
        assertEquals("Приём", method.get("name"));
        assertEquals(true, method.get("async"));
        assertEquals(true, method.get("export"));
        assertEquals("НаКлиенте", method.get("context"));
        assertTrue(((List<?>)method.get("annotations")).contains("&После(\"Событие\")"));
        assertEquals(6, method.get("startLine"));
        assertEquals(8, method.get("endLine"));
        assertEquals("Внутри", method.get("region"));
        assertEquals(2, ((List<?>)result.get("regions")).size());
        var vars = (List<?>)result.get("variables");
        assertEquals(1, vars.size());
        assertEquals("Корень", ((Map<?,?>)vars.get(0)).get("name"));
    }
}
