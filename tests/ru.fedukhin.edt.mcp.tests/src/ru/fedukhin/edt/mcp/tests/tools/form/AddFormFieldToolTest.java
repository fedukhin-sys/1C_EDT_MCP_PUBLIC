package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.form.AddFormFieldTool;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;

public class AddFormFieldToolTest {
    @Test public void modelSynced_false_whenItemNotInBm() throws Exception {
        var root = mock(IWorkspaceRoot.class);
        var project = mock(IProject.class);
        var file = mock(IFile.class);
        when(root.getProject("Demo")).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getFile("src/CommonForms/Selector/Form.form")).thenReturn(file);
        when(file.exists()).thenReturn(true);
        var editor = spy(new FormFileEditor(GetFormToolTest.modelWithField(project)));
        doNothing().when(editor).addField(eq(file), any());
        var tool = new AddFormFieldTool(() -> root, editor);
        var args = new java.util.HashMap<String, Object>(Map.of("project", "Demo", "formFqn",
                "CommonForm.Selector", "name", "OnlyOnDisk", "dataPath", "Value"));
        var missing = (Map<?, ?>) tool.call(args);
        assertEquals(false, missing.get("modelSynced"));
        assertEquals(true, missing.get("modelReloadRequired"));
        args.put("name", "ModelField");
        var present = (Map<?, ?>) tool.call(args);
        assertEquals(true, present.get("modelSynced"));
        assertFalse(present.containsKey("modelReloadRequired"));
        doReturn(new FormFileEditor.ButtonResult("Form.Command.Action", "UsualButton")).when(editor).addButton(eq(file), any());
        var button = new ru.fedukhin.edt.mcp.tools.form.AddFormButtonTool(() -> root, editor);
        var addedButton = (Map<?, ?>) button.call(Map.of("project", "Demo", "formFqn", "CommonForm.Selector",
                "name", "Action", "commandName", "Action"));
        assertEquals(true, addedButton.get("modelSynced"));
        doNothing().when(editor).addTable(eq(file), any());
        var table = new ru.fedukhin.edt.mcp.tools.form.AddFormTableTool(() -> root, editor);
        var addedTable = (Map<?, ?>) table.call(Map.of("project", "Demo", "formFqn", "CommonForm.Selector",
                "name", "Rows", "dataPath", "Object.Rows"));
        assertEquals(true, addedTable.get("modelSynced"));
    }
}
