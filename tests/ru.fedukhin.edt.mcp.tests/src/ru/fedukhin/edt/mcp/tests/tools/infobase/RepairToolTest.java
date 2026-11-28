package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SnapshotFormat;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SnapshotRepairMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SnapshotFormatRepair;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SnapshotBackup;
import ru.fedukhin.edt.mcp.tools.md.internal.UnreferencedZeroModules;

public class RepairToolTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void referenceToOneObjectModuleDoesNotHideAnother() throws Exception {
        Path root = temp.newFolder("workspace").toPath();
        for (String object : java.util.List.of("A", "B")) {
            Path folder = Files.createDirectories(root.resolve("src/Catalogs").resolve(object));
            Files.writeString(folder.resolve(object + ".mdo"), "<Catalog/>");
            Files.createFile(folder.resolve("ObjectModule.bsl"));
        }
        Files.writeString(root.resolve("src/Configuration.mdo"), "<Config href='Catalogs/A/ObjectModule.bsl'/>");
        String a = "src/Catalogs/A/ObjectModule.bsl", b = "src/Catalogs/B/ObjectModule.bsl";
        assertEquals(java.util.List.of(b), UnreferencedZeroModules.find(root, java.util.List.of(a, b)));
    }

    @Test public void qualifiedModuleReferenceIncludesOwnerType() throws Exception {
        Path root = temp.newFolder("typed-objects").toPath();
        Path catalog = Files.createDirectories(root.resolve("src/Catalogs/X"));
        Path document = Files.createDirectories(root.resolve("src/Documents/X"));
        Files.writeString(catalog.resolve("X.mdo"), "<Catalog/>");
        Files.writeString(document.resolve("X.mdo"), "<Document ref='Catalog.X.ObjectModule'/>");
        Files.createFile(catalog.resolve("ObjectModule.bsl"));
        Files.createFile(document.resolve("ObjectModule.bsl"));
        String a = "src/Catalogs/X/ObjectModule.bsl", b = "src/Documents/X/ObjectModule.bsl";
        assertEquals(java.util.List.of(b), UnreferencedZeroModules.find(root, java.util.List.of(a, b)));
    }

    @Test public void nativeWriteCannotChangeSiblingExtensionSnapshot() throws Exception {
        Path root = temp.getRoot().toPath().resolve("ss").resolve(java.util.UUID.randomUUID().toString());
        Path a = Files.createDirectories(root.resolve("ext/A")).resolve("index.idx");
        Path b = Files.createDirectories(root.resolve("ext/B")).resolve("index.idx");
        Files.writeString(a, "A на диске");
        Files.writeString(b, "B на диске");
        assertThrows(IOException.class, () -> SnapshotBackup.run(root, saved -> {
            Files.writeString(a, "A после ремонта");
            Files.writeString(b, "B из памяти");
            SnapshotBackup.verifyOtherFiles(root, saved, root.relativize(a));
        }));
        assertEquals("A на диске", Files.readString(a));
        assertEquals("B на диске", Files.readString(b));
    }

    @Test public void fixOnlyOffersEmptyUnreferencedAddedModules() throws Exception {
        Path project = temp.newFolder("project").toPath();
        Path src = Files.createDirectories(project.resolve("src/Configuration"));
        String session = "src/Configuration/SessionModule.bsl";
        String managed = "src/Configuration/ManagedApplicationModule.bsl";
        Path owner = src.resolve("Configuration.mdo");
        Files.writeString(owner, "<Configuration><extension><managedApplicationModule>Extended</managedApplicationModule>"
            + "</extension></Configuration>");
        Files.createFile(project.resolve(session));
        Files.createFile(project.resolve(managed));
        var added = java.util.List.of(session, managed);
        assertEquals(java.util.List.of(session), UnreferencedZeroModules.find(project, added));
        Path other = Files.writeString(src.resolve("Other.mdo"), "<Other ref='../Configuration/SessionModule.bsl'/>");
        assertTrue(UnreferencedZeroModules.find(project, added).isEmpty());
        Files.writeString(other, "<Other/>");
        Files.writeString(project.resolve(session), "// правка");
        assertTrue(UnreferencedZeroModules.find(project, added).isEmpty());
        assertTrue(Files.exists(project.resolve(managed)));
    }

    private static final String XML = "\ufeff<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n"
        + "<!-- version='2.21' -->\r\n<ConfigDumpInfo xmlns='http://v8.1c.ru/8.3/xcf/dumpinfo'"
        + " note=\"version='2.21' >\" version = '2.21'>\r\n"
        + "<Metadata name='Проверка' version='2.21'/>\r\n</ConfigDumpInfo>\r\n";

    private Path snapshot() throws IOException {
        return Files.writeString(temp.getRoot().toPath().resolve("ConfigDumpInfo.xml"), XML);
    }

    @Test public void downgradeFormat_keepsBom() throws Exception {
        Path file = snapshot();
        var header = SnapshotFormat.inspect(file);
        assertEquals("2.21", header.version());
        assertTrue(header.requiresDowngrade("8.3.27.2214"));
        assertFalse(header.requiresDowngrade("8.5.1.1423"));
        assertArrayEquals(XML.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
        header.downgrade(file, "8.3.27.2214");
        assertArrayEquals(XML.replace("version = '2.21'", "version = '2.20'").getBytes(StandardCharsets.UTF_8),
            Files.readAllBytes(file));
        assertFalse(SnapshotFormat.inspect(file).requiresDowngrade("8.3.27"));
    }

    private Path storeDirectory() throws IOException {
        return Files.createDirectories(temp.getRoot().toPath().resolve("ib-sync/ss")
            .resolve("ff7b54d7-6833-4e1e-b3df-448fe5242543"));
    }

    @Test public void mark_requiresExplicitMode() {
        assertEquals(SnapshotRepairMode.RESET, SnapshotRepairMode.parse(null));
        assertEquals(SnapshotRepairMode.MARK, SnapshotRepairMode.parse("mark"));
        assertThrows(IllegalArgumentException.class, () -> SnapshotRepairMode.parse("autoMark"));
    }

    @Test public void dryRun_changesNothing() throws Exception {
        Path root = storeDirectory();
        Path ext = Files.createDirectories(root.resolve("ext/Демо"));
        Path file = Files.writeString(ext.resolve("ConfigDumpInfo.xml"), XML);
        var preview = SnapshotFormatRepair.run(root, "Демо", "8.3.27", true);
        assertEquals(true, preview.get("wouldChange"));
        assertEquals(false, preview.get("changed"));
        assertEquals(XML, Files.readString(file));
        assertFalse(Files.exists(root.getParent().getParent().resolve("mcp-repair-backups")));
        var repaired = SnapshotFormatRepair.run(root, "Демо", "8.3.27", false);
        assertEquals(true, repaired.get("changed"));
        Path backup = Path.of((String)repaired.get("backupPath"));
        assertEquals(XML, Files.readString(backup.resolve("ext/Демо/ConfigDumpInfo.xml")));
        assertEquals("2.20", SnapshotFormat.inspect(file).version());
        assertEquals(false, SnapshotFormatRepair.run(root, "Демо", "8.3.27", false).get("changed"));
    }

    @Test public void backupCreatedFirst() throws Exception {
        Path dir = storeDirectory();
        Files.writeString(dir.resolve("index.idx"), "основа");
        Path extension = Files.createDirectories(dir.resolve("ext/Расширение"));
        Files.writeString(extension.resolve("index.idx"), "расширение");
        Path backup = SnapshotBackup.run(dir, saved -> {
            assertEquals("расширение", Files.readString(saved.resolve("ext/Расширение/index.idx")));
            assertEquals("основа", Files.readString(saved.resolve("index.idx")));
            Files.writeString(dir.resolve("index.idx"), "обновлён");
        });
        assertEquals("основа", Files.readString(backup.resolve("index.idx")));
        assertEquals("обновлён", Files.readString(dir.resolve("index.idx")));
    }

    @Test public void failure_restoresBackup() throws Exception {
        Path dir = storeDirectory();
        Files.writeString(dir.resolve("index.idx"), "снимок");
        Path nested = Files.createDirectories(dir.resolve("ext/Демо")).resolve("ConfigDumpInfo.xml");
        Files.writeString(nested, XML);
        IOException failure = assertThrows(IOException.class, () -> SnapshotBackup.run(dir, saved -> {
            Files.writeString(dir.resolve("index.idx"), "частично");
            Files.delete(nested);
            Files.writeString(dir.resolve("new.idx"), "лишний");
            throw new IOException("контрольный сбой");
        }));
        assertTrue(failure.getMessage().contains("контрольный сбой"));
        assertEquals("снимок", Files.readString(dir.resolve("index.idx")));
        assertEquals(XML, Files.readString(nested));
        assertFalse(Files.exists(dir.resolve("new.idx")));
    }

    @Test public void unknownFormatOrChangedHeaderRefused() throws Exception {
        Path file = snapshot();
        var header = SnapshotFormat.inspect(file);
        assertThrows(IOException.class, () -> header.downgrade(file, "8.4.0"));
        String other = XML.replace("version = '2.21'", "version = '2.22'");
        Files.writeString(file, other);
        assertThrows(IOException.class, () -> header.downgrade(file, "8.3.27"));
        assertThrows(IOException.class, () -> SnapshotFormat.inspect(file).requiresDowngrade("8.3.27"));
        assertEquals(other, Files.readString(file));
    }
}
