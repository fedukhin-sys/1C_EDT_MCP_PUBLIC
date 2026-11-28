package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.util.Map;
import org.eclipse.core.resources.*;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.AddFormAttributeTool;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

public class AddFormAttributeToolTest {
    @Test public void commonForm_accepted() throws Exception {
        var root = mock(IWorkspaceRoot.class);
        var project = mock(IProject.class);
        var layout = mock(IFile.class);
        var editor = mock(FormFileEditor.class);
        when(root.getProject("Demo")).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getFile("src/CommonForms/F/Form.form")).thenReturn(layout);
        when(layout.exists()).thenReturn(true);
        var result = (Map<?, ?>) new AddFormAttributeTool(() -> root, editor).call(Map.of(
                "project", "Demo", "formFqn", "CommonForm.F", "name", "Флаг", "type", "Boolean"));
        assertEquals("src/CommonForms/F/Form.form", result.get("formPath"));
    }

    @Test public void businessProcess_pathCorrect() {
        var root = mock(IWorkspaceRoot.class);
        var project = mock(IProject.class);
        when(root.getProject("Demo")).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getFile(anyString())).thenReturn(mock(IFile.class));
        var tool = new AddFormAttributeTool(() -> root, mock(FormFileEditor.class));
        var error = assertThrows(ToolException.class, () -> tool.call(Map.of("project", "Demo",
            "formFqn", "BusinessProcess.Работа.Form.Форма", "name", "Параметр", "type", "Boolean")));
        assertTrue(error.getMessage(), error.getMessage().contains("src/BusinessProcesses/Работа/Forms/Форма/Form.form"));
    }
}
