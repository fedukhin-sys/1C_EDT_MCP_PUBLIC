package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.privacy.ContentPatterns;

public class ContentPatternsTest {
    @Test public void masksEmailAndPhoneAndSnils() {
        String out = ContentPatterns.maskInline("Контакт ivan@mail.ru тел +7 (912) 345-67-89 СНИЛС 112-233-445 95");
        assertFalse(out.contains("ivan@mail.ru"));
        assertFalse(out.contains("345-67-89"));
        assertFalse(out.contains("112-233-445 95"));
        assertTrue(out.contains("Контакт"));
    }
    @Test public void masksInnAndOgrn() {
        assertFalse(ContentPatterns.maskInline("ИНН 7707083893").contains("7707083893"));
        assertFalse(ContentPatterns.maskInline("ОГРН 1027700132195").contains("1027700132195"));
    }
    @Test public void doesNotMaskInnocentNumbers() {
        // цена, количество, короткие номера — не трогаем
        assertEquals("Сумма 1500 руб, кол-во 42", ContentPatterns.maskInline("Сумма 1500 руб, кол-во 42"));
        assertFalse(ContentPatterns.hasPii("год 2026, страниц 12"));
    }
    @Test public void hasPiiNullIsSafe() {
        assertFalse(ContentPatterns.hasPii(null));
        assertNull(ContentPatterns.maskInline(null));
    }
    @Test public void innLabeledAsInnNotPassport() {
        assertTrue(ContentPatterns.maskInline("ИНН 7707083893").contains("[скрыто:инн]"));
    }
    @Test public void spacedPassportLabeled() {
        assertTrue(ContentPatterns.maskInline("паспорт 12 34 567890").contains("[скрыто:паспорт]"));
    }

    /** CLAUDE.md заявлял охват «БИК/р/с», а паттернов на них не было вовсе. */
    @Test public void masksBankAccountAndBik() {
        String masked = ContentPatterns.maskInline("р/с 40702810900000012345, БИК 044525225");
        assertFalse(masked.contains("40702810900000012345"));
        assertTrue(masked.contains("[скрыто:счёт]"));
        assertFalse(masked.contains("044525225"));
        assertTrue(masked.contains("[скрыто:бик]"));
    }

    @Test public void masksCardNumber() {
        assertFalse(ContentPatterns.maskInline("карта 4276380012345678").contains("4276380012345678"));
        assertTrue(ContentPatterns.maskInline("карта 4276 3800 1234 5678").contains("[скрыто:карта]"));
    }

    /** СНИЛС без разделителей — 11 цифр. */
    @Test public void masksSnilsWithoutSeparators() {
        assertFalse(ContentPatterns.maskInline("СНИЛС 11223344595").contains("11223344595"));
    }

    /** 8XXXXXXXXXX — тоже 11 цифр, но это телефон: метка обязана быть телефонной. */
    @Test public void plainPhone_isLabelledAsPhone_notSnils() {
        assertTrue(ContentPatterns.maskInline("тел 89161234567").contains("[скрыто:телефон]"));
    }

    // ---- T94 (A22): номера, склеенные с текстом, маскируются на любой Java ----

    @Test public void glued_inn_masked() {
        String out = ContentPatterns.maskInline("ИНН7707083893");
        assertFalse(out.contains("7707083893"));
        assertTrue(out, out.contains("[скрыто:инн]"));
        assertTrue(ContentPatterns.maskInline("ИНН:7707083893;").contains("[скрыто:инн]"));
    }

    @Test public void glued_snils_ogrn_card_account_bik_masked() {
        String out = ContentPatterns.maskInline(
            "СНИЛС11223344595 ОГРН1027700132195 карта4276380012345678"
            + " рс40702810900000012345 БИК044525225 снилс112-233-445 95х");
        assertFalse(out, out.matches(".*\\d{9}.*"));
        assertTrue(out, out.contains("[скрыто:снилс]"));
        assertTrue(out, out.contains("[скрыто:огрн]"));
        assertTrue(out, out.contains("[скрыто:карта]"));
        assertTrue(out, out.contains("[скрыто:счёт]"));
        assertTrue(out, out.contains("[скрыто:бик]"));
        assertTrue(ContentPatterns.maskInline("тел89161234567.").contains("[скрыто:телефон]"));
        assertTrue(ContentPatterns.maskInline("паспорт4510 123456").contains("[скрыто:паспорт]"));
    }

    @Test public void digitsInsideLongerNumber_notMaskedAsInn() {
        assertEquals("12345678901234567", ContentPatterns.maskInline("12345678901234567"));
        assertEquals("число 12345678901234", ContentPatterns.maskInline("число 12345678901234"));
        assertFalse(ContentPatterns.hasPii("123456789012345678901"));
    }

    @Test public void latinGlued_masked() {
        String out = ContentPatterns.maskInline("INN7707083893 tel89161234567 OGRN1027700132195");
        assertFalse(out, out.matches(".*\\d{10}.*"));
        assertTrue(out, out.contains("[скрыто:инн]"));
        assertTrue(out, out.contains("[скрыто:телефон]"));
        assertTrue(out, out.contains("[скрыто:огрн]"));
    }

    @Test public void orderBetweenPatterns_unchanged() {
        // телефон раньше СНИЛС (11 цифр)
        assertEquals("[скрыто:телефон]", ContentPatterns.maskInline("89161234567"));
        assertEquals("[скрыто:снилс]", ContentPatterns.maskInline("11223344595"));
        // паспорт не забирает ИНН: хвост ИНН не превращается в паспорт
        String out = ContentPatterns.maskInline("ИНН 7707083893 12 34 567890");
        assertEquals("ИНН [скрыто:инн] [скрыто:паспорт]", out);
        assertEquals("[скрыто:инн]", ContentPatterns.maskInline("7707083893"));
        assertEquals("[скрыто:паспорт]", ContentPatterns.maskInline("4510 123456"));
    }

    /** Поведение \b меняется с Java 19; в цифровых шаблонах его быть не должно. */
    @Test public void behaviorIndependentOfJavaVersion() throws Exception {
        int digitPatterns = 0;
        for (java.lang.reflect.Field f : ContentPatterns.class.getDeclaredFields()) {
            if (f.getType() != java.util.regex.Pattern.class) continue;
            f.setAccessible(true);
            String p = ((java.util.regex.Pattern) f.get(null)).pattern();
            assertFalse(f.getName() + ": \\b зависит от версии Java: " + p, p.contains("\\b"));
            if (p.contains("\\d")) {
                digitPatterns++;
                assertTrue(f.getName() + ": нет (?<!\\d): " + p, p.startsWith("(?<!\\d)"));
                assertTrue(f.getName() + ": нет (?!\\d): " + p, p.endsWith("(?!\\d)"));
            }
        }
        assertTrue(digitPatterns >= 9);
    }

    /** Значение ключа с переводом строки: хвост не должен уйти клиенту. */
    @Test public void dbKeyValues_multilineValue_tailHidden() {
        String out = ContentPatterns.maskInline(
            "DETAIL: Key (_fld1)=(Иванов\nИван Иванович) already exists.\nдальше текст");
        assertFalse(out, out.contains("Иванов"));
        assertTrue(out, out.contains("_fld1"));
        assertTrue(out, out.contains("дальше текст"));
    }

    @Test public void dbKeyValues_foreignKeyAndRussianText() {
        String en = ContentPatterns.maskInline("DETAIL: Key (_fld1)=(Иванов) is not present in table \"t\".");
        assertFalse(en, en.contains("Иванов"));
        String ru = ContentPatterns.maskInline("ПОДРОБНОСТИ: Ключ (_fld1)=(Петров\nПётр) отсутствует в таблице \"t\".");
        assertFalse(ru, ru.contains("Петров"));
        assertFalse(ru, ru.contains("Пётр"));
    }

    @Test public void failingRow_valuesHidden() {
        String en = ContentPatterns.maskInline("ERROR: null value\nDETAIL: Failing row contains (1, Иванов, null).\nдальше");
        assertFalse(en, en.contains("Иванов"));
        assertTrue(en, en.contains("дальше"));
        String ru = ContentPatterns.maskInline("ПОДРОБНОСТИ: Ошибочная строка содержит (1, Петров\nПётр).");
        assertFalse(ru, ru.contains("Петров"));
        assertFalse(ru, ru.contains("Пётр"));
    }

    /** Лишние скобки не должны давать квадратичное время на длинной строке без значения ключа. */
    @Test(timeout = 5000) public void dbKeyValues_longTextWithoutValue_notQuadratic() {
        String text = "Key (a ".repeat(100_000);
        assertEquals(text, ContentPatterns.maskInline(text));
    }
}
