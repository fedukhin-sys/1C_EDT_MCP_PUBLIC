package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.md.AddTabularSectionTool;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;

public class TabularSectionKindsTest {
    @Test public void dataProcessor_accepted() throws Exception {
        var root = mock(IWorkspaceRoot.class);
        var project = mock(IProject.class);
        when(root.getProject("UTDemo")).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        var editor = mock(MdoFileEditor.class);
        var tool = new AddTabularSectionTool(() -> root, editor);
        for (String kind : java.util.List.of("DataProcessor", "Report")) {
            String path = "src/" + kind + "s/Пример/Пример.mdo";
            IFile file = mock(IFile.class);
            when(file.exists()).thenReturn(true);
            when(project.getFile(path)).thenReturn(file);
            var result = (Map<?, ?>) tool.call(Map.of("project","UTDemo", "ownerFqn",kind + ".Пример", "name","Строки"));
            assertEquals(path, result.get("mdoPath"));
            verify(editor).addTabularSection(eq(file), any());
        }
    }
}
