package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.md.internal.InterceptorCheck;

public class ListInterceptorsToolTest {
    private static final String BASE = "Процедура Работа(А, Б = 0) Экспорт\n Сообщить(1);\nКонецПроцедуры";
    private static final String COPY = "// &После(\"Ложный\")\n&После(\"Работа\")\n"
            + "Процедура Расш_Работа(Х, У) Экспорт\nКонецПроцедуры";

    @org.junit.Rule public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    @Test public void firstLineAnnotationAfterBomIsCheckedAgainstBaseFile() throws Exception {
        var ext = temp.newFolder("ext").toPath();
        var base = temp.newFolder("base").toPath();
        java.nio.file.Files.writeString(ext.resolve("Module.bsl"), "\uFEFF" + COPY.substring(COPY.indexOf('\n') + 1));
        java.nio.file.Files.writeString(base.resolve("Module.bsl"), "\uFEFF" + BASE.replace("Б = 0", "Б, В"));
        var report = InterceptorCheck.project(ext, base);
        assertEquals(1, report.get("total"));
        assertEquals(Map.of("signatureConflict", 1), report.get("counts"));
    }

    @Test public void signatureIgnoresNamesAndDefaultsButReportsCountAndLostExport() throws Exception {
        assertEquals("inSync", single(COPY,BASE).get("status"));
        assertEquals("signatureConflict",single(COPY,BASE.replace("Б = 0","Б, В")).get("status"));
        assertEquals("signatureConflict",single(COPY,BASE.replace(" Экспорт","")).get("status"));
        assertEquals("notValidated",single(COPY,null).get("status"));
    }

    @Test public void controlledTextKeepsOriginalCodeAndDiscardsInsertion() throws Exception {
        String copy = "&ИзменениеИКонтроль(\"Работа\")\n" + BASE.replace("Работа(","Расш_Работа(")
                .replace(" Сообщить", "#Вставка\n Сообщить(2);\n#КонецВставки\n Сообщить");
        assertEquals("inSync",single(copy,BASE).get("status"));
        assertEquals("textConflict",single(copy,BASE.replace("Сообщить(1)","Сообщить(3)")).get("status"));
    }

    @Test public void completeDeclarationSurvivesAnUnrelatedBodyDiagnostic() throws Exception {
        String extra = "Процедура Другая()\n Сообщить(1) Сообщить(2);\nКонецПроцедуры\n";
        assertEquals("inSync",single(COPY,extra + BASE).get("status"));
    }

    private Map<String,Object> single(String copy,String base) throws Exception {
        List<Map<String,Object>> rows = InterceptorCheck.inspect(copy,base);
        assertEquals(1,rows.size());
        assertEquals("Работа",rows.get(0).get("target"));
        return rows.get(0);
    }
}
