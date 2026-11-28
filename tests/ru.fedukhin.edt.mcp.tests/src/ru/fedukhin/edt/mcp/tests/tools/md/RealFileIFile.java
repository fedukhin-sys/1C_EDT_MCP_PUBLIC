package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IProgressMonitor;

/**
 * {@link IFile}, который читает и пишет настоящий файл на диске: гонка «чтение, правка, запись»
 * воспроизводится на реальном вводе-выводе, а не на подмене в памяти.
 *
 * <p>Пауза после чтения стоит задержки workspace и BM в живом EDT: на ней окно между чтением и
 * записью гарантированно перекрывается у параллельных вызовов, без неё тест ловил бы гонку
 * через раз.
 */
final class RealFileIFile {

    private RealFileIFile() { }

    static IFile of(Path file, String workspacePath) throws Exception {
        IFile iFile = mock(IFile.class);
        when(iFile.exists()).thenReturn(true);
        when(iFile.getName()).thenReturn(file.getFileName().toString());
        when(iFile.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path(workspacePath));
        when(iFile.getContents()).thenAnswer(inv -> {
            byte[] bytes = Files.readAllBytes(file);
            Thread.sleep(10);
            return new java.io.ByteArrayInputStream(bytes);
        });
        doAnswer(inv -> {
            try (InputStream in = inv.getArgument(0)) {
                Files.write(file, in.readAllBytes());
            }
            return null;
        }).when(iFile).setContents(any(InputStream.class), anyBoolean(), anyBoolean(),
            any(IProgressMonitor.class));
        return iFile;
    }
}
