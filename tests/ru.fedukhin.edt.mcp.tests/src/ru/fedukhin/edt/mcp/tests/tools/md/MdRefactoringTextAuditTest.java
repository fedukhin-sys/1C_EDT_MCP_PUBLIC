package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringTextAudit;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringTextAudit.Match;

public class MdRefactoringTextAuditTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private Path project(String name) throws Exception {
        Path root = tmp.newFolder(name).toPath();
        Files.createDirectory(root.resolve("src"));
        return root;
    }

    @Test public void findsCyrillicIdentifierInCallerAndExtensionWithoutDisclosingSource() throws Exception {
        Path base = project("Base");
        Path ext = project("Ext");
        Files.writeString(base.resolve("src/Module.bsl"), "ХМодуль.Проба();\nмодуль.Проба(); Модуль.Проба();\nМодуль_два.Проба();");
        Files.writeString(ext.resolve("src/Form.form"), "<type>CommonModule.Модуль</type>");
        Files.write(base.resolve("src/job.bin"), new byte[] {-1});
        var result = MdRefactoringTextAudit.scan(Map.of("Ext", ext, "Base", base), "Модуль");
        assertTrue(result.complete());
        assertEquals(List.of(new Match("Base", "src/Module.bsl", 2), new Match("Ext", "src/Form.form", 1)), result.matches());
    }

    @Test public void distinguishesCallsAcrossLineBreaksFromCommentsAndStrings() throws Exception {
        Path base = project("Base");
        Files.writeString(base.resolve("src/M.bsl"), "// М.Проба()\r\nСообщить(\"М.Проба()\");\rМ\n .Проба ();\n");
        var result = MdRefactoringTextAudit.scan(Map.of("Base", base), "М");
        assertEquals(3, result.matches().size());
        assertEquals(List.of(new Match("Base", "src/M.bsl", 3)), result.qualifiedCalls());
    }

    @Test public void sameLinesWithDifferentCalledMethodInvalidatePreview() throws Exception {
        Path base = project("Base");
        Path file = base.resolve("src/M.bsl");
        Files.writeString(file, "М.Первый();");
        var before = MdRefactoringTextAudit.scan(Map.of("Base", base), "М");
        Files.writeString(file, "М.Второй();");
        var after = MdRefactoringTextAudit.scan(Map.of("Base", base), "М");
        assertEquals(before.qualifiedCalls(), after.qualifiedCalls());
        assertNotEquals(before.fingerprint(), after.fingerprint());
    }

    @Test public void targetSnapshotIncludesUnreferencedBinaryTemplatesAndNewFiles() throws Exception {
        Path root = project("Target").resolve("src");
        Path template = Files.createDirectory(root.resolve("Templates")).resolve("Template.bin");
        Files.write(template, new byte[] {3});
        var initial = ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.snapshot(root);
        Files.write(template, new byte[] {4});
        assertNotEquals(initial, ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.snapshot(root));
        Files.write(template, new byte[] {3});
        Files.createFile(root.resolve("Module.bsl"));
        assertNotEquals(initial, ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.snapshot(root));
    }

    @Test public void findsGlobalCallWithoutModuleNameAndScheduledJobBinding() throws Exception {
        Path base = project("Base");
        Files.writeString(base.resolve("src/M.bsl"), "// Сумма()\nОбъект.Сумма();\nВозврат СУММА();\n");
        Path job = Files.createDirectories(base.resolve("src/ScheduledJobs/J")).resolve("J.mdo");
        Files.writeString(job, "<ScheduledJob><methodName>CommonModule.Сервис.Запуск</methodName></ScheduledJob>");
        var result = MdRefactoringTextAudit.scan(Map.of("Base", base), "Сервис", java.util.Set.of("сумма"));
        assertTrue(result.complete());
        assertEquals(List.of(new Match("Base", "src/M.bsl", 3)), result.globalCalls());
        assertEquals(List.of("Base/src/ScheduledJobs/J/J.mdo"), result.scheduledJobs());
    }

    @Test public void distinguishesTypedReferencesFromSynonymsContainingSameFqn() throws Exception {
        Path base = project("Base");
        Path form = base.resolve("src/Form.form");
        var roots = Map.of("Base", base);
        Files.writeString(form, "<form><types>ExternalDataProcessor.Старая</types></form>");
        var result = MdRefactoringTextAudit.scan(roots, "Старая");
        assertEquals(List.of("Base/src/Form.form"), ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.staleReferences(result, roots, "ExternalDataProcessor.Старая"));
        Files.writeString(form, "<form><types>DataProcessorObject.Старая</types></form>");
        assertEquals(List.of("Base/src/Form.form"), ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.staleReferences(result, roots, "DataProcessor.Старая"));
        Files.writeString(form, "<form><synonym>ExternalDataProcessor.Старая</synonym></form>");
        assertTrue(ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.staleReferences(result, roots, "ExternalDataProcessor.Старая").isEmpty());
    }

    @Test public void invalidUtf8AndMissingSourceAreVisible() throws Exception {
        Path base = project("Base");
        Files.write(base.resolve("src/Module.bsl"), new byte[] {-1});
        var result = MdRefactoringTextAudit.scan(Map.of("Base", base, "Ext", tmp.newFolder("Ext").toPath()), "М");
        assertFalse(result.complete());
        assertEquals(2, result.limitations().size());
    }

    @Test public void hitLimitMarksResultIncompleteOnlyWhenAnotherMatchExists() throws Exception {
        Path base = project("Base");
        Path source = base.resolve("src/Module.bsl");
        Files.writeString(source, "М();\n".repeat(500));
        assertTrue(MdRefactoringTextAudit.scan(Map.of("Base", base), "М").complete());
        Files.writeString(source, "М();\n".repeat(501));
        var result = MdRefactoringTextAudit.scan(Map.of("Base", base), "М");
        assertFalse(result.complete());
        assertEquals(500, result.matches().size());
    }
}
