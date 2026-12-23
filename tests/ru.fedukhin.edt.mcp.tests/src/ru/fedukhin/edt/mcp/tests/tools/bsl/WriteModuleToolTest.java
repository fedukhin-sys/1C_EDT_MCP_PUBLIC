package ru.fedukhin.edt.mcp.tests.tools.bsl;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.privacy.AlwaysHidePersonalData;
import ru.fedukhin.edt.mcp.tools.bsl.WriteModuleTool;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ProjectReadiness;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

public class WriteModuleToolTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void privacyDoesNotRewriteSourceOrStopModuleChanges() throws Exception {
        String oldHome = System.getProperty(McpHome.SYS_PROP);
        try {
            System.setProperty(McpHome.SYS_PROP, temp.getRoot().getAbsolutePath());
            AlwaysHidePersonalData.setEnabled(true);
            var destination = temp.newFile("M.bsl").toPath();
            Files.writeString(destination, "// old\r\n");
            var file = bslFile("UTF-8");
            when(file.getContents()).thenAnswer(inv -> Files.newInputStream(destination));
            doAnswer(inv -> {
                Files.write(destination, ((java.io.InputStream) inv.getArgument(0)).readAllBytes());
                return null;
            }).when(file).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
            var root = rootWith(file);
            var tool = new WriteModuleTool(runImmediately(), () -> root, mock(BslAstReader.class));
            String source = "// Тестовый ИНН = 123456789012\r\nПроцедура Тест()\r\nКонецПроцедуры\r\n";
            var parameters = args(source);
            parameters.put("validate", false);
            var result = new ToolSpecAdapter(null).invoke(tool, parameters);
            assertFalse(result.toString(), result.isError());
            assertTrue(result.content().toString().contains("\"written\":true"));
            assertEquals(source, Files.readString(destination));
        } finally {
            if (oldHome == null) System.clearProperty(McpHome.SYS_PROP);
            else System.setProperty(McpHome.SYS_PROP, oldHome);
        }
    }

    @Test public void flowActive_warnsAndBacksUp() throws Exception {
        var directory = temp.newFolder("project").toPath();
        var state = temp.newFolder("project-state").toPath();
        var src = Files.createDirectory(directory.resolve("src"));
        byte[] original = "// до".getBytes(StandardCharsets.UTF_8);
        Files.write(src.resolve("M.bsl"), original);
        Files.writeString(src.resolve("Object.mdo"), "исходник");
        Files.writeString(src.resolve("Recorded.mdo"), "загружен");
        var file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(original));
        var root = rootWith(file);
        var project = root.getProject("P");
        when(project.getName()).thenReturn("P");
        when(project.getLocation()).thenReturn(new org.eclipse.core.runtime.Path(directory.toString()));
        when(project.getWorkingLocation("ru.fedukhin.edt.mcp.tools.infobase"))
            .thenReturn(new org.eclipse.core.runtime.Path(state.toString()));
        var targets = mock(InfobaseTargets.class);
        var sync = mock(SyncV2.class);
        var ref = mock(InfobaseReference.class);
        when(targets.openProject("P")).thenReturn(project);
        when(targets.syncInfobases(project)).thenReturn(List.of(ref));
        when(targets.snapshotConfiguration(project)).thenReturn(project);
        when(sync.flowActive(ref)).thenReturn(true);
        var saved = new EdtSyncSnapshot.Recorded(
            Map.of("src/Recorded.mdo", MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(src.resolve("Recorded.mdo")))), 0);
        when(sync.readSnapshot(project, ref, List.of(), true)).thenReturn(
            new EdtSyncSnapshot.Read(null, null, Map.of("P", saved), null));
        var guard = new ProjectReadiness(targets, sync, null);
        var tool = new WriteModuleTool(runImmediately(), () -> root, new BslAstReader(), null,
            new EditorBuffers(), Duration.ofSeconds(10), null, guard);
        var arguments = args("// после");
        arguments.put("validate", false);
        var out = tool.call(arguments);
        assertEquals(true, out.get("written"));
        assertTrue(out.containsKey("warning"));
        var archive = java.nio.file.Path.of((String)out.get("backupPath"));
        assertEquals(state.resolve(".mcp/backup").toRealPath(), archive.getParent());
        assertFalse(Files.exists(directory.resolve(".mcp")));
        try (var zip = new ZipFile(archive.toFile())) {
            assertArrayEquals(original, zip.getInputStream(zip.getEntry("src/M.bsl")).readAllBytes());
            assertNotNull(zip.getEntry("src/Object.mdo"));
            org.junit.Assert.assertNull(zip.getEntry("src/Recorded.mdo"));
            assertEquals("// после", new String(zip.getInputStream(zip.getEntry("planned/src/M.bsl")).readAllBytes(),
                StandardCharsets.UTF_8));
        }
    }


    private static IWorkspace runImmediately() throws Exception {
        IWorkspace ws = mock(IWorkspace.class);
        doAnswer(inv -> {
            ((IWorkspaceRunnable) inv.getArgument(0)).run(mock(IProgressMonitor.class));
            return null;
        }).when(ws).run(any(IWorkspaceRunnable.class), any(), eq(0), any(IProgressMonitor.class));
        return ws;
    }

    private static IFile bslFile(String charset) throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getCharset()).thenReturn(charset);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        return file;
    }

    /**
     * read_module снимает BOM с content'а — если write_module его не вернёт, круг
     * read→edit→write молча лишит модуль BOM, которым 1С предваряет .bsl.
     */
    @Test
    public void call_existingFileHadBom_bomIsPreserved() throws Exception {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] old = ("﻿Процедура Old()\nКонецПроцедуры\n").getBytes(StandardCharsets.UTF_8);

        IFile file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        byte[][] written = new byte[1][];
        doAnswer(inv -> {
            written[0] = ((java.io.InputStream) inv.getArgument(0)).readAllBytes();
            return null;
        }).when(file).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(),
                any(IProgressMonitor.class));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", "Процедура Old()\nКонецПроцедуры\n\nПроцедура F()\nКонецПроцедуры\n");
        args.put("validate", Boolean.FALSE);
        new WriteModuleTool(runImmediately(), () -> root, mock(BslAstReader.class)).call(args);

        assertNotNull("setContents должен был получить байты", written[0]);
        assertArrayEquals("BOM исходного файла обязан сохраниться",
                bom, java.util.Arrays.copyOf(written[0], 3));
    }

    /** Отказ гейта раньше любой записи: модуль объекта на поддержке не меняется. */
    @Test
    public void lockedObject_refused() throws Exception {
        IFile file = bslFile("UTF-8");
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/CommonModules/М/Module.bsl"));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/CommonModules/М/Module.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);
        EObject locked = mock(EObject.class);
        EditGate gate = new EditGate((p, target, check) -> check.apply(locked),
            () -> new EditGate.EditingPolicy() {
                @Override public boolean canEdit(EObject o) { return false; }
                @Override public boolean canDelete(EObject o) { return false; }
            }, p -> false);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/CommonModules/М/Module.bsl");
        args.put("content", "Процедура F()\nКонецПроцедуры\n");
        args.put("validate", Boolean.FALSE);
        try {
            new WriteModuleTool(runImmediately(), () -> root, mock(BslAstReader.class), gate).call(args);
            fail("объект на поддержке обязан дать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("CommonModule.М"));
            assertTrue(e.getMessage(), e.getMessage().contains("на поддержке"));
        }
        org.mockito.Mockito.verify(file, org.mockito.Mockito.never()).setContents(
            any(java.io.InputStream.class), anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void call_existingFileWithoutBom_bomIsNotAdded() throws Exception {
        byte[] old = "Процедура Old()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);

        IFile file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        byte[][] written = new byte[1][];
        doAnswer(inv -> {
            written[0] = ((java.io.InputStream) inv.getArgument(0)).readAllBytes();
            return null;
        }).when(file).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(),
                any(IProgressMonitor.class));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", "Процедура Old()\nКонецПроцедуры\n\nПроцедура F()\nКонецПроцедуры\n");
        args.put("validate", Boolean.FALSE);
        new WriteModuleTool(runImmediately(), () -> root, mock(BslAstReader.class)).call(args);

        assertNotNull(written[0]);
        assertEquals("файл без BOM не должен его получить",
                'П', new String(written[0], StandardCharsets.UTF_8).charAt(0));
    }

    @Test
    public void call_writesContent_whenValidateFalse() throws Exception {
        IFile file = bslFile("UTF-8");
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        IWorkspace ws = runImmediately();
        BslAstReader reader = mock(BslAstReader.class);
        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", "Процедура F()\nКонецПроцедуры\n");
        args.put("validate", Boolean.FALSE);

        Map<String, Object> result = new WriteModuleTool(ws, () -> root, reader).call(args);
        verify(file).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
        assertEquals(Boolean.TRUE, result.get("written"));
        assertEquals(Boolean.FALSE, result.get("validated"));
        assertNotNull(result.get("bytes"));
    }

    @Test
    public void call_validatesAndWrites_whenValidatePasses() throws Exception {
        IFile file = bslFile("UTF-8");
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        IWorkspace ws = runImmediately();
        BslAstReader reader = mock(BslAstReader.class);
        when(reader.inspectModule(any(String.class), any(String.class), org.mockito.ArgumentMatchers.anyList())).thenReturn(Collections.emptyList());

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", "Процедура F() КонецПроцедуры\n");
        args.put("validate", Boolean.TRUE);

        Map<String, Object> result = new WriteModuleTool(ws, () -> root, reader).call(args);
        assertEquals(Boolean.TRUE, result.get("written"));
        assertEquals(Boolean.TRUE, result.get("validated"));
        @SuppressWarnings("unchecked")
        List<String> errs = (List<String>) result.get("syntaxErrors");
        assertEquals(0, errs.size());
    }

    @Test
    public void call_skipsWrite_whenValidateFails() throws Exception {
        IFile file = bslFile("UTF-8");
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        IWorkspace ws = runImmediately();
        BslAstReader reader = mock(BslAstReader.class);
        when(reader.inspectModule(any(String.class), any(String.class), org.mockito.ArgumentMatchers.anyList()))
            .thenReturn(List.of("1:1: syntax error"));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", "abracadabra\n");
        args.put("validate", Boolean.TRUE);

        Map<String, Object> result = new WriteModuleTool(ws, () -> root, reader).call(args);
        assertEquals(Boolean.FALSE, result.get("written"));
        assertEquals(Boolean.FALSE, result.get("validated"));
        @SuppressWarnings("unchecked")
        List<String> errs = (List<String>) result.get("syntaxErrors");
        assertEquals(1, errs.size());
        verify(file, org.mockito.Mockito.never()).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void call_createsFile_whenMissing() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/X.bsl"));
        // parent is a plain IContainer (not IFolder) → createParentFolders is a no-op
        when(file.getParent()).thenReturn(mock(IContainer.class));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/X.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        BslAstReader reader = mock(BslAstReader.class);
        when(reader.inspectModule(any(String.class), any(String.class), org.mockito.ArgumentMatchers.anyList())).thenReturn(Collections.emptyList());

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/X.bsl");
        args.put("content", "Процедура F()\nКонецПроцедуры\n");

        Map<String, Object> result =
            new WriteModuleTool(runImmediately(), () -> root, reader).call(args);
        verify(file).create(any(java.io.InputStream.class), anyBoolean(), any(IProgressMonitor.class));
        assertEquals(Boolean.TRUE, result.get("written"));
        assertEquals(Boolean.TRUE, result.get("created"));
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static IWorkspaceRoot rootWith(IFile file) {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);
        return root;
    }

    private static Map<String, Object> args(String content) {
        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", content);
        return args;
    }

    @Test
    public void emptyContent_newFile_ok() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        when(file.getParent()).thenReturn(mock(IContainer.class));
        Map<String, Object> result = new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader())
            .call(args(""));
        verify(file).create(any(java.io.InputStream.class), anyBoolean(), any(IProgressMonitor.class));
        assertEquals(Boolean.TRUE, result.get("written"));
        assertEquals(Boolean.TRUE, result.get("created"));
        assertEquals(0, result.get("bytes"));
    }

    @Test
    public void emptyContent_existing_refusedWithoutFlag() throws Exception {
        byte[] old = "Процедура Old()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        IFile file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
        for (Object validate : new Object[] {Boolean.TRUE, Boolean.FALSE}) {
            Map<String, Object> a = args("");
            a.put("validate", validate);
            try {
                new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader()).call(a);
                fail("expected ToolException");
            } catch (ToolException e) {
                assertTrue("отказ называет будущий параметр: " + e.getMessage(),
                    e.getMessage().contains("allowMassDelete"));
            }
        }
        verify(file, org.mockito.Mockito.never()).setContents(any(java.io.InputStream.class), anyBoolean(),
            anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void nonStringContent_refused() throws Exception {
        Map<String, Object> a = args("x");
        a.put("content", 42);
        try {
            new WriteModuleTool(runImmediately(), () -> mock(IWorkspaceRoot.class), new BslAstReader()).call(a);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    @Test
    public void expectedHash_mismatch_refused() throws Exception {
        byte[] old = "Процедура Old()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        IFile file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
        Map<String, Object> a = args("Процедура F()\nКонецПроцедуры\n");
        a.put("expectedHash", sha256("другое".getBytes(StandardCharsets.UTF_8)));
        try {
            new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader()).call(a);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("expectedHash"));
        }
        verify(file, org.mockito.Mockito.never()).setContents(any(java.io.InputStream.class), anyBoolean(),
            anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void expectedHash_match_writes() throws Exception {
        byte[] old = "Процедура Old()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        IFile file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
        byte[][] written = new byte[1][];
        doAnswer(inv -> {
            written[0] = ((java.io.InputStream) inv.getArgument(0)).readAllBytes();
            return null;
        }).when(file).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(),
                any(IProgressMonitor.class));
        Map<String, Object> a = args("Процедура Old()\nКонецПроцедуры\n\nПроцедура F()\nКонецПроцедуры\n");
        a.put("expectedHash", sha256(old).toUpperCase());
        Map<String, Object> result =
            new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader()).call(a);
        assertEquals(Boolean.TRUE, result.get("written"));
        assertEquals("sha256 в ответе — от записанных байтов", sha256(written[0]), result.get("sha256"));
    }

    @Test
    public void expectedHash_forNewFile_refused() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        Map<String, Object> a = args("Процедура F()\nКонецПроцедуры\n");
        a.put("expectedHash", "abc");
        try {
            new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader()).call(a);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("expectedHash"));
        }
    }

    @Test
    public void asyncModule_passesValidation() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        when(file.getParent()).thenReturn(mock(IContainer.class));
        Map<String, Object> result = new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader())
            .call(args("Асинх Процедура Ф()\nКонецПроцедуры\n"));
        assertEquals(Boolean.TRUE, result.get("written"));
    }

    @Test
    public void call_notBslPathThrows() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/notes.txt"); args.put("content", "x");
        try {
            new WriteModuleTool(runImmediately(), () -> root, mock(BslAstReader.class)).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    // ------------------------------------------------------------------ T74: файл в памяти и защиты

    /** Файл «на диске» в памяти: чтение отдаёт текущие байты, запись их заменяет. */
    private static final class Disk {
        final java.util.concurrent.atomic.AtomicReference<byte[]> bytes = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicInteger writes = new java.util.concurrent.atomic.AtomicInteger();
        final IFile file;

        Disk(byte[] initial, String charset) throws Exception {
            bytes.set(initial);
            file = org.mockito.Mockito.mock(IFile.class, org.mockito.Mockito.withSettings().stubOnly());
            when(file.exists()).thenAnswer(inv -> bytes.get() != null);
            when(file.getCharset()).thenReturn(charset);
            when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
            when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(bytes.get()));
            doAnswer(inv -> {
                bytes.set(((java.io.InputStream) inv.getArgument(0)).readAllBytes());
                writes.incrementAndGet();
                return null;
            }).when(file).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(),
                    any(IProgressMonitor.class));
        }

        Map<String, Object> call(Map<String, Object> a) throws Exception {
            return new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader()).call(a);
        }

        String text() {
            return new String(bytes.get(), StandardCharsets.UTF_8);
        }
    }

    private static final String TWO_METHODS = "Процедура А()\r\n\tx = 1;\r\nКонецПроцедуры\r\n\r\n"
        + "Функция Б()\r\n\tВозврат 2;\r\nКонецФункции";

    @Test
    public void massDelete_refused() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        byte[] before = disk.bytes.get();
        // Метод потерян.
        try {
            disk.call(args("Процедура А()\r\n\tx = 1;\r\nКонецПроцедуры\r\n"));
            fail("потеря метода обязана давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowMassDelete"));
            assertTrue(e.getMessage(), e.getMessage().contains("Б"));
        }
        // Методы целы, но потеряно больше половины строк.
        String big = "Процедура А()\r\n" + "\tx = 1;\r\n".repeat(10) + "КонецПроцедуры\r\n";
        Disk many = new Disk(big.getBytes(StandardCharsets.UTF_8), "UTF-8");
        try {
            many.call(args("Процедура А()\r\n\tx = 1;\r\nКонецПроцедуры\r\n"));
            fail("потеря половины строк обязана давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowMassDelete"));
        }
        assertArrayEquals(before, disk.bytes.get());
        assertEquals(0, disk.writes.get() + many.writes.get());
    }

    @Test
    public void massDelete_allowedExplicitly() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> a = args("Процедура А()\r\nКонецПроцедуры\r\n");
        a.put("allowMassDelete", Boolean.TRUE);
        assertEquals(Boolean.TRUE, disk.call(a).get("written"));
        assertEquals("Процедура А()\r\nКонецПроцедуры\r\n", disk.text());
    }

    @Test
    public void emptyContent_zeroByteFile_ok() throws Exception {
        Disk disk = new Disk(new byte[0], "UTF-8");
        assertEquals(Boolean.TRUE, disk.call(args("")).get("written"));
    }

    @Test
    public void whitespaceContent_overExistingModule_refused() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        try {
            disk.call(args("  \n\t\n"));
            fail("пробельный content стирает код так же, как пустой");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowMassDelete"));
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void crlfFile_lfContent_staysCrlf() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        disk.call(args("Процедура А()\n\tx = 2;\nКонецПроцедуры\n\nФункция Б()\n\tВозврат 2;\nКонецФункции"));
        assertEquals("Процедура А()\r\n\tx = 2;\r\nКонецПроцедуры\r\n\r\nФункция Б()\r\n\tВозврат 2;\r\nКонецФункции",
            disk.text());
    }

    @Test
    public void mixedContent_normalized() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        disk.call(args("Процедура А()\r\n\tx = 2;\nКонецПроцедуры\r\n\nФункция Б()\n\tВозврат 2;\r\nКонецФункции"));
        assertEquals("Процедура А()\r\n\tx = 2;\r\nКонецПроцедуры\r\n\r\nФункция Б()\r\n\tВозврат 2;\r\nКонецФункции",
            disk.text());
        // LF-файл остаётся LF.
        Disk lf = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        lf.call(args("Процедура А()\r\n\tx = 3;\r\nКонецПроцедуры\r\n"));
        assertEquals("Процедура А()\n\tx = 3;\nКонецПроцедуры\n", lf.text());
    }

    @Test
    public void newFile_usesCrlf() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        when(file.getParent()).thenReturn(mock(IContainer.class));
        byte[][] written = new byte[1][];
        doAnswer(inv -> {
            written[0] = ((java.io.InputStream) inv.getArgument(0)).readAllBytes();
            return null;
        }).when(file).create(any(java.io.InputStream.class), anyBoolean(), any(IProgressMonitor.class));
        new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader())
            .call(args("Процедура А()\nКонецПроцедуры\n"));
        assertEquals("Процедура А()\r\nКонецПроцедуры\r\n", new String(written[0], StandardCharsets.UTF_8));
    }

    private static IWorkspaceRoot rootWithTree(String requested, IFile file, org.eclipse.core.resources.IResource... topLevel)
            throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile(requested)).thenReturn(file);
        when(project.members()).thenReturn(topLevel);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);
        return root;
    }

    private static org.eclipse.core.resources.IResource named(Class<? extends org.eclipse.core.resources.IResource> type,
            String name) {
        org.eclipse.core.resources.IResource r = mock(type);
        when(r.getName()).thenReturn(name);
        return r;
    }

    private static IFile missingFile() {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/new.bsl"));
        when(file.getParent()).thenReturn(mock(IContainer.class));
        return file;
    }

    private static void assertCaseRefusal(String requested, IWorkspaceRoot root, IFile file, String realName)
            throws Exception {
        Map<String, Object> a = args("Процедура А()\nКонецПроцедуры\n");
        a.put("path", requested);
        try {
            new WriteModuleTool(runImmediately(), () -> root, new BslAstReader()).call(a);
            fail("путь с чужим регистром обязан давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(realName));
            assertTrue(e.getMessage(), e.getMessage().contains("case"));
        }
        verify(file, org.mockito.Mockito.never()).create(any(java.io.InputStream.class), anyBoolean(),
            any(IProgressMonitor.class));
    }

    @Test
    public void pathDiffersByCase_refusedWithRealName() throws Exception {
        IFile file = missingFile();
        org.eclipse.core.resources.IFolder src = (org.eclipse.core.resources.IFolder) named(
            org.eclipse.core.resources.IFolder.class, "src");
        org.eclipse.core.resources.IResource realModule = named(org.eclipse.core.resources.IFile.class, "Module.bsl");
        when(src.members()).thenReturn(new org.eclipse.core.resources.IResource[] {realModule});
        assertCaseRefusal("src/module.bsl", rootWithTree("src/module.bsl", file, src), file, "Module.bsl");
    }

    @Test
    public void pathDirectoryDiffersByCase_refused() throws Exception {
        IFile file = missingFile();
        org.eclipse.core.resources.IFolder src = (org.eclipse.core.resources.IFolder) named(
            org.eclipse.core.resources.IFolder.class, "src");
        assertCaseRefusal("SRC/new.bsl", rootWithTree("SRC/new.bsl", file, src), file, "src");
    }

    @Test
    public void pathWithBackslash_checkedAndNormalized() throws Exception {
        IFile file = missingFile();
        org.eclipse.core.resources.IFolder src = (org.eclipse.core.resources.IFolder) named(
            org.eclipse.core.resources.IFolder.class, "src");
        assertCaseRefusal("SRC\\new.bsl", rootWithTree("SRC/new.bsl", file, src), file, "src");
    }

    @Test
    public void dryRun_writesNothing() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        byte[] before = disk.bytes.get();
        Map<String, Object> a = args("Функция Б()\r\n\tВозврат 3;\r\nКонецФункции");
        a.put("mode", "replace_method");
        a.put("method", "Б");
        a.put("expectedHash", sha256(before));
        a.put("dryRun", Boolean.TRUE);
        Map<String, Object> r = disk.call(a);
        assertEquals(Boolean.FALSE, r.get("written"));
        assertEquals(Boolean.TRUE, r.get("dryRun"));
        String diff = (String) r.get("diff");
        assertTrue(diff, diff.contains("-\tВозврат 2;") && diff.contains("+\tВозврат 3;"));
        byte[] expected = TWO_METHODS.replace("Возврат 2;", "Возврат 3;").getBytes(StandardCharsets.UTF_8);
        assertEquals(sha256(expected), r.get("sha256"));
        assertArrayEquals(before, disk.bytes.get());
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void pointModes_requireExpectedHash() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        for (String mode : new String[] {"replace_method", "insert_before", "insert_after", "append", "search_replace"}) {
            Map<String, Object> a = args("x");
            a.put("mode", mode);
            a.put("method", "Б");
            a.put("search", "x = 1");
            try {
                disk.call(a);
                fail(mode + " без expectedHash обязан давать отказ");
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("expectedHash"));
            }
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void replaceMethod_changesOnlyThatMethod_bytewise() throws Exception {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = TWO_METHODS.getBytes(StandardCharsets.UTF_8);   // CRLF, без завершающего перевода строки
        byte[] original = new byte[3 + body.length];
        System.arraycopy(bom, 0, original, 0, 3);
        System.arraycopy(body, 0, original, 3, body.length);
        Disk disk = new Disk(original, "UTF-8");
        Map<String, Object> a = args("Функция Б()\n\tВозврат 3;\nКонецФункции");
        a.put("mode", "replace_method");
        a.put("method", "б");
        a.put("expectedHash", sha256(original));
        Map<String, Object> r = disk.call(a);
        assertEquals(Boolean.TRUE, r.get("written"));
        byte[] expected = ("Процедура А()\r\n\tx = 1;\r\nКонецПроцедуры\r\n\r\n"
            + "Функция Б()\r\n\tВозврат 3;\r\nКонецФункции").getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[3 + expected.length];
        System.arraycopy(bom, 0, withBom, 0, 3);
        System.arraycopy(expected, 0, withBom, 3, expected.length);
        assertArrayEquals(withBom, disk.bytes.get());
        assertEquals(sha256(withBom), r.get("sha256"));
    }

    @Test
    public void pointMode_targetNotFound_refusedWithoutWrite() throws Exception {
        Disk disk = new Disk(TWO_METHODS.getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> a = args("x");
        a.put("mode", "replace_method");
        a.put("method", "Нет");
        a.put("expectedHash", sha256(disk.bytes.get()));
        try {
            disk.call(a);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not found"));
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void pointMode_onMissingModule_refused() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        Map<String, Object> a = args("x");
        a.put("mode", "append");
        a.put("expectedHash", "abc");
        try {
            new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader()).call(a);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("does not exist"));
        }
    }

    @Test
    public void unrepresentableChar_refused() throws Exception {
        byte[] old = "Процедура А()\r\nКонецПроцедуры\r\n".getBytes(java.nio.charset.Charset.forName("windows-1251"));
        Disk disk = new Disk(old, "windows-1251");
        try {
            disk.call(args("Процедура А()\r\n\t// Zürich ö\r\nКонецПроцедуры\r\n"));
            fail("символ вне кодировки файла обязан давать отказ, а не «?»");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("U+00FC"));
            assertTrue(e.getMessage(), e.getMessage().contains("line 2"));
        }
        assertArrayEquals(old, disk.bytes.get());
    }

    @Test
    public void invalidCharacters_reported_andTypographyNormalized() throws Exception {
        Disk disk = new Disk("Процедура А()\r\nКонецПроцедуры\r\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> r = disk.call(args(
            "Процедура А()\r\n\tСообщить(“привет”); \r\n\t// \u0001\r\nКонецПроцедуры\r\n"));
        assertEquals(Boolean.TRUE, r.get("written"));
        assertEquals("Процедура А()\r\n\tСообщить(\"привет\"); \r\n\t// \u0001\r\nКонецПроцедуры\r\n", disk.text());
        @SuppressWarnings("unchecked")
        List<String> invalid = (List<String>) r.get("invalidCharacters");
        assertEquals(List.of("3:5 U+0001"), invalid);
        assertNotNull(r.get("normalized"));
    }

    @Test
    public void parallelPointEdits_allPresent() throws Exception {
        int threads = 8;
        Disk disk = new Disk("Процедура Основная()\r\nКонецПроцедуры\r\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                for (int attempt = 0; attempt < 200; attempt++) {
                    Map<String, Object> a = args("Процедура П" + n + "()\r\nКонецПроцедуры");
                    a.put("mode", "append");
                    a.put("expectedHash", sha256(disk.bytes.get()));
                    try {
                        disk.call(a);
                        return null;
                    } catch (ToolException e) {
                        if (!e.getMessage().contains("expectedHash mismatch")) {
                            throw e;
                        }
                    }
                }
                throw new AssertionError("правка " + n + " не прошла за 200 попыток");
            }));
        }
        start.countDown();
        for (java.util.concurrent.Future<?> f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        String result = disk.text();
        for (int i = 0; i < threads; i++) {
            assertTrue("потеряна правка " + i + ": " + result, result.contains("Процедура П" + i + "()"));
        }
        assertTrue(result, result.contains("Процедура Основная()"));
        assertEquals(threads, disk.writes.get());
    }

    // ------------------------------------------------------------------ T75: буфер редактора

    private static EditorBuffers buffersReturning(
            java.util.function.Supplier<java.util.Optional<EditorBuffers.BufferState>> s) {
        return new EditorBuffers() {
            @Override
            protected java.util.Optional<BufferState> lookup(IFile file) {
                return s.get();
            }
        };
    }

    private Map<String, Object> callWith(Disk disk, EditorBuffers buffers,
            Map<String, Object> a) throws Exception {
        return new WriteModuleTool(runImmediately(), () -> rootWith(disk.file), new BslAstReader(), null, buffers).call(a);
    }

    @Test
    public void dirtyBuffer_refused() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        try {
            callWith(disk, buffersReturning(() -> java.util.Optional.of(
                new EditorBuffers.BufferState("правка в окне", true, false))),
                args("Процедура А()\nКонецПроцедуры\n"));
            fail("несохранённые правки в редакторе обязаны давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("src/M.bsl"));
            assertTrue(e.getMessage(), e.getMessage().contains("unsaved changes"));
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void cleanBuffer_writes() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> r = callWith(disk, buffersReturning(() -> java.util.Optional.of(
            new EditorBuffers.BufferState("текст", false, true))),
            args("Процедура А()\nКонецПроцедуры\n// ещё\n"));
        assertEquals(Boolean.TRUE, r.get("written"));
        assertEquals(1, disk.writes.get());
    }

    @Test
    public void noBuffer_writes() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> r = callWith(disk, buffersReturning(java.util.Optional::empty),
            args("Процедура А()\nКонецПроцедуры\n// ещё\n"));
        assertEquals(Boolean.TRUE, r.get("written"));
    }

    @Test
    public void bundleMissing_doesNotBreakWrite() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        for (Throwable failure : new Throwable[] {new NoClassDefFoundError("org/eclipse/core/filebuffers/FileBuffers")}) {
            Map<String, Object> r = callWith(disk, buffersReturning(() -> {
                if (failure instanceof Error) {
                    throw (Error) failure;
                }
                throw (RuntimeException) failure;
            }), args("Процедура А()\nКонецПроцедуры\n// ещё\n"));
            assertEquals(Boolean.TRUE, r.get("written"));
        }
    }

    @Test
    public void changedAfterPlan_refused() throws Exception {
        byte[] first = "Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        byte[] second = "Процедура А()\nКонецПроцедуры\n// кто-то дописал\n".getBytes(StandardCharsets.UTF_8);
        IFile file = bslFile("UTF-8");
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        when(file.getContents()).thenAnswer(inv ->
            new java.io.ByteArrayInputStream(reads.getAndIncrement() == 0 ? first : second));
        try {
            new WriteModuleTool(runImmediately(), () -> rootWith(file), new BslAstReader())
                .call(args("Процедура А()\nКонецПроцедуры\n// моё\n"));
            fail("файл изменился между планом и записью");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("changed while"));
        }
        verify(file, org.mockito.Mockito.never()).setContents(any(java.io.InputStream.class), anyBoolean(),
            anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void editorDirtyAfterPlan_refused() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        try {
            callWith(disk, buffersReturning(() -> java.util.Optional.of(
                new EditorBuffers.BufferState("", asked.getAndIncrement() > 0, false))),
                args("Процедура А()\nКонецПроцедуры\n// ещё\n"));
            fail("правка в окне появилась перед записью");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("unsaved changes"));
        }
        assertEquals(0, disk.writes.get());
    }

    // ------------------------------------------------------------------ раунд 1 ревью

    @Test
    public void dirtyWorkbenchEditorUnknownToFileBuffers_refused() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors editors = new ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors() {
            @Override
            protected java.util.Optional<EditorBuffers.BufferState> probe(IFile f) {
                return java.util.Optional.of(
                    new EditorBuffers.BufferState("окно", true, false));
            }
        };
        EditorBuffers buffers =
            new EditorBuffers(editors) {
                @Override
                protected java.util.Optional<BufferState> lookup(IFile f) {
                    return java.util.Optional.empty();
                }
            };
        try {
            callWith(disk, buffers, args("Процедура А()\nКонецПроцедуры\n// ещё\n"));
            fail("несохранённый редактор BSL обязан давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("unsaved changes"));
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void editorCheckFailure_refusedNothingWritten() throws Exception {
        Disk disk = new Disk("Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors busy = new ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors() {
            @Override
            protected java.util.Optional<EditorBuffers.BufferState> probe(IFile f)
                    throws java.util.concurrent.TimeoutException {
                throw new java.util.concurrent.TimeoutException("UI занят");
            }
        };
        try {
            callWith(disk, new EditorBuffers(busy),
                args("Процедура А()\nКонецПроцедуры\n// ещё\n"));
            fail("не удалось проверить редактор: запись вслепую запрещена");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("повторите"));
        }
        assertEquals(0, disk.writes.get());
    }

    private void assertMassDeleteRefused(String old, String content) throws Exception {
        Disk disk = new Disk(old.getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> a = args(content);
        a.put("validate", Boolean.FALSE);
        try {
            disk.call(a);
            fail("потеря метода обязана давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowMassDelete"));
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void massDelete_oneOfTwoSameNamedMethods_refused() throws Exception {
        assertMassDeleteRefused(
            "#Если Сервер Тогда\nПроцедура А()\nКонецПроцедуры\n#Иначе\nПроцедура А()\nКонецПроцедуры\n#КонецЕсли\n",
            "#Если Сервер Тогда\nПроцедура А()\nКонецПроцедуры\n#КонецЕсли\n#Иначе\n#КонецЕсли\n// 1\n// 2\n// 3\n");
    }

    @Test
    public void massDelete_unbalancedOldModule_stillGuarded() throws Exception {
        assertMassDeleteRefused("Процедура А()\n\tx = 1;\n\ty = 2;\n", "Процедура Б()\nКонецПроцедуры\n// 1\n// 2\n// 3\n");
    }

    @Test
    public void massDelete_methodWithReturnAndEndOnOneLine_guarded() throws Exception {
        assertMassDeleteRefused("Процедура А()\n\tВозврат; КонецПроцедуры\n", "// пусто\n// пусто\n// пусто\n");
    }

    @Test
    public void searchReplace_contentIsNotNormalized() throws Exception {
        Disk disk = new Disk("Процедура А()\r\n\tТ = \"ПУСТО\";\r\nКонецПроцедуры\r\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> a = args("а – б");
        a.put("mode", "search_replace");
        a.put("search", "ПУСТО");
        a.put("expectedHash", sha256(disk.bytes.get()));
        Map<String, Object> r = disk.call(a);
        assertEquals(Boolean.TRUE, r.get("written"));
        assertTrue(disk.text(), disk.text().contains("\"а – б\""));
        assertTrue(r.get("normalized") == null);
    }

    @Test
    public void searchReplace_emptyRegexMatch_refused() throws Exception {
        Disk disk = new Disk("а = 1;\r\n".getBytes(StandardCharsets.UTF_8), "UTF-8");
        Map<String, Object> a = args("x");
        a.put("mode", "search_replace");
        a.put("search", "z*");
        a.put("regex", Boolean.TRUE);
        a.put("validate", Boolean.FALSE);
        a.put("expectedHash", sha256(disk.bytes.get()));
        try {
            disk.call(a);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("empty"));
        }
        assertEquals(0, disk.writes.get());
    }

    @Test
    public void metadata_isCorrect() throws Exception {
        WriteModuleTool tool = new WriteModuleTool(runImmediately(),
            () -> mock(IWorkspaceRoot.class), mock(BslAstReader.class));
        assertEquals("write_module", tool.name());
    }

    /** Тело ждёт правило планирования дольше срока: отказ «исход неизвестен», а позднее освобождение ничего не пишет. */
    @Test
    public void writeBlockedPastLimit_refuses_andLateRunDoesNotWrite() throws Exception {
        byte[] old = "Процедура Old()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        IFile file = bslFile("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        java.util.concurrent.CountDownLatch rule = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        IWorkspace ws = mock(IWorkspace.class);
        doAnswer(inv -> {
            try {
                rule.await(); // правило занято другим
                ((IWorkspaceRunnable) inv.getArgument(0)).run(inv.getArgument(3));
            } finally {
                finished.countDown();
            }
            return null;
        }).when(ws).run(any(IWorkspaceRunnable.class), any(), eq(0), any(IProgressMonitor.class));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/M.bsl");
        args.put("content", "Процедура Old()\nКонецПроцедуры\n\nПроцедура New()\nКонецПроцедуры\n");
        args.put("validate", Boolean.FALSE);
        try {
            new WriteModuleTool(ws, () -> root, mock(BslAstReader.class), null,
                new EditorBuffers(), Duration.ofMillis(200)).call(args);
            fail("ожидался отказ по сроку");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("исход неизвестен"));
        }

        rule.countDown(); // правило отпущено после отказа
        assertTrue(finished.await(10, java.util.concurrent.TimeUnit.SECONDS));
        verify(file, org.mockito.Mockito.never()).setContents(any(java.io.InputStream.class), anyBoolean(),
            anyBoolean(), any(IProgressMonitor.class));
    }

    // ---------------------------------------------------------------- T79: признак Extended у заимствованного объекта

    private static final String ADOPTED_MDO = "<mdclass:Catalog xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" "
        + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
        + "xmlns:mdclassExtension=\"http://g5.1c.ru/v8/dt/metadata/mdclass/extension\" uuid=\"u1\">"
        + "<name>Goods</name><objectBelonging>Adopted</objectBelonging>"
        + "<extension xsi:type=\"mdclassExtension:CatalogExtension\">"
        + "<extendedConfigurationObject>Checked</extendedConfigurationObject>%s</extension></mdclass:Catalog>";

    private static final String OWN_MDO = "<mdclass:Catalog xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" uuid=\"u2\">"
        + "<name>Goods</name></mdclass:Catalog>";

    /** Проект с модулем {@code ObjectModule.bsl} и {@code .mdo} владельца; {@code mdoBytes} держит текущее содержимое. */
    private static final class Fixture {
        final IProject project = mock(IProject.class);
        final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        final IFile bsl = mock(IFile.class);
        final IFile mdo = mock(IFile.class);
        final byte[][] mdoBytes = new byte[1][];
        int mdoWrites;
        final String bslPath;
        boolean mdoWriteFails;

        Fixture(String mdoXml, boolean mdoPersists) throws Exception {
            this(mdoXml, mdoPersists, "src/Catalogs/Goods/ObjectModule.bsl", "src/Catalogs/Goods/Goods.mdo");
        }

        Fixture(String mdoXml, boolean mdoPersists, String bslPath, String mdoPath) throws Exception {
            this.bslPath = bslPath;
            mdoBytes[0] = mdoXml.getBytes(StandardCharsets.UTF_8);
            when(project.exists()).thenReturn(true);
            when(project.getName()).thenReturn("P");
            when(root.getProject("P")).thenReturn(project);
            when(bsl.exists()).thenReturn(true);
            when(bsl.getCharset()).thenReturn("UTF-8");
            when(bsl.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/" + bslPath));
            byte[] old = "Процедура Old()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
            when(bsl.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(old));
            when(project.getFile(bslPath)).thenReturn(bsl);
            when(mdo.exists()).thenReturn(true);
            when(mdo.getProject()).thenReturn(project);
            when(mdo.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/" + mdoPath));
            when(mdo.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(mdoBytes[0]));
            doAnswer(inv -> {
                mdoWrites++;
                if (mdoWriteFails) {
                    throw new org.eclipse.core.runtime.CoreException(new org.eclipse.core.runtime.Status(
                        org.eclipse.core.runtime.IStatus.ERROR, "test", "диск только для чтения"));
                }
                byte[] written = ((java.io.InputStream) inv.getArgument(0)).readAllBytes();
                if (mdoPersists) {
                    mdoBytes[0] = written;
                }
                return null;
            }).when(mdo).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(),
                any(IProgressMonitor.class));
            when(project.getFile(mdoPath)).thenReturn(mdo);
        }

        String mdoText() {
            return new String(mdoBytes[0], StandardCharsets.UTF_8);
        }

        Map<String, Object> args(boolean dryRun) {
            Map<String, Object> args = new HashMap<>();
            args.put("project", "P"); args.put("path", bslPath);
            args.put("content", "Процедура Old()\nКонецПроцедуры\n\nПроцедура New()\nКонецПроцедуры\n");
            args.put("validate", Boolean.FALSE);
            if (dryRun) {
                args.put("dryRun", Boolean.TRUE);
            }
            return args;
        }

        Map<String, Object> write(boolean dryRun) throws Exception {
            return new WriteModuleTool(runImmediately(), () -> root, mock(BslAstReader.class), null,
                new EditorBuffers(),
                Duration.ofSeconds(5),
                () -> new ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor()).call(args(dryRun));
        }
    }

    @Test
    public void adoptedObjectModule_setsExtended() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_MDO, ""), true);
        Map<String, Object> out = f.write(false);
        assertEquals(Boolean.TRUE, out.get("written"));
        assertEquals("set", out.get("moduleExtended"));
        assertTrue(f.mdoText(), f.mdoText().contains("<objectModule>Extended</objectModule>"));
        assertTrue("признак внутри блока extension: " + f.mdoText(),
            f.mdoText().indexOf("<objectModule>") > f.mdoText().indexOf("<extension"));
    }

    /** Слушатель EDT ставит признак только в модели: подтверждение берётся из файла, а не из ответа записи. */
    @Test
    public void extendedConfirmedByRereadingMdo() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_MDO, ""), false);
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        Map<String, Object> out;
        List<String> warnings;
        try {
            out = f.write(false);
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals("записано, но на диске признака нет", "unconfirmed", out.get("moduleExtended"));
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("Extended") && w.contains("Goods.mdo")));
    }

    @Test
    public void ownObjectModule_doesNotTouchMdo() throws Exception {
        Fixture f = new Fixture(OWN_MDO, true);
        Map<String, Object> out = f.write(false);
        assertEquals(Boolean.TRUE, out.get("written"));
        assertEquals("своему объекту признак не нужен", 0, f.mdoWrites);
        assertFalse(out.containsKey("moduleExtended"));
    }

    @Test
    public void alreadyExtended_noChange() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_MDO, "<objectModule>Extended</objectModule>"), true);
        Map<String, Object> out = f.write(false);
        assertEquals("already", out.get("moduleExtended"));
        assertEquals(0, f.mdoWrites);
    }

    @Test
    public void dryRun_doesNotTouchMdo() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_MDO, ""), true);
        Map<String, Object> out = f.write(true);
        assertEquals(Boolean.FALSE, out.get("written"));
        assertEquals(0, f.mdoWrites);
    }

    private static final String ADOPTED_CONFIGURATION = "<mdclass:Configuration xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" "
        + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
        + "xmlns:mdclassExtension=\"http://g5.1c.ru/v8/dt/metadata/mdclass/extension\" uuid=\"c1\">"
        + "<name>Ext</name><objectBelonging>Adopted</objectBelonging>"
        + "<extension xsi:type=\"mdclassExtension:ConfigurationExtension\">%s</extension></mdclass:Configuration>";

    /** Модули корня конфигурации тоже получают признак. */
    @Test
    public void configurationSessionModule_setsExtended() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_CONFIGURATION, ""), true,
            "src/Configuration/SessionModule.bsl", "src/Configuration/Configuration.mdo");
        Map<String, Object> out = f.write(false);
        assertEquals("set", out.get("moduleExtended"));
        assertTrue(f.mdoText(), f.mdoText().contains("<sessionModule>Extended</sessionModule>"));
    }

    /** Имя признака внешнего соединения не подтверждено образцом: файл не правится, клиент предупреждён. */
    @Test
    public void configurationExternalConnectionModule_unconfirmedAndUntouched() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_CONFIGURATION, ""), true,
            "src/Configuration/ExternalConnectionModule.bsl", "src/Configuration/Configuration.mdo");
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        Map<String, Object> out;
        List<String> warnings;
        try {
            out = f.write(false);
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals("unconfirmed", out.get("moduleExtended"));
        assertEquals(0, f.mdoWrites);
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("externalConnectionModule")));
    }

    /** Заимствованный объект без блока extension: ставить некуда, это не молчаливый успех. */
    @Test
    public void adoptedWithoutExtensionBlock_unconfirmed() throws Exception {
        Fixture f = new Fixture("<mdclass:Catalog xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" uuid=\"u3\">"
            + "<name>Goods</name><objectBelonging>Adopted</objectBelonging></mdclass:Catalog>", true);
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        Map<String, Object> out;
        List<String> warnings;
        try {
            out = f.write(false);
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals("unconfirmed", out.get("moduleExtended"));
        assertEquals(0, f.mdoWrites);
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("extension")));
    }

    /** Модуль записан, а запись .mdo упала: модуль остаётся, ответ говорит unconfirmed. */
    @Test
    public void mdoWriteFails_moduleStaysAndUnconfirmed() throws Exception {
        Fixture f = new Fixture(String.format(ADOPTED_MDO, ""), true);
        f.mdoWriteFails = true;
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        Map<String, Object> out;
        List<String> warnings;
        try {
            out = f.write(false);
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals(Boolean.TRUE, out.get("written"));
        assertEquals("unconfirmed", out.get("moduleExtended"));
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("не поставлен")));
    }
}
