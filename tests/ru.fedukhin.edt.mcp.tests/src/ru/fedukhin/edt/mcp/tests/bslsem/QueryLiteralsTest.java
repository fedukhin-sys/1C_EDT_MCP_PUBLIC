package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.QueryLiterals;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.TempTableFlow;

public class QueryLiteralsTest {
    @Test public void multilineLiteral_extracted() {
        var queries = QueryLiterals.extract("Асинх Процедура Выгрузить()\n"
            + " Текст = \"ВЫБРАТЬ \"\"Позиция\"\"\n|КАК Имя\";\nКонецПроцедуры");
        assertEquals(1, queries.size());
        var q = queries.get(0);
        assertEquals("Выгрузить", q.method);
        assertEquals(2, q.line);
        assertEquals("ВЫБРАТЬ \"Позиция\"\nКАК Имя", q.text);
        assertTrue(q.complete);
    }
    @Test public void concatenation_marksIncomplete() {
        var queries = QueryLiterals.extract("Query.Text = \"SELECT\n| 1\" \n + Extra;");
        assertEquals(1, queries.size());
        assertFalse(queries.get(0).complete);
    }
    @Test public void stringReplacement_inSameMethod_isPartial() {
        var q = QueryLiterals.extract("Процедура Запросы()\nЗапрос.Текст = \"ВЫБРАТЬ\n|1\";\n"
            + "Запрос.Текст = СтрЗаменить(Запрос.Текст, \"1\", \"2\");\nКонецПроцедуры");
        assertFalse(q.get(0).complete);
    }
    @Test public void unrelatedReplacement_keepsLiteralComplete() {
        var q = QueryLiterals.extract("Процедура Запросы()\nЗапрос.Текст = \"ВЫБРАТЬ\n|1\";\n"
            + "Шапка = СтрЗаменить(Шапка, \"1\", \"2\");\nКонецПроцедуры");
        assertTrue(q.get(0).complete);
    }
    @Test public void singleLine_skipped() {
        assertTrue(QueryLiterals.extract("Подсказка = \"Выбрать файл\";").isEmpty());
    }
    @Test public void readBeforePut_invalid() {
        assertEquals(1, TempTableFlow.check("SELECT A.X FROM Tmp AS A; SELECT 1 AS X INTO Tmp").size());
        assertTrue(TempTableFlow.check("SELECT 1 AS X INTO Tmp; SELECT A.X FROM Tmp AS A").isEmpty());
    }
}
