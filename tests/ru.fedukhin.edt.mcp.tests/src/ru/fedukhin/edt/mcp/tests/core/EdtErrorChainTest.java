package ru.fedukhin.edt.mcp.tests.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;

public class EdtErrorChainTest {

    private static final String PLUGIN = "ru.fedukhin.edt.mcp.tests";

    @Test
    public void nestedStatus_ordered() {
        IllegalStateException deep = new IllegalStateException("корень");
        RuntimeException mid = new RuntimeException("середина", deep);
        MultiStatus top = new MultiStatus(PLUGIN, 0, "верх", null);
        top.add(new Status(IStatus.ERROR, PLUGIN, "первый ребёнок", mid));
        top.add(new Status(IStatus.ERROR, PLUGIN, "второй ребёнок"));

        assertEquals(List.of("верх", "первый ребёнок", "середина", "корень", "второй ребёнок"),
            EdtErrorChain.messages(top));
        assertEquals("корень", EdtErrorChain.rootMessage(top, null));
    }

    @Test
    public void coreExceptionStatusIsWalked() {
        CoreException ce = new CoreException(new Status(IStatus.ERROR, PLUGIN, "обёртка",
            new RuntimeException("внутри статуса")));
        List<Throwable> causes = EdtErrorChain.causes(ce);
        assertEquals(2, causes.size());
        assertSame(ce, causes.get(0));
        assertEquals("внутри статуса", EdtErrorChain.rootMessage(ce));
    }

    @Test(timeout = 5000)
    public void cycle_terminates() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertEquals(2, EdtErrorChain.causes(a).size());
        assertEquals(List.of("a", "b"), EdtErrorChain.messages(a));
    }

    @Test
    public void blankMessagesSkipped_rootEmptyWhenNone() {
        assertEquals("", EdtErrorChain.rootMessage(new UnsupportedOperationException()));
        assertTrue(EdtErrorChain.messages(new UnsupportedOperationException()).isEmpty());
    }

    @Test
    public void withRootCause_appendsOnlyWhenNew() {
        Exception e = new Exception("верх", new Exception("низ"));
        assertEquals("верх (rootCause: низ)", EdtErrorChain.withRootCause("верх", e));
        assertEquals("верх: низ", EdtErrorChain.withRootCause("верх: низ", e));
    }

    @Test
    public void maskSecrets_hidesPassword() {
        String masked = EdtErrorChain.maskSecrets(
            "1cv8.exe DESIGNER /F C:\\db /N admin /P s3cret /UCkod123 /DBPwd dbpass /DBPassword \"p w\" конец");
        assertFalse(masked, masked.contains("s3cret"));
        assertFalse(masked, masked.contains("kod123"));
        assertFalse(masked, masked.contains("dbpass"));
        assertFalse(masked, masked.contains("p w"));
        assertTrue(masked, masked.contains("/N admin"));
        assertTrue(masked, masked.contains("конец"));
        assertNull(EdtErrorChain.maskSecrets(null));
    }

    @Test
    public void maskSecrets_ignoresCaseAndCoversGluedValues() {
        String masked = EdtErrorChain.maskSecrets(
            "1cv8 DESIGNER /n admin /p s3cret /Pglued1 /pglued2 /uckod3 /dbpwd dbpass2 /DBPASSWORD\"q w\" /Pпароль4 конец");
        for (String leaked : new String[] {"s3cret", "glued1", "glued2", "kod3", "dbpass2", "q w", "пароль4"}) {
            assertFalse(leaked + " в " + masked, masked.contains(leaked));
        }
        assertTrue(masked, masked.contains("/n admin"));
        assertTrue(masked, masked.contains("конец"));
        assertEquals("/p ***", EdtErrorChain.maskSecrets("/p secret"));
        assertEquals("/P***", EdtErrorChain.maskSecrets("/Psecret"));
        String untouched = "файл C:/projects/x и http://h/path";
        assertEquals(untouched, EdtErrorChain.maskSecrets(untouched));
    }

    @Test
    public void invokeNoArg_reportsMissingMethod() {
        EdtErrorChain.Reflected r = EdtErrorChain.invokeNoArg("x", "noSuchMethod");
        assertFalse(r.present());
        assertTrue(r.failure(), r.failure().contains("NoSuchMethod"));
        assertEquals("x", EdtErrorChain.invokeNoArg("x", "toString").value());
    }

    private static void assertHidden(String input, String expected, String... leaks) {
        String masked = EdtErrorChain.maskSecrets(input);
        for (String leak : leaks) {
            assertFalse(leak + " в " + masked, masked.contains(leak));
        }
        assertEquals(expected, masked);
    }

    @Test
    public void maskSecrets_valueWithSpecialCharacters() {
        assertHidden("/P\"se cret", "/P***", "cret");
        assertHidden("/P\"se cret\nследующая", "/P***\nследующая", "cret");
        assertHidden("/P\"ab\"\"cd\" /C", "/P*** /C", "cd");
        assertHidden("/P\"ab\"cd /C", "/P*** /C", "cd");
        assertHidden("/P pa,ss /C", "/P *** /C", "ss");
        assertHidden("/P pa;ss /C", "/P *** /C", "ss");
        assertHidden("/P pa)ss /C", "/P *** /C", "ss");
        assertHidden("/Pa\"b /C", "/P*** /C", "b ");
    }

    /** Команда, напечатанная списком: {@code [.., /P, secret, /C]}. */
    @Test
    public void maskSecrets_listForm() {
        assertHidden("[1cv8, /N, admin, /P, secret, /C]", "[1cv8, /N, admin, /P, *** /C]", "secret");
    }

    @Test
    public void maskSecrets_connectionStringKeys() {
        assertHidden("Pwd=secret", "Pwd=***", "secret");
        assertHidden("Srvr=h;DBPwd=secret;Ref=b", "Srvr=h;DBPwd=***;Ref=b", "secret");
        assertHidden("SPwd=secret; далее", "SPwd=***; далее", "secret");
        assertHidden("pwd = \"se cret\";x", "pwd=***;x", "cret");
        assertHidden("DBPwd=\"se cret", "DBPwd=***", "cret");
    }

    @Test
    public void maskSecrets_connectionKeyInsideWordUntouched() {
        assertEquals("MyPwd=x", EdtErrorChain.maskSecrets("MyPwd=x"));
    }

    /** Три формы, которые обязаны остаться: пути и адрес со склеенным {@code /P...}. */
    @Test
    public void maskSecrets_pathsUntouched() {
        for (String untouched : new String[] {"C:/Program Files", "http://P/x", "E:/tmp/Project/x"}) {
            assertEquals(untouched, EdtErrorChain.maskSecrets(untouched));
        }
    }

    /**
     * Опция сразу после слова или знака пути: за ней значение отдельным словом — скрываем (fail-closed),
     * от пути её отличает пробел. Слитное значение после слова неотличимо от пути и остаётся:
     * {@code user/Psecret} выглядит как {@code Catalogs/Products}.
     */
    @Test
    public void maskSecrets_optionGluedToPreviousToken() {
        assertHidden("cmd:/P secret", "cmd:/P ***", "secret");
        assertHidden("//P secret", "//P ***", "secret");
        assertHidden("a./P secret", "a./P ***", "secret");
        assertHidden("/N user/P secret", "/N user/P ***", "secret");
        assertHidden("/N user/P\"se cret\" /C", "/N user/P*** /C", "cret");
        assertEquals("принятый пропуск: неотличимо от пути", "/N user/Psecret",
            EdtErrorChain.maskSecrets("/N user/Psecret"));
        assertEquals("src/Catalogs/Products/Forms", EdtErrorChain.maskSecrets("src/Catalogs/Products/Forms"));
    }

    /** Значение без кавычек обрывается на пробеле: хвост пароля с пробелом регуляркой не отличить от текста. */
    @Test
    public void maskSecrets_unquotedSpaceTailStays_knownLimit() {
        assertEquals("/P *** cret", EdtErrorChain.maskSecrets("/P se cret"));
    }

    @Test(timeout = 5000)
    public void maskSecrets_longUnclosedQuote_noStackOverflow() {
        String masked = EdtErrorChain.maskSecrets("/P\"" + "x\"\"".repeat(200_000));
        assertEquals("/P***", masked);
    }

    /** Значение до {@code ;}, если он есть на строке: пробел внутри пароля строки подключения не обрывает. */
    @Test
    public void maskSecrets_connectionKey_spaceBeforeSemicolon() {
        assertHidden("Pwd=se cret;Srvr=h", "Pwd=***;Srvr=h", "cret");
        assertEquals("без точки с запятой граница только пробел", "Pwd=*** cret",
            EdtErrorChain.maskSecrets("Pwd=se cret"));
    }

    /** Поиск {@code ;} ограничен: много ключей на длинной строке без {@code ;} не дают квадратичное время. */
    @Test(timeout = 5000)
    public void maskSecrets_manyKeysWithoutSemicolon_notQuadratic() {
        String masked = EdtErrorChain.maskSecrets("Pwd=x ".repeat(200_000));
        assertEquals("Pwd=*** ".repeat(200_000), masked);
    }
}
