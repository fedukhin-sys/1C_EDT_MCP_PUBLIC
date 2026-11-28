package ru.fedukhin.edt.mcp.tests.tools.quality;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.quality.internal.ProjectBslLint;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ProjectBslLintTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void diagnosesCurrentFileAndRejectsConcurrentChange() throws Exception {
        var root = folder.newFolder().toPath();
        String path = "src/Configuration/SessionModule.bsl";
        var module = root.resolve(path);
        Files.createDirectories(module.getParent());
        byte[] content = "\uFEFFПроцедура Тест()\nКонецПроцедуры;".getBytes(StandardCharsets.UTF_8);
        Files.write(module, content);
        IProject project = mock(IProject.class);
        IFile file = mock(IFile.class);
        when(project.getLocation()).thenReturn(Path.fromOSString(root.toString()));
        when(project.getFile(path)).thenReturn(file);
        when(file.getLocation()).thenReturn(Path.fromOSString(module.toString()));
        when(file.getProjectRelativePath()).thenReturn(new Path(path));
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getContents()).thenAnswer(i -> new ByteArrayInputStream(content));
        when(file.isSynchronized(IResource.DEPTH_ZERO)).thenReturn(true);
        when(file.getModificationStamp()).thenReturn(3L, 3L, 3L, 4L);

        var current = ProjectBslLint.scan(project, List.of(path), "file", Instant.now().plusSeconds(15));
        assertEquals(false, current.get("lintIncomplete"));
        var finding = (Map<?, ?>) ((List<?>) current.get("lint")).get(0);
        assertEquals(path, finding.get("path"));
        assertEquals(2, finding.get("line"));
        assertEquals("emptySessionStatement", finding.get("rule"));

        var changed = ProjectBslLint.scan(project, List.of(path), "file", Instant.now().plusSeconds(15));
        assertEquals(List.of("fileChanged"), changed.get("lintIncompleteReasons"));
        assertEquals(List.of(), changed.get("lint"));
    }

    @Test public void deletedAndOutOfSourceDeltasDoNotMakeProjectIncomplete() throws Exception {
        var project = mock(IProject.class);
        when(project.getLocation()).thenReturn(Path.fromOSString(folder.getRoot().toString()));
        when(project.getFile("src/Removed.bsl")).thenReturn(mock(IFile.class));
        when(project.getFolder("src")).thenReturn(mock(org.eclipse.core.resources.IFolder.class));
        var result = ProjectBslLint.scan(project, List.of("src/Removed.bsl", "scripts/Other.bsl"),
            "project", Instant.now().plusSeconds(5));
        assertEquals(false, result.get("lintIncomplete"));
        assertEquals(0, result.get("lintCheckedModules"));
        verify(project, never()).getFile("scripts/Other.bsl");
    }

    @Test public void expiredBudgetDoesNotReadProject() {
        var project = mock(IProject.class);
        var result = ProjectBslLint.scan(project, null, "project", Instant.EPOCH);
        assertEquals(List.of("deadline"), result.get("lintIncompleteReasons"));
        verify(project, never()).getLocation();
    }
}
