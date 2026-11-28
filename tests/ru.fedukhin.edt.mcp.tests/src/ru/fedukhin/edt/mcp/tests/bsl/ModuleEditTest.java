package ru.fedukhin.edt.mcp.tests.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bsl.internal.ModuleEdit;
import ru.fedukhin.edt.mcp.tools.bsl.internal.ModuleEdit.EditSpec;
import ru.fedukhin.edt.mcp.tools.bsl.internal.ModuleEdit.Mode;

/** T74: точечные правки модуля, границы метода, нормализация. */
public class ModuleEditTest {

    private static final String TWO =
        "Процедура А()\n\tА1 = 1;\nКонецПроцедуры\n\nФункция Б()\n\tВозврат 2;\nКонецФункции\n";

    private static EditSpec replace(String method, String text) {
        return new EditSpec(Mode.REPLACE_METHOD, method, text, null, false);
    }

    private static void refused(String source, EditSpec spec, String... mustContain) {
        try {
            ModuleEdit.apply(source, spec);
            fail("ожидался отказ");
        } catch (ToolException e) {
            for (String part : mustContain) {
                assertTrue(e.getMessage(), e.getMessage().contains(part));
            }
        }
    }

    @Test
    public void replaceMethod_keepsOtherMethods() throws Exception {
        String result = ModuleEdit.apply(TWO, replace("Б", "Функция Б()\n\tВозврат 3;\nКонецФункции"));
        assertEquals("Процедура А()\n\tА1 = 1;\nКонецПроцедуры\n\nФункция Б()\n\tВозврат 3;\nКонецФункции\n", result);
    }

    @Test
    public void methodNotFound_refused() {
        refused(TWO, replace("Нет", "x"), "not found");
    }

    @Test
    public void methodInCommentOrLiteralIsNotADefinition() {
        String src = "// Процедура Призрак()\nПроцедура А()\n\tТ = \"Процедура Призрак()\n\t|Функция Призрак()\";\nКонецПроцедуры\n";
        refused(src, replace("Призрак", "x"), "not found");
    }

    /** Task 7: строка-комментарий между строками многострочного литерала не делает «Процедура» определением. */
    @Test
    public void methodInCommentInsideMultilineLiteral_isNotADefinition() throws Exception {
        String src = "Процедура А()\n\tТ = \"ВЫБРАТЬ\n// Функция Призрак()\n\t|ИЗ Х\";\nКонецПроцедуры\n";
        refused(src, replace("Призрак", "x"), "not found");
        String result = ModuleEdit.apply(src, replace("А", "Процедура А()\nКонецПроцедуры"));
        assertEquals("Процедура А()\nКонецПроцедуры\n", result);
    }

    @Test
    public void ambiguousMethod_refused() {
        refused(TWO + "\nПроцедура А()\nКонецПроцедуры\n", replace("А", "x"), "2 times");
    }

    @Test
    public void sameNameInPreprocessorBranches_refused() {
        String src = "#Если Сервер Тогда\nПроцедура П()\nКонецПроцедуры\n#Иначе\nПроцедура П()\nКонецПроцедуры\n#КонецЕсли\n";
        refused(src, replace("П", "x"), "preprocessor");
    }

    @Test
    public void methodNameCaseInsensitive() throws Exception {
        String result = ModuleEdit.apply(TWO, replace("б", "Функция Б()\n\tВозврат 9;\nКонецФункции"));
        assertTrue(result, result.contains("Возврат 9;"));
        assertTrue(result, result.startsWith("Процедура А()"));
    }

    @Test
    public void replaceMethod_keepsPrecedingComment() throws Exception {
        String src = "// Описание Б\n&НаСервере\nФункция Б()\n\tВозврат 2;\nКонецФункции\n";
        String result = ModuleEdit.apply(src, replace("Б", "&НаСервере\nФункция Б()\n\tВозврат 3;\nКонецФункции"));
        assertEquals("// Описание Б\n&НаСервере\nФункция Б()\n\tВозврат 3;\nКонецФункции\n", result);
    }

    @Test
    public void replaceMethod_withOwnComment_replacesOldOne() throws Exception {
        String src = "// Старое\nФункция Б()\nКонецФункции\n";
        String result = ModuleEdit.apply(src, replace("Б", "// Новое\nФункция Б()\nКонецФункции"));
        assertEquals("// Новое\nФункция Б()\nКонецФункции\n", result);
    }

    @Test
    public void searchReplace_multipleMatches_refused() {
        refused("а = 1;\nб = 1;\n", new EditSpec(Mode.SEARCH_REPLACE, null, "2", "= 1", false), "more than once");
    }

    @Test
    public void searchReplace_notFound_refused() {
        refused("а = 1;\n", new EditSpec(Mode.SEARCH_REPLACE, null, "2", "= 7", false), "not found");
    }

    @Test
    public void searchReplace_single_replaced() throws Exception {
        String result = ModuleEdit.apply("а = 1;\nб = 2;\n", new EditSpec(Mode.SEARCH_REPLACE, null, "= 9", "= 2", false));
        assertEquals("а = 1;\nб = 9;\n", result);
    }

    @Test
    public void searchReplace_regex() throws Exception {
        String result = ModuleEdit.apply("а = 1;\nб = 2;\n", new EditSpec(Mode.SEARCH_REPLACE, null, "7", "б = \\d", true));
        assertEquals("а = 1;\n7;\n", result);
    }

    @Test
    public void boundsIncludeAnnotationAndComment() throws Exception {
        String src = "Перем В;\n\n// Первая строка\n// Вторая\n&НаКлиенте\nПроцедура П()\nКонецПроцедуры\n";
        ModuleEdit.Bounds b = ModuleEdit.bounds(src, "П");
        assertEquals(src.indexOf("// Первая"), b.commentStart());
        assertEquals(src.indexOf("&НаКлиенте"), b.annotationStart());
        assertEquals(src.indexOf("Процедура П"), b.headerStart());
        assertEquals(src.indexOf("КонецПроцедуры") + "КонецПроцедуры".length(), b.end());
    }

    @Test
    public void boundsStopAtBlankLine() throws Exception {
        String src = "// не относится\n\nПроцедура П()\nКонецПроцедуры\n";
        ModuleEdit.Bounds b = ModuleEdit.bounds(src, "П");
        assertEquals(src.indexOf("Процедура"), b.commentStart());
    }

    @Test
    public void terminatorHasWordBoundary() throws Exception {
        String src = "Процедура П()\n\tEndProcedureResult = 1;\n\tКонецПроцедурыХ = 2;\nКонецПроцедуры\n";
        ModuleEdit.Bounds b = ModuleEdit.bounds(src, "П");
        assertEquals(src.length() - 1, b.end());
    }

    @Test
    public void unboundableForm_refused() {
        String multiLine = "Процедура П(\n\tА,\n\tБ)\nКонецПроцедуры\n";
        refused(multiLine, replace("П", "x"), "several lines");
        String oneLine = "Процедура П() КонецПроцедуры\n";
        refused(oneLine, replace("П", "x"), "one line");
    }

    @Test
    public void nestedDeclaration_refused() {
        String src = "Процедура П()\nПроцедура Q()\nКонецПроцедуры\n";
        refused(src, replace("П", "x"), "another declaration");
    }

    @Test
    public void codeBeforeMethodOnSameLine_keptOutside() throws Exception {
        String src = "Перем В; Процедура П()\n\tx = 1;\nКонецПроцедуры\n";
        String result = ModuleEdit.apply(src, replace("П", "Процедура П()\n\tx = 2;\nКонецПроцедуры"));
        assertEquals("Перем В; Процедура П()\n\tx = 2;\nКонецПроцедуры\n", result);
    }

    @Test
    public void codeAfterEndKeyword_keptOutside() throws Exception {
        String src = "Процедура П()\nКонецПроцедуры // хвост\n";
        String result = ModuleEdit.apply(src, replace("П", "Процедура П()\n\tx = 1;\nКонецПроцедуры"));
        assertEquals("Процедура П()\n\tx = 1;\nКонецПроцедуры // хвост\n", result);
    }

    @Test
    public void insert_exactlyOneBlankLine() throws Exception {
        String neo = "Процедура Н()\nКонецПроцедуры";
        String after = ModuleEdit.apply(TWO, new EditSpec(Mode.INSERT_AFTER, "А", neo, null, false));
        assertEquals("Процедура А()\n\tА1 = 1;\nКонецПроцедуры\n\n" + neo + "\n\nФункция Б()\n\tВозврат 2;\nКонецФункции\n",
            after);
        // Нет пустой строки между методами и две пустые строки: всегда ровно одна с каждой стороны.
        String tight = "Процедура А()\nКонецПроцедуры\nПроцедура Б()\nКонецПроцедуры\n";
        assertEquals("Процедура А()\nКонецПроцедуры\n\n" + neo + "\n\nПроцедура Б()\nКонецПроцедуры\n",
            ModuleEdit.apply(tight, new EditSpec(Mode.INSERT_AFTER, "А", neo, null, false)));
        String loose = "Процедура А()\nКонецПроцедуры\n\n\n\nПроцедура Б()\nКонецПроцедуры\n";
        assertEquals("Процедура А()\nКонецПроцедуры\n\n" + neo + "\n\nПроцедура Б()\nКонецПроцедуры\n",
            ModuleEdit.apply(loose, new EditSpec(Mode.INSERT_AFTER, "А", neo, null, false)));
        String before = ModuleEdit.apply("// Док\nПроцедура Б()\nКонецПроцедуры\n",
            new EditSpec(Mode.INSERT_BEFORE, "Б", neo + "\n", null, false));
        assertEquals(neo + "\n\n// Док\nПроцедура Б()\nКонецПроцедуры\n", before);
        String mid = ModuleEdit.apply(TWO, new EditSpec(Mode.INSERT_BEFORE, "Б", neo, null, false));
        assertEquals("Процедура А()\n\tА1 = 1;\nКонецПроцедуры\n\n" + neo + "\n\nФункция Б()\n\tВозврат 2;\nКонецФункции\n",
            mid);
    }

    @Test
    public void insertAfterLastMethod_keepsFinalNewlineState() throws Exception {
        String neo = "Процедура Н()\nКонецПроцедуры";
        String withNl = ModuleEdit.apply("Процедура А()\nКонецПроцедуры\n",
            new EditSpec(Mode.INSERT_AFTER, "А", neo, null, false));
        assertEquals("Процедура А()\nКонецПроцедуры\n\n" + neo + "\n", withNl);
        String withoutNl = ModuleEdit.apply("Процедура А()\nКонецПроцедуры",
            new EditSpec(Mode.INSERT_AFTER, "А", neo, null, false));
        assertEquals("Процедура А()\nКонецПроцедуры\n\n" + neo, withoutNl);
    }

    @Test
    public void repeatInsert_noDuplicate() throws Exception {
        String neo = "Процедура Н()\nКонецПроцедуры";
        for (Mode mode : new Mode[] {Mode.INSERT_AFTER, Mode.INSERT_BEFORE}) {
            EditSpec spec = new EditSpec(mode, "А", neo, null, false);
            String once = ModuleEdit.apply(TWO, spec);
            assertEquals(mode.name(), once, ModuleEdit.apply(once, spec));
        }
        EditSpec app = new EditSpec(Mode.APPEND, null, neo, null, false);
        String once = ModuleEdit.apply(TWO, app);
        assertEquals(once, ModuleEdit.apply(once, app));
    }

    @Test
    public void append_addsAfterBlankLine() throws Exception {
        String result = ModuleEdit.apply(TWO, new EditSpec(Mode.APPEND, null, "Процедура Н()\nКонецПроцедуры\n", null, false));
        assertEquals(TWO + "\nПроцедура Н()\nКонецПроцедуры\n", result);
    }

    @Test
    public void crlfSource_insertedTextIsCrlf() throws Exception {
        String src = "Процедура А()\r\nКонецПроцедуры\r\n";
        String result = ModuleEdit.apply(src, new EditSpec(Mode.APPEND, null, "Процедура Н()\nКонецПроцедуры", null, false));
        assertEquals(src + "\r\nПроцедура Н()\r\nКонецПроцедуры\r\n", result);
        assertFalse(result.replace("\r\n", "").contains("\n"));
    }

    @Test
    public void untouchedPartKeepsItsBytes_mixedEndings() throws Exception {
        String src = "Процедура А()\r\n\tx = 1;\nКонецПроцедуры\r\n\r\nПроцедура Б()\r\nКонецПроцедуры\r\n";
        String result = ModuleEdit.apply(src, replace("Б", "Процедура Б()\n\ty = 1;\nКонецПроцедуры"));
        assertTrue(result.startsWith("Процедура А()\r\n\tx = 1;\nКонецПроцедуры\r\n\r\n"));
    }

    @Test
    public void normalize_replacesTypographyOutsideLiterals() {
        String src = "Сообщить(“привет”); Х = 1 — 2;\n";
        ModuleEdit.Normalized n = ModuleEdit.normalize(src);
        assertEquals("Сообщить(\"привет\"); Х = 1 - 2;\n", n.text());
        assertEquals(3, n.notes().size());
    }

    @Test
    public void normalize_skipsStringLiterals() {
        String src = "// Тире — и   в комментарии\nТ = \"а б — в​\";\nСообщить(Т);\n";
        ModuleEdit.Normalized n = ModuleEdit.normalize(src);
        assertEquals(src, n.text());
        assertTrue(n.notes().isEmpty());
    }

    @Test
    public void normalize_multiLineLiteralIsSkipped() {
        String src = "Т = \"первая —\n\t|вторая строка\";\n";
        assertEquals(src, ModuleEdit.normalize(src).text());
    }

    @Test
    public void invalidCharacters_reported() {
        List<String> bad = ModuleEdit.invalidCharacters("a\u0000b\nc�d\te\r\n");
        assertEquals(List.of("1:2 U+0000", "2:2 U+FFFD"), bad);
        assertTrue(ModuleEdit.invalidCharacters("ok\t\r\n").isEmpty());
    }

    @Test
    public void methodNames_ignoreCommentsAndLiterals() {
        assertEquals(List.of("А", "Б"), ModuleEdit.methodNames(TWO + "// Процедура В()\n"));
    }

    // ------------------------------------------------------------------ раунд 1 ревью

    /** C2: голая замена (вывод get_method без аннотации) не стирает директиву компиляции и комментарий. */
    @Test
    public void replaceMethod_withoutAnnotation_keepsDirective() throws Exception {
        for (String directive : new String[] {"&НаСервере", "&Вместо(\"X\")", "&ИзменениеИКонтроль(\"X\")"}) {
            String src = "// Док\n" + directive + "\nПроцедура П()\n\tx = 1;\nКонецПроцедуры\n";
            String result = ModuleEdit.apply(src, replace("П", "Процедура П()\n\tx = 2;\nКонецПроцедуры"));
            assertEquals(directive, "// Док\n" + directive + "\nПроцедура П()\n\tx = 2;\nКонецПроцедуры\n", result);
        }
    }

    @Test
    public void replaceMethod_ownAnnotation_replacesOldOne_keepsComment() throws Exception {
        String src = "// Док\n&НаСервере\nПроцедура П()\nКонецПроцедуры\n";
        String result = ModuleEdit.apply(src, replace("П", "&НаКлиенте\nПроцедура П()\nКонецПроцедуры"));
        assertEquals("// Док\n&НаКлиенте\nПроцедура П()\nКонецПроцедуры\n", result);
    }

    @Test
    public void annotationOnHeaderLine_boundsAreCorrect() throws Exception {
        String src = "// Док\n&НаКлиенте Процедура А()\n\tx = 1;\nКонецПроцедуры\n";
        String bare = ModuleEdit.apply(src, replace("А", "Процедура А()\n\tx = 2;\nКонецПроцедуры"));
        assertEquals("// Док\n&НаКлиенте Процедура А()\n\tx = 2;\nКонецПроцедуры\n", bare);
        String withOwn = ModuleEdit.apply(src, replace("А", "&НаСервере\nПроцедура А()\nКонецПроцедуры"));
        assertEquals("// Док\n&НаСервере\nПроцедура А()\nКонецПроцедуры\n", withOwn);
    }

    @Test
    public void idempotence_needsLineBoundary() throws Exception {
        String src = "// Раздел 2\nПроцедура Б()\nКонецПроцедуры\n";
        // «// Раздел» - не тот же блок, что «// Раздел 2»: вставка обязана состояться.
        String after = ModuleEdit.apply(src, new EditSpec(Mode.INSERT_BEFORE, "Б", "// Раздел", null, false));
        assertEquals("// Раздел\n\n// Раздел 2\nПроцедура Б()\nКонецПроцедуры\n", after);
        String inserted = ModuleEdit.apply("Процедура А()\nКонецПроцедуры\n\n// Раздел 2\nПроцедура Б()\nКонецПроцедуры\n",
            new EditSpec(Mode.INSERT_AFTER, "А", "// Раздел", null, false));
        assertTrue(inserted, inserted.contains("// Раздел\n\n// Раздел 2"));
        String appended = ModuleEdit.apply("x = 1; // Раздел\n", new EditSpec(Mode.APPEND, null, "// Раздел", null, false));
        assertEquals("x = 1; // Раздел\n\n// Раздел\n", appended);
    }

    @Test
    public void searchReplace_emptyRegexMatch_refused() {
        refused("а = 1;\n", new EditSpec(Mode.SEARCH_REPLACE, null, "x", "z*", true), "empty");
    }

    @Test
    public void searchReplace_regexReplacementIsLiteral() throws Exception {
        String result = ModuleEdit.apply("а = 1;\n", new EditSpec(Mode.SEARCH_REPLACE, null, "$1", "(\\d)", true));
        assertEquals("а = $1;\n", result);
    }

    @Test
    public void modeParse() throws Exception {
        assertEquals(Mode.FULL, Mode.parse(null));
        assertEquals(Mode.REPLACE_METHOD, Mode.parse("replace_method"));
        assertEquals(Mode.REPLACE_METHOD, Mode.parse("replaceMethod"));
        assertEquals(Mode.SEARCH_REPLACE, Mode.parse("search-replace"));
        try {
            Mode.parse("nope");
            fail();
        } catch (ToolException e) { /* ok */ }
    }

    @Test
    public void diff_showsOnlyChangedLines() {
        String d = ModuleEdit.diff("a\nb\nc\nd\ne\nf\ng\nh\n", "a\nb\nc\nd\nE\nf\ng\nh\n");
        assertTrue(d, d.contains("-e\n"));
        assertTrue(d, d.contains("+E\n"));
        assertEquals("", ModuleEdit.diff("x", "x"));
    }
}
