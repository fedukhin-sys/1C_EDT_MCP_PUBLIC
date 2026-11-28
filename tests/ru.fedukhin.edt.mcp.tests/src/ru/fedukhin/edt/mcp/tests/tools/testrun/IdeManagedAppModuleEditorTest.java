package ru.fedukhin.edt.mcp.tests.tools.testrun;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.testrun.internal.BslRunnerTemplates;
import ru.fedukhin.edt.mcp.tools.testrun.internal.IdeManagedAppModuleEditor;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunnerInstaller;

/**
 * Unit-тесты для {@link IdeManagedAppModuleEditor}.
 * Используют реальное файловое I/O в temp-директории; IProject имитируется через Mockito.
 */
public class IdeManagedAppModuleEditorTest {

    private Path tempProjectRoot;
    private IProject project;
    private IdeManagedAppModuleEditor editor;

    @Before
    public void setUp() throws Exception {
        tempProjectRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "edt-mcp-editor-test-" + UUID.randomUUID());
        Files.createDirectories(tempProjectRoot);

        IPath ipath = mock(IPath.class);
        when(ipath.toOSString()).thenReturn(tempProjectRoot.toString());

        project = mock(IProject.class);
        when(project.getLocation()).thenReturn(ipath);

        editor = new IdeManagedAppModuleEditor();
    }

    @After
    public void tearDown() throws Exception {
        if (tempProjectRoot != null && Files.exists(tempProjectRoot)) {
            Files.walk(tempProjectRoot)
                    .sorted((a, b) -> b.toString().length() - a.toString().length())
                    .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} });
        }
    }

    @Test
    public void hasMarker_fileMissing_returnsFalse() {
        assertFalse("no file → hasMarker returns false", editor.hasMarker(project));
    }

    /** D5: файла до установки не было: снятие возвращает проект к исходному, пустого файла нет. */
    @Test
    public void removeMarkerBlock_fileCreatedByInstall_deleted() throws Exception {
        editor.appendExtensionHandler(project);
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        assertTrue(Files.exists(file));

        editor.removeMarkerBlock(project);

        assertFalse("файл, созданный установкой, удалён", Files.exists(file));
        assertFalse(editor.hasMarker(project));
    }

    /** D5: EDT поставила признак модуля при установке: файла нет, строка снимается, остальное как было. */
    @Test
    public void dropModuleMark_moduleGone_removesOnlyThatLine() throws Exception {
        Path mdo = tempProjectRoot.resolve("src/Configuration/Configuration.mdo");
        Files.createDirectories(mdo.getParent());
        String before = "<extension>\n    <defaultRunMode>Checked</defaultRunMode>\n";
        String after = "    <defaultLanguage>Checked</defaultLanguage>\n</extension>\n";
        Files.writeString(mdo, before + "    <managedApplicationModule>Extended</managedApplicationModule>\n" + after, StandardCharsets.UTF_8);

        editor.dropModuleMarkIfModuleGone(project);

        assertEquals(before + after, Files.readString(mdo, StandardCharsets.UTF_8));
    }

    /** Модуль на месте (свой текст остался): признак законный. */
    @Test
    public void dropModuleMark_moduleExists_kept() throws Exception {
        Path mdo = tempProjectRoot.resolve("src/Configuration/Configuration.mdo");
        Files.createDirectories(mdo.getParent());
        Files.writeString(tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl"), "Перем Моя;\n", StandardCharsets.UTF_8);
        String text = "<extension>\n  <managedApplicationModule>Extended</managedApplicationModule>\n</extension>\n";
        Files.writeString(mdo, text, StandardCharsets.UTF_8);

        editor.dropModuleMarkIfModuleGone(project);

        assertEquals(text, Files.readString(mdo, StandardCharsets.UTF_8));
    }

    /** Свой текст, дописанный после установки: файл не удаляется. */
    @Test
    public void removeMarkerBlock_fileCreatedByInstallThenEdited_kept() throws Exception {
        editor.appendExtensionHandler(project);
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        Files.writeString(file, Files.readString(file, StandardCharsets.UTF_8) + "Перем Моя;\r\n", StandardCharsets.UTF_8);

        editor.removeMarkerBlock(project);

        assertEquals("Перем Моя;\r\n", Files.readString(file, StandardCharsets.UTF_8));
    }

    /** Пустой файл был до установки: он остаётся. */
    @Test
    public void removeMarkerBlock_emptyFileExistedBefore_kept() throws Exception {
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "", StandardCharsets.UTF_8);
        editor.appendExtensionHandler(project);

        editor.removeMarkerBlock(project);

        assertTrue(Files.exists(file));
        assertEquals("", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    public void appendConfigurationHandler_createsFile_withMarkerBlock() throws Exception {
        editor.appendConfigurationHandler(project);

        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        assertTrue("file must be created", Files.exists(file));
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue("must contain MARKER_BEGIN", text.contains(TestRunnerInstaller.MARKER_BEGIN));
        assertTrue("must contain MARKER_END",   text.contains(TestRunnerInstaller.MARKER_END));
        assertTrue("must contain handler procedure name",
                text.contains("Процедура ПриНачалеРаботыСистемы()"));
        assertTrue("must call client module",
                text.contains("EDT_MCP_TestRunner_Клиент"));
        assertTrue("hasMarker should now return true", editor.hasMarker(project));
    }

    @Test
    public void appendExtensionHandler_usesAfterAnnotation() throws Exception {
        editor.appendExtensionHandler(project);

        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue("extension handler must use &После annotation",
                text.contains("&После(\"ПриНачалеРаботыСистемы\")"));
    }

    @Test
    public void append_isIdempotent_secondCallNoOp() throws Exception {
        editor.appendConfigurationHandler(project);
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        long sizeAfter1 = Files.size(file);

        editor.appendConfigurationHandler(project);
        assertEquals("second append must be a no-op", sizeAfter1, Files.size(file));
    }

    @Test
    public void removeMarkerBlock_removesOurInsertion_keepsExistingContent() throws Exception {
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        Files.createDirectories(file.getParent());
        String preExistingUserCode =
                "Процедура ПриНачалеРаботыСистемы()\r\n\t// user code\r\nКонецПроцедуры\r\n";
        Files.writeString(file, preExistingUserCode, StandardCharsets.UTF_8);

        editor.appendConfigurationHandler(project);
        editor.removeMarkerBlock(project);

        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue("user code must be preserved", text.contains("// user code"));
        assertFalse("marker block must be removed", text.contains(TestRunnerInstaller.MARKER_BEGIN));
    }

    @Test
    public void removeMarkerBlock_notInstalled_noOp() throws Exception {
        // нет файла → silent no-op
        editor.removeMarkerBlock(project);

        // файл без наших маркеров → тоже no-op
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "// user only\r\n", StandardCharsets.UTF_8);
        editor.removeMarkerBlock(project);
        assertEquals("// user only\r\n", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    public void handlerBody_configurationMatchesTemplates() throws Exception {
        // Проверяем, что тело обработчика совпадает с BslRunnerTemplates
        editor.appendConfigurationHandler(project);
        Path file = tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
        String text = Files.readString(file, StandardCharsets.UTF_8);
        String expected = BslRunnerTemplates.handlerProcedureForConfiguration(
                TestRunnerInstaller.clientModule(project.getName()));
        assertTrue("handler body from templates must appear in file", text.contains(expected));
    }

    // ---- T17 (chk.F1): готовый ПриНачалеРаботыСистемы не дублируется ----

    private Path moduleFile() {
        return tempProjectRoot.resolve("src/Configuration/ManagedApplicationModule.bsl");
    }

    private void writeModule(String text) throws Exception {
        Files.createDirectories(moduleFile().getParent());
        Files.write(moduleFile(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) n++;
        return n;
    }

    @Test
    public void existingOnStart_blockInserted_noDuplicate() throws Exception {
        writeModule("#Область ОбработчикиСобытий\r\n"
                + "Процедура ПриНачалеРаботыСистемы()\r\n"
                + "\tСтандартныеПодсистемыКлиент.ПриНачалеРаботыСистемы();\r\n"
                + "КонецПроцедуры\r\n"
                + "#КонецОбласти\r\n");

        editor.appendConfigurationHandler(project);

        String text = Files.readString(moduleFile(), StandardCharsets.UTF_8);
        assertEquals("определение обработчика одно", 1, count(text, "Процедура ПриНачалеРаботыСистемы("));
        assertEquals(1, count(text, "ВыполнитьЕсли7bПараметр();"));
        int header = text.indexOf("Процедура ПриНачалеРаботыСистемы()");
        int begin = text.indexOf(TestRunnerInstaller.MARKER_BEGIN);
        int end = text.indexOf(TestRunnerInstaller.MARKER_END);
        int original = text.indexOf("СтандартныеПодсистемыКлиент");
        assertTrue("блок первой строкой тела: " + text, header < begin && begin < end && end < original);
        assertTrue(text.contains("EDT_MCP_TestRunner_Клиент.ВыполнитьЕсли7bПараметр();"));
        assertTrue("hasMarker", editor.hasMarker(project));
    }

    @Test
    public void existingOnStart_english_blockInserted() throws Exception {
        writeModule("Procedure OnStart()\r\n\tDoIt();\r\nEndProcedure\r\n");

        editor.appendConfigurationHandler(project);

        String text = Files.readString(moduleFile(), StandardCharsets.UTF_8);
        assertEquals(1, count(text, "Procedure OnStart("));
        assertEquals("своей процедуры не добавлено", 0, count(text, "Процедура ПриНачалеРаботыСистемы("));
        assertTrue(text.indexOf(TestRunnerInstaller.MARKER_END) < text.indexOf("DoIt();"));
    }

    @Test
    public void withPerem_insertedAfterDeclarations() throws Exception {
        writeModule("Процедура ПриНачалеРаботыСистемы() Экспорт\r\n"
                + "\t// пояснение\r\n"
                + "\tПерем А, Б;\r\n"
                + "\tПерем В;\r\n"
                + "\tХ = 1;\r\n"
                + "КонецПроцедуры\r\n");

        editor.appendConfigurationHandler(project);

        String text = Files.readString(moduleFile(), StandardCharsets.UTF_8);
        int lastPerem = text.indexOf("Перем В;");
        int begin = text.indexOf(TestRunnerInstaller.MARKER_BEGIN);
        int x = text.indexOf("Х = 1;");
        assertTrue("блок после Перем и до первого оператора: " + text, lastPerem < begin && begin < x);
        assertEquals(1, count(text, "Процедура ПриНачалеРаботыСистемы("));
    }

    @Test
    public void noOnStart_appendsAsBefore() throws Exception {
        String existing = "Процедура Другая()\r\nКонецПроцедуры\r\n";
        writeModule(existing);

        editor.appendConfigurationHandler(project);

        String text = Files.readString(moduleFile(), StandardCharsets.UTF_8);
        String expected = existing + TestRunnerInstaller.MARKER_BEGIN + "\r\n"
                + BslRunnerTemplates.handlerProcedureForConfiguration(
                        TestRunnerInstaller.clientModule(project.getName()))
                + TestRunnerInstaller.MARKER_END + "\r\n";
        assertEquals(expected, text);
    }

    @Test
    public void onStartOnlyInCommentOrString_notADefinition() throws Exception {
        String existing = "// Процедура ПриНачалеРаботыСистемы() была здесь\r\n"
                + "Процедура Другая()\r\n\tТекст = \"Процедура ПриНачалеРаботыСистемы()\";\r\nКонецПроцедуры\r\n";
        writeModule(existing);

        editor.appendConfigurationHandler(project);

        String text = Files.readString(moduleFile(), StandardCharsets.UTF_8);
        assertTrue("дописана своя процедура", text.contains(
                BslRunnerTemplates.handlerProcedureForConfiguration(
                        TestRunnerInstaller.clientModule(project.getName()))));
    }

    @Test
    public void twoOnStart_refused() throws Exception {
        String existing = "Процедура ПриНачалеРаботыСистемы()\r\nКонецПроцедуры\r\n"
                + "Процедура ПриНачалеРаботыСистемы()\r\nКонецПроцедуры\r\n";
        writeModule(existing);
        byte[] before = Files.readAllBytes(moduleFile());

        try {
            editor.appendConfigurationHandler(project);
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ПриНачалеРаботыСистемы"));
        }
        assertArrayEquals("файл не тронут", before, Files.readAllBytes(moduleFile()));
    }

    @Test
    public void roundTrip_restoresFileByteForByte() throws Exception {
        String bom = "﻿";
        String[] variants = {
            bom + "Процедура ПриНачалеРаботыСистемы()\r\n\tПерем А;\r\n\tХ = 1;\r\nКонецПроцедуры\r\n",
            bom + "Процедура ПриНачалеРаботыСистемы()\n\tХ = 1;\nКонецПроцедуры\n",
            "Процедура Другая()\r\nКонецПроцедуры\r\n",
            "Процедура Другая()\nКонецПроцедуры\n",
            // без завершающего перевода строки: ветка дописывания в конец
            "Процедура Другая()\r\nКонецПроцедуры",
            "Процедура Другая()\nКонецПроцедуры",
            bom + "Процедура Другая()\r\nКонецПроцедуры",
            bom + "Процедура Другая()\nКонецПроцедуры",
            // без завершающего перевода строки: вставка в готовую процедуру, prefix перед блоком
            "Процедура ПриНачалеРаботыСистемы()\r\n\tПерем А;",
            "Процедура ПриНачалеРаботыСистемы()\n\tПерем А;",
            bom + "Процедура ПриНачалеРаботыСистемы()\r\n\tПерем А;",
            bom + "Процедура ПриНачалеРаботыСистемы()\n\tПерем А;",
        };
        for (String original : variants) {
            writeModule(original);
            byte[] before = Files.readAllBytes(moduleFile());

            editor.appendConfigurationHandler(project);
            assertTrue(editor.hasMarker(project));
            editor.removeMarkerBlock(project);

            assertArrayEquals("после install/uninstall файл прежний: " + original,
                    before, Files.readAllBytes(moduleFile()));
        }
    }
}
