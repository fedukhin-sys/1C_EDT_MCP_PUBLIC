package ru.fedukhin.edt.mcp.tests.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Path;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader.MethodInfo;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslParseException;

public class BslAstReaderTest {

    private static IFile mockFile(String fullPath, String content) throws Exception {
        IFile f = mock(IFile.class);
        when(f.getFullPath()).thenReturn(new Path(fullPath));
        when(f.getName()).thenReturn(fullPath.substring(fullPath.lastIndexOf('/') + 1));
        when(f.getCharset()).thenReturn("UTF-8");
        when(f.getContents()).thenReturn(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        return f;
    }

    @Test
    public void listMethods_findsProcedureAndFunction() throws Exception {
        String content = "Процедура ИмяПроц() Экспорт\n  Сообщить(1);\nКонецПроцедуры\n"
                       + "\nФункция MyFunc(a, b)\n  Возврат a + b;\nКонецФункции\n";
        IFile file = mockFile("/P/src/CommonModules/Foo/Module.bsl", content);

        BslAstReader reader = new BslAstReader();
        List<MethodInfo> methods = reader.listMethods(file);

        assertEquals(2, methods.size());
        assertEquals("ИмяПроц", methods.get(0).name());
        assertEquals("procedure", methods.get(0).kind());
        assertTrue(methods.get(0).export());
        assertEquals(1, methods.get(0).lineStart());
        assertEquals("MyFunc", methods.get(1).name());
        assertEquals("function", methods.get(1).kind());
        assertFalse(methods.get(1).export());
    }

    /**
     * Буква Ё/ё лежит вне диапазона [А-Яа-я] в Unicode, поэтому методы с ней просто не
     * находились: ни list_module_methods, ни get_method их не видели.
     */
    @Test
    public void listMethods_findsNamesWithYo() throws Exception {
        String content = "Процедура ПриёмТовара() Экспорт\nКонецПроцедуры\n"
                       + "Функция УчётЗатрат(п)\n  Возврат п;\nКонецФункции\n";
        IFile file = mockFile("/P/src/M.bsl", content);

        List<MethodInfo> methods = new BslAstReader().listMethods(file);

        assertEquals(2, methods.size());
        assertEquals("ПриёмТовара", methods.get(0).name());
        assertTrue(methods.get(0).export());
        assertEquals("УчётЗатрат", methods.get(1).name());
    }

    /**
     * Флаг export определялся по {@code \)\s*(Экспорт|Export)?}: {@code \s} проглатывает перевод
     * строки, поэтому слово «Экспортировать» в начале следующей строки помечало метод экспортным.
     */
    @Test
    public void listMethods_wordStartingWithExport_onNextLine_isNotExport() throws Exception {
        String content = "Процедура Обычная()\n  ЭкспортироватьДанные();\nКонецПроцедуры\n";
        IFile file = mockFile("/P/src/M.bsl", content);

        List<MethodInfo> methods = new BslAstReader().listMethods(file);

        assertEquals(1, methods.size());
        assertFalse("метод не экспортный — «ЭкспортироватьДанные()» это вызов в теле",
            methods.get(0).export());
    }

    @Test
    public void listMethods_findsEnglishKeywords() throws Exception {
        String content = "Procedure Foo() Export\nEndProcedure\n"
                       + "Function Bar()\nEndFunction\n";
        IFile file = mockFile("/P/src/M.bsl", content);

        List<MethodInfo> methods = new BslAstReader().listMethods(file);
        assertEquals(2, methods.size());
        assertEquals("procedure", methods.get(0).kind());
        assertTrue(methods.get(0).export());
        assertEquals("function", methods.get(1).kind());
    }

    @Test
    public void listMethods_emptyFileReturnsEmpty() throws Exception {
        IFile file = mockFile("/P/src/M.bsl", "");
        assertTrue(new BslAstReader().listMethods(file).isEmpty());
    }

    @Test
    public void listMethods_unterminatedProcedureThrows() throws Exception {
        IFile file = mockFile("/P/src/M.bsl", "Процедура Hangs()\n  Сообщить(1);\n");
        try {
            new BslAstReader().listMethods(file);
            fail("expected BslParseException");
        } catch (BslParseException e) {
            assertTrue(e.getMessage().contains("unterminated"));
        }
    }

    @Test
    public void findMethod_returnsMatchedByName() throws Exception {
        String content = "Процедура Foo()\nКонецПроцедуры\n";
        IFile file = mockFile("/P/src/M.bsl", content);

        BslAstReader reader = new BslAstReader();
        Optional<MethodInfo> found = reader.findMethod(file, "Foo");
        assertTrue(found.isPresent());
        Optional<MethodInfo> missing = reader.findMethod(file, "Bar");
        assertFalse(missing.isPresent());
    }

    @Test
    public void getModuleType_recognisesCommonFormAndCommand() throws Exception {
        var reader = new BslAstReader();
        assertEquals("FORM_MODULE", reader.getModuleType(mockFile("/P/src/CommonForms/F/Module.bsl", "")));
        assertEquals("COMMAND_MODULE", reader.getModuleType(mockFile("/P/src/CommonCommands/C/CommandModule.bsl", "")));
    }

    @Test
    public void getModuleType_recognisesCommonModule() throws Exception {
        IFile file = mockFile("/P/src/CommonModules/Foo/Module.bsl", "");
        assertEquals("COMMON_MODULE", new BslAstReader().getModuleType(file));
    }

    @Test
    public void getModuleType_recognisesFormModule() throws Exception {
        IFile file = mockFile("/P/src/Catalogs/Foo/Forms/ItemForm/Module.bsl", "");
        assertEquals("FORM_MODULE", new BslAstReader().getModuleType(file));
    }

    @Test
    public void getModuleType_recognisesObjectModule() throws Exception {
        IFile file = mockFile("/P/src/Catalogs/Foo/ObjectModule.bsl", "");
        assertEquals("OBJECT_MODULE", new BslAstReader().getModuleType(file));
    }

    @Test
    public void getModuleType_recognisesManagerModule() throws Exception {
        IFile file = mockFile("/P/src/Documents/Bar/ManagerModule.bsl", "");
        assertEquals("MANAGER_MODULE", new BslAstReader().getModuleType(file));
    }

    @Test
    public void getModuleType_recognisesOrdinaryAppModule() throws Exception {
        IFile file = mockFile("/P/src/OrdinaryApplicationModule.bsl", "");
        assertEquals("ORDINARY_APP_MODULE", new BslAstReader().getModuleType(file));
    }

    @Test
    public void getModuleType_unknownPathReturnsUnknown() throws Exception {
        IFile file = mockFile("/P/somewhere/Custom.bsl", "");
        assertEquals("UNKNOWN", new BslAstReader().getModuleType(file));
    }

    @Test
    public void syntaxErrors_rejectsBalancedMethodWithMissingExpression() throws Exception {
        var reader = new BslAstReader();
        org.junit.Assert.assertFalse(reader.syntaxErrors("Процедура Тест()\nА = ;\nКонецПроцедуры").isEmpty());
        assertTrue(reader.syntaxErrors("Процедура Тест()\nА = 1;\nКонецПроцедуры").isEmpty());
    }

    @Test
    public void validate_balancedContent_returnsNoErrors() {
        String content = "Процедура Foo()\nКонецПроцедуры\n";
        assertTrue(new BslAstReader().validate(content, null).isEmpty());
    }

    @Test
    public void validate_unterminatedProcedure_returnsError() {
        String content = "Процедура Foo()\n";
        List<String> errs = new BslAstReader().validate(content, null);
        assertEquals(1, errs.size());
        assertTrue(errs.get(0).contains("unterminated"));
    }

    @Test
    public void asyncProcedure_isRecognized() throws Exception {
        String content = "&НаКлиенте\nАсинх Процедура Загрузить() Экспорт\nКонецПроцедуры\n"
                       + "Async Function Get()\nEndFunction\n";
        List<MethodInfo> methods = new BslAstReader().listMethods(mockFile("/P/src/M.bsl", content));
        assertEquals(2, methods.size());
        assertEquals("Загрузить", methods.get(0).name());
        assertEquals("procedure", methods.get(0).kind());
        assertTrue(methods.get(0).export());
        assertEquals("Get", methods.get(1).name());
        assertEquals("function", methods.get(1).kind());
        assertTrue(new BslAstReader().validate(content, null).isEmpty());
    }

    @Test
    public void lowercaseCyrillicKeywords_areRecognized() throws Exception {
        String content = "процедура Первая() экспорт\nконецпроцедуры\n"
                       + "ФУНКЦИЯ Вторая()\nКОНЕЦФУНКЦИИ\n";
        List<MethodInfo> methods = new BslAstReader().listMethods(mockFile("/P/src/M.bsl", content));
        assertEquals(2, methods.size());
        assertEquals("Первая", methods.get(0).name());
        assertTrue(methods.get(0).export());
        assertEquals("function", methods.get(1).kind());
    }

    @Test
    public void endKeywordWithSuffix_isNotAnEnd() {
        String content = "Процедура Х()\nКонецПроцедурыХ\n";
        List<String> errs = new BslAstReader().validate(content, null);
        assertEquals("КонецПроцедурыХ — не конец метода", 1, errs.size());
        assertTrue(errs.get(0).contains("unterminated"));
    }

    @Test
    public void moduleOfCommentsWithWordProcedure_isValid() {
        String content = "// Здесь будет Процедура позже\n// и Функция тоже\nПерем А;\nА = \"Процедура\";\n";
        assertTrue(new BslAstReader().validate(content, null).isEmpty());
    }

    @Test
    public void emptyModule_isValid() {
        assertTrue(new BslAstReader().validate("", null).isEmpty());
        assertTrue(new BslAstReader().validate("\n\n", null).isEmpty());
    }

    @Test
    public void methodInsideString_isNotRecognized() throws Exception {
        String content = "Процедура Реальная()\n  Т = \"\n|Процедура Ложная()\n|КонецПроцедуры\";\nКонецПроцедуры\n";
        List<MethodInfo> methods = new BslAstReader().listMethods(mockFile("/P/src/M.bsl", content));
        assertEquals(1, methods.size());
        assertEquals("Реальная", methods.get(0).name());
    }

    @Test
    public void methodInfo_kindIsLowerCase() {
        MethodInfo proc = new MethodInfo("X", "procedure", false, 1, 2, 0, 10);
        MethodInfo func = new MethodInfo("Y", "function", true, 3, 4, 20, 30);
        assertEquals("procedure", proc.kind());
        assertEquals("function", func.kind());
    }

    @Test
    public void upperCaseCyrillicKeyword_found() throws Exception {
        List<MethodInfo> methods = new BslAstReader().listMethods(
            mockFile("/P/src/M.bsl", "ПРОЦЕДУРА Х()\nКОНЕЦПРОЦЕДУРЫ\n"));
        assertEquals(1, methods.size());
        assertEquals("Х", methods.get(0).name());
    }

    @Test
    public void lowerCaseCyrillicKeyword_found() throws Exception {
        List<MethodInfo> methods = new BslAstReader().listMethods(
            mockFile("/P/src/M.bsl", "процедура Х()\nконецпроцедуры\n"));
        assertEquals(1, methods.size());
        assertEquals("Х", methods.get(0).name());
    }

    @Test
    public void endKeywordIsWholeWord() {
        assertEquals("КонецПроцедурыХ — не конец", 1,
            new BslAstReader().validate("Процедура Х()\nКонецПроцедурыХ\n", null).size());
        assertTrue(new BslAstReader().validate("Процедура Х()\nКонецПроцедуры\n", null).isEmpty());
    }

    @Test
    public void exportOnSameLineOnly() throws Exception {
        List<MethodInfo> methods = new BslAstReader().listMethods(mockFile("/P/src/M.bsl",
            "Процедура А()\nЭкспорт\nКонецПроцедуры\nПроцедура Б() Экспорт\nКонецПроцедуры\n"));
        assertEquals(2, methods.size());
        assertFalse(methods.get(0).export());
        assertTrue(methods.get(1).export());
    }
    @org.junit.Test public void staticQueryAliasReportsTheOriginalModulePosition() throws Exception {
        var reader = new BslAstReader();
        var findings = new java.util.ArrayList<java.util.Map<String, Object>>();
        var lines = java.util.List.of("Процедура Тест()", "    Т = \"ВЫБРАТЬ \"\"КАК ГДЕ\"\" КАК Значение,",
            "       |   ИСТИНА КАК Есть\";", "    С = \"Текст КАК Где\";", "    Т = \"ВЫБРАТЬ 1 КАК И\" + \"мя\";", "КонецПроцедуры");
        assertTrue(reader.inspectModule(String.join("\r\n", lines), "src/CommonModules/Тест/Module.bsl", findings).isEmpty());
        org.junit.Assert.assertEquals(1, findings.size());
        var finding = findings.get(0);
        org.junit.Assert.assertEquals("queryAliasKeyword", finding.get("rule"));
        org.junit.Assert.assertEquals(3, finding.get("line"));
        org.junit.Assert.assertEquals(lines.get(2).indexOf("Есть") + 1, finding.get("col"));
    }

    @org.junit.Test public void emptyTopLevelStatementDependsOnTheModuleKind() throws Exception {
        var reader = new BslAstReader();
        var findings = new java.util.ArrayList<java.util.Map<String, Object>>();
        String src = "Процедура Тест()\nКонецПроцедуры;\n";
        assertTrue(reader.inspectModule(src, "src/Configuration/ManagedApplicationModule.bsl", findings).isEmpty());
        assertTrue(findings.isEmpty());
        assertTrue(reader.inspectModule(src, "src/Configuration/SessionModule.bsl", findings).isEmpty());
        org.junit.Assert.assertEquals(1, findings.size());
        org.junit.Assert.assertEquals("emptySessionStatement", findings.get(0).get("rule"));
        org.junit.Assert.assertEquals(2, findings.get(0).get("line"));
        org.junit.Assert.assertEquals("КонецПроцедуры;".length(), findings.get(0).get("col"));
    }

    @org.junit.Test public void globalContextAssignmentRespectsDeclarationsAndFormAttributes() throws Exception {
        var reader = new BslAstReader();
        var findings = new java.util.ArrayList<java.util.Map<String, Object>>();
        String text = "Процедура Тест(Метаданные)\nПерем Документы;\nМетаданные = 1;\nДокументы = 2;\nСправочники = 3;\nКонецПроцедуры";
        String common = "src/CommonModules/Тест/Module.bsl";
        assertTrue(reader.inspectModule(text, common, findings).isEmpty());
        org.junit.Assert.assertEquals(1, findings.size());
        org.junit.Assert.assertEquals("globalContextAssignment", findings.get(0).get("rule"));
        org.junit.Assert.assertEquals(5, findings.get(0).get("line"));
        findings.clear();
        assertTrue(reader.inspectModule(text, "src/CommonForms/Тест/Module.bsl", findings).isEmpty());
        assertTrue(findings.isEmpty());
    }

}
