package ru.fedukhin.edt.mcp.tests.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslMasker;

public class BslMaskerTest {

    @Test
    public void multilineString_masked() {
        String src = "А = \"Процедура Х()\n|КонецПроцедуры\";\nБ = 1;";
        String masked = BslMasker.mask(src);
        assertFalse(masked.contains("Процедура"));
        assertFalse(masked.contains("КонецПроцедуры"));
        assertTrue("код после строки остаётся", masked.endsWith(";\nБ = 1;"));
        assertEquals(src.length(), masked.length());
    }

    @Test
    public void doubledQuote_staysInsideString() {
        String masked = BslMasker.mask("А = \"он сказал \"\"Функция\"\" и ушёл\"; Б = 2;");
        assertFalse(masked.contains("Функция"));
        assertTrue(masked.contains("Б = 2;"));
    }

    @Test
    public void comment_masked() {
        String src = "// Процедура в комментарии\nА = 1; // Функция тут\n";
        String masked = BslMasker.mask(src);
        assertFalse(masked.contains("Процедура"));
        assertFalse(masked.contains("Функция"));
        assertTrue(masked.contains("А = 1;"));
    }

    @Test
    public void slashesInsideString_arenotComment() {
        String masked = BslMasker.mask("А = \"http://x\"; Б = 3;");
        assertTrue("// внутри строки не открывает комментарий", masked.contains("Б = 3;"));
    }

    @Test
    public void newlines_preserved() {
        String src = "// c1\r\nА = \"x\n|y\n|z\";\r\n// c2\nБ = 1;";
        String masked = BslMasker.mask(src);
        assertEquals(src.length(), masked.length());
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '\n' || c == '\r') assertEquals("перевод строки на позиции " + i, c, masked.charAt(i));
        }
    }

    @Test
    public void unterminatedString_endsAtLineWithoutContinuation() {
        String masked = BslMasker.mask("А = \"битая\nПроцедура П()\nКонецПроцедуры");
        assertTrue("строка без | в начале следующей строки закончилась", masked.contains("Процедура П()"));
    }

    /** Строка-комментарий между строками многострочного литерала не обрывает литерал (синтаксис запросов 1С). */
    @Test
    public void commentBetweenLiteralLines_staysInsideLiteral() {
        String src = "Т = \"ВЫБРАТЬ\n// Процедура Призрак()\n\t|ИЗ Х\n  // ещё Функция\n|ГДЕ Я\";\nПроцедура П()\nКонецПроцедуры";
        String masked = BslMasker.mask(src);
        assertFalse(masked, masked.contains("Призрак"));
        assertFalse(masked, masked.contains("Функция"));
        assertFalse(masked, masked.contains("ГДЕ"));
        assertTrue("код после литерала остаётся", masked.endsWith(";\nПроцедура П()\nКонецПроцедуры"));
    }

    /** Комментарий, за которым нет строки с «|», литерал не продолжает: он закончился раньше. */
    @Test
    public void commentWithoutContinuation_endsLiteral() {
        String masked = BslMasker.mask("А = \"битая\n// просто комментарий\nПроцедура П()\nКонецПроцедуры");
        assertTrue(masked.contains("Процедура П()"));
        assertFalse(masked.contains("просто комментарий"));
    }

    /** Длина и позиции переводов строк сохраняются, иначе номера строк маркеров и смещения правок поедут. */
    @Test
    public void lineBreaksAndLengthSurvive() {
        String[] sources = {
            "Т = \"а\n// к\n|б\";\r\nВ = 1; // х\r\n",
            "// 1\n\"\n|\n// 2\n|\n\";\n",
            "А = \"битая\r\n// к\r\nБ = 2;\r\n",
        };
        for (String src : sources) {
            String masked = BslMasker.mask(src);
            assertEquals(src.length(), masked.length());
            for (int i = 0; i < src.length(); i++) {
                char c = src.charAt(i);
                if (c == '\n' || c == '\r') {
                    assertEquals("перевод строки на позиции " + i + " в " + src.replace("\n", "\\n").replace("\r", "\\r"),
                        c, masked.charAt(i));
                } else {
                    assertFalse("перевод строки появился на позиции " + i,
                        masked.charAt(i) == '\n' || masked.charAt(i) == '\r');
                }
            }
        }
    }

    /** Строка из одних пробелов (и пустая) между строками литерала его не обрывает. */
    @Test
    public void blankLineBetweenLiteralLines_staysInsideLiteral() {
        String src = "Т = \"ВЫБРАТЬ\n   \n\t\n|Процедура П()\n|ИЗ Х\";\nФункция Ф()\nКонецФункции";
        String masked = BslMasker.mask(src);
        assertFalse(masked, masked.contains("Процедура"));
        assertFalse(masked, masked.contains("ИЗ Х"));
        assertTrue(masked, masked.endsWith(";\nФункция Ф()\nКонецФункции"));
        assertEquals(src.length(), masked.length());
    }

    @Test
    public void nullAndEmpty() {
        assertEquals("", BslMasker.mask(""));
        assertEquals("", BslMasker.mask(null));
    }
}
