package ru.fedukhin.edt.mcp.tests.tools.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bsl.ReadModuleTool;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;

public class ReadModuleToolTest {

    @Test public void range_returnsLinesAndNext_andKeepsWholeFileHash() throws Exception {
        String text = "один\r\nдва\r\nтри\r\n";
        var root = rootWithModule(text.getBytes(StandardCharsets.UTF_8));
        var tool = new ReadModuleTool(() -> root, buffer(text, false, true));
        var params = args();
        var full = tool.call(params);
        assertEquals(text, full.get("content"));
        params.put("startLine", 2);
        params.put("endLine", 2);
        var page = tool.call(params);
        assertEquals("два\r\n", page.get("content"));
        assertEquals(4, page.get("totalLines"));
        assertEquals(3, page.get("nextStartLine"));
        assertEquals(full.get("sha256"), page.get("sha256"));
        params.put("startLine", 3);
        params.put("endLine", Integer.MAX_VALUE);
        page = tool.call(params);
        assertEquals("три\r\n", page.get("content"));
        org.junit.Assert.assertNull(page.get("nextStartLine"));
    }


    @Test
    public void call_returnsContentAndCharset() throws Exception {
        String content = "Процедура Foo()\n  Сообщить(1);\nКонецПроцедуры\n";
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getContents()).thenReturn(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));

        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/CommonModules/Foo/Module.bsl")).thenReturn(file);

        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P");
        args.put("path", "src/CommonModules/Foo/Module.bsl");
        Map<String, Object> result = new ReadModuleTool(() -> root).call(args);

        assertEquals("P", result.get("project"));
        assertEquals("src/CommonModules/Foo/Module.bsl", result.get("path"));
        assertEquals("UTF-8", result.get("charset"));
        assertEquals(content, result.get("content"));
        assertEquals(4, result.get("lineCount"));
    }

    /**
     * 1С пишет .bsl с BOM. Читая файл как UTF-8, BOM приезжает первым символом контента
     * (U+FEFF) — он ломает всё, что сравнивает или парсит первую строку модуля.
     */
    @Test
    public void call_utf8Bom_isStrippedFromContent() throws Exception {
        String content = "Процедура Foo()\nКонецПроцедуры\n";
        byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, withBom, 0, bom.length);
        System.arraycopy(body, 0, withBom, bom.length, body.length);

        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getContents()).thenReturn(new ByteArrayInputStream(withBom));

        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/CommonModules/Foo/Module.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P");
        args.put("path", "src/CommonModules/Foo/Module.bsl");
        Map<String, Object> result = new ReadModuleTool(() -> root).call(args);

        assertEquals(content, result.get("content"));
        assertEquals("BOM должен быть отмечен отдельным полем, а не приезжать в content",
                Boolean.TRUE, result.get("hasBom"));
    }

    @Test
    public void call_noBom_hasBomIsFalse() throws Exception {
        String content = "Процедура Foo()\nКонецПроцедуры\n";
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getContents()).thenReturn(
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));

        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/CommonModules/Foo/Module.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P");
        args.put("path", "src/CommonModules/Foo/Module.bsl");
        Map<String, Object> result = new ReadModuleTool(() -> root).call(args);

        assertEquals(content, result.get("content"));
        assertEquals(Boolean.FALSE, result.get("hasBom"));
    }

    /** sha256 считается от байтов файла (вместе с BOM), а не от декодированного content. */
    @Test
    public void call_sha256_isOfFileBytes() throws Exception {
        byte[] bytes = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a', 'b'};
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getContents()).thenReturn(new ByteArrayInputStream(bytes));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P");
        args.put("path", "src/M.bsl");
        Map<String, Object> result = new ReadModuleTool(() -> root).call(args);

        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        assertEquals(sb.toString(), result.get("sha256"));
        assertEquals("ab", result.get("content"));
    }

    @Test
    public void call_missingProjectThrows() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(false);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Missing")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "Missing"); args.put("path", "x.bsl");
        try { new ReadModuleTool(() -> root).call(args); fail("expected ToolException"); }
        catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_missingFileThrows() throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(false);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/x.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "src/x.bsl");
        try { new ReadModuleTool(() -> root).call(args); fail("expected ToolException"); }
        catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_nonBslExtensionThrows() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "P"); args.put("path", "Configuration.xml");
        try { new ReadModuleTool(() -> root).call(args); fail("expected ToolException"); }
        catch (ToolException e) { /* ok */ }
    }

    // ------------------------------------------------------------------ T75: буфер редактора

    private static IWorkspaceRoot rootWithModule(byte[] disk) throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/M.bsl"));
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getContents()).thenAnswer(inv -> new ByteArrayInputStream(disk));
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.getFile("src/M.bsl")).thenReturn(file);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);
        return root;
    }

    private static EditorBuffers buffer(String text, boolean dirty, boolean synced) {
        return new EditorBuffers() {
            @Override
            protected java.util.Optional<BufferState> lookup(IFile file) {
                return java.util.Optional.of(new BufferState(text, dirty, synced));
            }
        };
    }

    private static Map<String, Object> args() {
        Map<String, Object> args = new HashMap<>();
        args.put("project", "P");
        args.put("path", "src/M.bsl");
        return args;
    }

    private static String sha(byte[] data) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    @Test
    public void dirtyBuffer_readsBufferText_flagsDirty() throws Exception {
        byte[] disk = "Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        String editorText = "Процедура А()\n\tx = 1;\nКонецПроцедуры\n";
        Map<String, Object> r = new ReadModuleTool(() -> {
            try {
                return rootWithModule(disk);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, buffer(editorText, true, false)).call(args());
        assertEquals(editorText, r.get("content"));
        assertEquals(Boolean.TRUE, r.get("dirtyBuffer"));
        assertEquals(4, r.get("lineCount"));
        assertEquals("хеш файла на диске отдаётся отдельно", sha(disk), r.get("diskSha256"));
    }

    /** Хеш относится к возвращённому тексту: клиент, читавший окно, сверяется с буфером, а не с диском. */
    @Test
    public void expectedHash_comparedToBufferWhenDirty() throws Exception {
        byte[] disk = "Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        String editorText = "Процедура А()\n\tx = 1;\nКонецПроцедуры\n";
        Map<String, Object> r = new ReadModuleTool(() -> {
            try {
                return rootWithModule(disk);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, buffer(editorText, true, false)).call(args());
        assertEquals(sha(editorText.getBytes(StandardCharsets.UTF_8)), r.get("sha256"));
        assertFalse(sha(disk).equals(r.get("sha256")));

        // Хеш из окна нельзя предъявить записи: пока буфер несохранён, отказ из-за редактора; после сохранения
        // (буфер чистый) хеш окна не совпадает с файлом, и отказ уже по expectedHash.
        IWorkspaceRoot root = rootWithModule(disk);
        Map<String, Object> w = args();
        w.put("content", editorText);
        w.put("expectedHash", r.get("sha256"));
        try {
            new ru.fedukhin.edt.mcp.tools.bsl.WriteModuleTool(mock(org.eclipse.core.resources.IWorkspace.class), () -> root,
                new ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader(), null, buffer(editorText, true, false)).call(w);
            fail("несохранённый буфер обязан давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("unsaved changes"));
        }
        try {
            new ru.fedukhin.edt.mcp.tools.bsl.WriteModuleTool(mock(org.eclipse.core.resources.IWorkspace.class), () -> root,
                new ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader(), null, buffer(editorText, false, true)).call(w);
            fail("хеш окна не равен хешу файла");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("expectedHash mismatch"));
        }
    }

    @Test
    public void dirtyBuffer_keepsBomOfDiskFile() throws Exception {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = "Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        byte[] disk = new byte[3 + body.length];
        System.arraycopy(bom, 0, disk, 0, 3);
        System.arraycopy(body, 0, disk, 3, body.length);
        String editorText = "Процедура Б()\nКонецПроцедуры\n";
        Map<String, Object> r = new ReadModuleTool(() -> {
            try {
                return rootWithModule(disk);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, buffer(editorText, true, true)).call(args());
        assertEquals(Boolean.TRUE, r.get("hasBom"));
        assertEquals(editorText, r.get("content"));
    }

    @Test
    public void cleanBuffer_readsDisk_reportsEditorOpen() throws Exception {
        byte[] disk = "Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        Map<String, Object> r = new ReadModuleTool(() -> {
            try {
                return rootWithModule(disk);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, buffer("другое", false, true)).call(args());
        assertEquals("Процедура А()\nКонецПроцедуры\n", r.get("content"));
        assertEquals(Boolean.TRUE, r.get("editorOpen"));
        assertEquals(sha(disk), r.get("sha256"));
        assertFalse(r.containsKey("dirtyBuffer"));
    }

    @Test
    public void noBuffer_hasNoEditorFields() throws Exception {
        byte[] disk = "Процедура А()\nКонецПроцедуры\n".getBytes(StandardCharsets.UTF_8);
        Map<String, Object> r = new ReadModuleTool(() -> {
            try {
                return rootWithModule(disk);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, new EditorBuffers() {
            @Override
            protected java.util.Optional<BufferState> lookup(IFile file) {
                return java.util.Optional.empty();
            }
        }).call(args());
        assertFalse(r.containsKey("editorOpen"));
        assertFalse(r.containsKey("dirtyBuffer"));
    }

    @Test
    public void metadata_isCorrect() {
        ReadModuleTool tool = new ReadModuleTool(() -> mock(IWorkspaceRoot.class));
        assertEquals("read_module", tool.name());
    }

    private static EditorBuffers busyUi() {
        return new EditorBuffers(new ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors() {
            @Override
            protected java.util.Optional<BufferState> probe(IFile file) throws java.util.concurrent.TimeoutException {
                throw new java.util.concurrent.TimeoutException("UI busy");
            }
        });
    }

    /** Чтение при занятом UI не отказывает: текст с диска и предупреждение. */
    @Test
    public void busyUi_readFallsBackToDiskWithWarning() throws Exception {
        String text = "Proc A()\nEnd\n";
        byte[] disk = text.getBytes(StandardCharsets.UTF_8);
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        Map<String, Object> r;
        java.util.List<String> warnings;
        try {
            r = new ReadModuleTool(() -> {
                try {
                    return rootWithModule(disk);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, busyUi()).call(args());
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals(text, r.get("content"));
        assertEquals(sha(disk), r.get("sha256"));
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).contains("с диска"));
    }

    /** Метод записи при занятом UI по-прежнему отказывает. */
    @Test
    public void busyUi_requireSavedStillRefuses() throws Exception {
        IWorkspaceRoot root = rootWithModule(new byte[0]);
        IFile file = root.getProject("P").getFile("src/M.bsl");
        try {
            busyUi().requireSaved(file);
            fail("запись при занятом UI обязана отказывать");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Ничего не записано"));
        }
    }
}
