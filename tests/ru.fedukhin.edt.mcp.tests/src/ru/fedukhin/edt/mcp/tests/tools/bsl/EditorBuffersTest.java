package ru.fedukhin.edt.mcp.tests.tools.bsl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.jface.text.IDocument;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;
import ru.fedukhin.edt.mcp.tools.md.internal.FileBuffersGateway;

/** T75: состояние буфера редактора; бандла или окна может не быть. */
public class EditorBuffersTest {

    private static final IPath WORKSPACE_PATH = new Path("/P/src/M.bsl");
    private static final IPath DISK_PATH = new Path("C:/ws/P/src/M.bsl");

    private static IFile file() {
        IFile file = mock(IFile.class);
        when(file.getFullPath()).thenReturn(WORKSPACE_PATH);
        when(file.getLocation()).thenReturn(DISK_PATH);
        return file;
    }

    private static ITextFileBuffer buffer(String text, boolean dirty, boolean synced) {
        ITextFileBuffer buffer = mock(ITextFileBuffer.class);
        IDocument document = mock(IDocument.class);
        when(document.get()).thenReturn(text);
        when(buffer.getDocument()).thenReturn(document);
        when(buffer.isDirty()).thenReturn(dirty);
        when(buffer.isSynchronized()).thenReturn(synced);
        return buffer;
    }

    @Test
    public void bundleMissing_returnsEmpty() throws Exception {
        EditorBuffers buffers = new EditorBuffers() {
            @Override
            protected Optional<BufferState> lookup(IFile file) {
                throw new NoClassDefFoundError("org/eclipse/core/filebuffers/FileBuffers");
            }
        };
        assertFalse(buffers.read(file()).isPresent());
    }

    @Test
    public void unexpectedFailure_refusedNotSilent() throws Exception {
        EditorBuffers buffers = new EditorBuffers() {
            @Override
            protected Optional<BufferState> lookup(IFile file) {
                throw new IllegalStateException("менеджер не поднят");
            }
        };
        try {
            buffers.read(file());
            org.junit.Assert.fail("сбой проверки обязан давать отказ, а не молчаливое «буфера нет»");
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("повторите"));
        }
    }

    @Test
    public void noManager_headless_returnsEmpty() throws Exception {
        assertFalse(FileBuffersGateway.read(file(), null).isPresent());
    }

    @Test
    public void noBuffer_returnsEmpty() throws Exception {
        ITextFileBufferManager manager = mock(ITextFileBufferManager.class);
        assertFalse(FileBuffersGateway.read(file(), manager).isPresent());
    }

    @Test
    public void dirtyByLocationKey_detected() throws Exception {
        ITextFileBufferManager manager = mock(ITextFileBufferManager.class);
        when(manager.getTextFileBuffer(WORKSPACE_PATH, LocationKind.IFILE)).thenReturn(null);
        ITextFileBuffer built__ = buffer("правка в окне", true, false);
        when(manager.getTextFileBuffer(DISK_PATH, LocationKind.LOCATION)).thenReturn(built__);
        Optional<BufferState> state = FileBuffersGateway.read(file(), manager);
        assertTrue(state.isPresent());
        assertTrue(state.get().dirty());
        assertFalse(state.get().synchronizedWithDisk());
        assertEquals("правка в окне", state.get().text());
    }

    @Test
    public void dirtyByWorkspaceKey_detected() throws Exception {
        ITextFileBufferManager manager = mock(ITextFileBufferManager.class);
        ITextFileBuffer built__ = buffer("т", true, true);
        when(manager.getTextFileBuffer(WORKSPACE_PATH, LocationKind.IFILE)).thenReturn(built__);
        assertTrue(FileBuffersGateway.read(file(), manager).get().dirty());
    }

    @Test
    public void dirtyBufferWins_overCleanOneUnderOtherKey() throws Exception {
        ITextFileBufferManager manager = mock(ITextFileBufferManager.class);
        ITextFileBuffer clean__ = buffer("чистый", false, true);
        when(manager.getTextFileBuffer(WORKSPACE_PATH, LocationKind.IFILE)).thenReturn(clean__);
        ITextFileBuffer dirty__ = buffer("грязный", true, false);
        when(manager.getTextFileBuffer(DISK_PATH, LocationKind.LOCATION)).thenReturn(dirty__);
        BufferState state = FileBuffersGateway.read(file(), manager).get();
        assertTrue(state.dirty());
        assertEquals("грязный", state.text());
    }

    @Test
    public void cleanBuffer_reportedClean() throws Exception {
        ITextFileBufferManager manager = mock(ITextFileBufferManager.class);
        ITextFileBuffer built__ = buffer("т", false, true);
        when(manager.getTextFileBuffer(WORKSPACE_PATH, LocationKind.IFILE)).thenReturn(built__);
        BufferState state = FileBuffersGateway.read(file(), manager).get();
        assertFalse(state.dirty());
        assertTrue(state.synchronizedWithDisk());
    }

    @Test
    public void fileWithoutLocation_usesWorkspaceKeyOnly() throws Exception {
        IFile file = mock(IFile.class);
        when(file.getFullPath()).thenReturn(WORKSPACE_PATH);
        ITextFileBufferManager manager = mock(ITextFileBufferManager.class);
        ITextFileBuffer built__ = buffer("т", true, true);
        when(manager.getTextFileBuffer(WORKSPACE_PATH, LocationKind.IFILE)).thenReturn(built__);
        assertTrue(FileBuffersGateway.read(file, manager).get().dirty());
    }

    // ------------------------------------------------------------------ редакторы workbench (C1)

    private static OpenEditors.EditorRef reference(IFile file, boolean dirty, String text) {
        return new OpenEditors.EditorRef() {
            @Override
            public IFile file() {
                return file;
            }

            @Override
            public boolean dirty() {
                return dirty;
            }

            @Override
            public String text() {
                return text;
            }
        };
    }

    private static OpenEditors editorsWith(java.util.List<OpenEditors.EditorRef> references) {
        return new OpenEditors() {
            @Override
            protected Optional<BufferState> probe(IFile file) {
                return OpenEditors.scan(references, file);
            }
        };
    }

    /** Редактор BSL не подключён к менеджеру файловых буферов: его правки видит только обход редакторов. */
    @Test
    public void dirtyEditorUnknownToFileBuffers_detectedWithText() throws Exception {
        IFile file = file();
        EditorBuffers buffers = new EditorBuffers(editorsWith(java.util.List.of(
            reference(file(), false, "чужой"), reference(file, true, "текст из окна")))) {
            @Override
            protected Optional<BufferState> lookup(IFile f) {
                return Optional.empty();   // FileBuffers о файле не знает
            }
        };
        BufferState state = buffers.read(file).get();
        assertTrue(state.dirty());
        assertEquals("текст из окна", state.text());
        try {
            buffers.requireSaved(file);
            org.junit.Assert.fail();
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("unsaved changes"));
        }
    }

    @Test
    public void editorOnOtherFile_ignored_cleanEditorReportedClean() throws Exception {
        IFile other = mock(IFile.class);
        when(other.getFullPath()).thenReturn(new Path("/P/src/Other.bsl"));
        assertFalse(OpenEditors.scan(java.util.List.of(reference(other, true, "x")), file()).isPresent());
        BufferState clean = OpenEditors.scan(java.util.List.of(reference(file(), false, "x")), file()).get();
        assertFalse(clean.dirty());
    }

    @Test
    public void dirtyNonTextEditor_dirtyWithoutText() throws Exception {
        OpenEditors.EditorRef reference = reference(file(), true, null);
        BufferState state = OpenEditors.scan(java.util.List.of(reference), file()).get();
        assertTrue(state.dirty());
        assertEquals(null, state.text());
    }

    @Test
    public void openEditors_threeOutcomes() throws Exception {
        OpenEditors timeout = new OpenEditors() {
            @Override
            protected Optional<BufferState> probe(IFile f) throws java.util.concurrent.TimeoutException {
                throw new java.util.concurrent.TimeoutException("занят");
            }
        };
        OpenEditors failing = new OpenEditors() {
            @Override
            protected Optional<BufferState> probe(IFile f) {
                throw new IllegalStateException("окно закрывается");
            }
        };
        OpenEditors noBundle = new OpenEditors() {
            @Override
            protected Optional<BufferState> probe(IFile f) {
                throw new NoClassDefFoundError("org/eclipse/ui/PlatformUI");
            }
        };
        for (OpenEditors editors : new OpenEditors[] {timeout, failing}) {
            try {
                editors.find(file());
                org.junit.Assert.fail("неопределённость обязана давать отказ");
            } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("Ничего не записано"));
            }
        }
        assertFalse(noBundle.find(file()).isPresent());
        Thread.currentThread().interrupt();
        OpenEditors interrupted = new OpenEditors() {
            @Override
            protected Optional<BufferState> probe(IFile f) throws InterruptedException {
                throw new InterruptedException();
            }
        };
        try {
            interrupted.find(file());
            org.junit.Assert.fail();
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
            assertTrue(Thread.interrupted());
        }
    }
}
