package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Optional;
import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.text.IDocument;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;

/**
 * Единственное место, где используются классы {@code org.eclipse.core.filebuffers}: бандл подключён
 * необязательно, и загрузка этого класса без него даёт {@link LinkageError}, которую ловит
 * {@link EditorBuffers}.
 *
 * <p>Менеджер только ищет уже открытые буферы ({@code getTextFileBuffer}), новых не создаёт и не
 * подключается к файлу, поэтому вызов безопасен из любого потока и UI не блокирует. Буфер ищется
 * по обоим ключам: открытый через {@code IFileEditorInput} лежит под {@code IFILE}-путём
 * workspace, открытый как внешний файл под {@code LOCATION}-путём на диске; несохранённые правки
 * хотя бы в одном из них считаются правками файла.
 */
public final class FileBuffersGateway {

    private FileBuffersGateway() {
    }

    /** Буфер файла по менеджеру платформы; нет менеджера (окна нет): {@code empty}. */
    public static Optional<BufferState> read(IFile file) {
        return read(file, FileBuffers.getTextFileBufferManager());
    }

    /** Поиск по обоим ключам в данном менеджере; несохранённый буфер важнее чистого. */
    public static Optional<BufferState> read(IFile file, ITextFileBufferManager manager) {
        if (manager == null) {
            return Optional.empty();
        }
        BufferState clean = null;
        for (int i = 0; i < 2; i++) {
            IPath path = i == 0 ? file.getFullPath() : file.getLocation();
            if (path == null) {
                continue;
            }
            ITextFileBuffer buffer = manager.getTextFileBuffer(path, i == 0 ? LocationKind.IFILE : LocationKind.LOCATION);
            if (buffer == null) {
                continue;
            }
            BufferState state = stateOf(buffer);
            if (state.dirty()) {
                return Optional.of(state);
            }
            if (clean == null) {
                clean = state;
            }
        }
        return Optional.ofNullable(clean);
    }

    static java.util.List<String> dirtySources(java.util.List<org.eclipse.core.resources.IProject> scope) {
        var paths = new java.util.TreeSet<String>();
        var manager = FileBuffers.getTextFileBufferManager();
        if (manager == null) return java.util.List.of();
        for (var buffer : manager.getFileBuffers()) {
            if (!buffer.isDirty() || buffer.getLocation() == null) continue;
            for (var project : scope) {
                var src = project.getFolder("src");
                for (var prefix : new IPath[] {src.getFullPath(), src.getLocation()}) {
                    if (prefix != null && prefix.isPrefixOf(buffer.getLocation())) {
                        paths.add(src.getFullPath().append(buffer.getLocation().removeFirstSegments(prefix.segmentCount())).toPortableString());
                    }
                }
            }
        }
        return java.util.List.copyOf(paths);
    }

    private static BufferState stateOf(ITextFileBuffer buffer) {
        IDocument document = buffer.getDocument();
        return new BufferState(document == null ? "" : document.get(), buffer.isDirty(), buffer.isSynchronized());
    }
}
