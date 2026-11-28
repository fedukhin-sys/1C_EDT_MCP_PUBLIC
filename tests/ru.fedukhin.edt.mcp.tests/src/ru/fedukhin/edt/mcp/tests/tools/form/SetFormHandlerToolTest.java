package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.form.SetFormHandlerTool;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;

/** T75: модуль формы с несохранёнными правками в редакторе не перезаписывается. */
public class SetFormHandlerToolTest {

    private static final String MODULE = "src/Catalogs/X/Forms/Y/Module.bsl";

    private static EditorBuffers buffers(AtomicInteger asked, int cleanAnswers) {
        return new EditorBuffers() {
            @Override
            protected Optional<BufferState> lookup(IFile file) {
                return Optional.of(new BufferState("окно", asked.getAndIncrement() >= cleanAnswers, false));
            }
        };
    }

    private static IWorkspaceRoot root() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IFile form = mock(IFile.class);
        when(form.exists()).thenReturn(true);
        when(project.getFile("src/Catalogs/X/Forms/Y/Form.form")).thenReturn(form);
        IFile module = mock(IFile.class);
        when(module.exists()).thenReturn(true);
        when(module.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/" + MODULE));
        when(project.getFile(MODULE)).thenReturn(module);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("P")).thenReturn(project);
        return root;
    }

    private static Map<String, Object> args() {
        Map<String, Object> a = new HashMap<>();
        a.put("project", "P");
        a.put("formFqn", "Catalog.X.Form.Y");
        a.put("event", "OnOpen");
        a.put("handlerName", "ПриОткрытии");
        return a;
    }

    @Test
    public void generateStubFalseOnlyBindsTheForm() throws Exception {
        var editor = mock(FormFileEditor.class);
        var args = args();
        args.put("generateStub", false);
        var asked = new AtomicInteger();
        var tool = new SetFormHandlerTool(SetFormHandlerToolTest::root, editor, buffers(asked, 0));
        var result = (Map<?, ?>) tool.call(args);
        assertTrue(Boolean.FALSE.equals(result.get("stubAdded")));
        assertTrue(asked.get() == 0);
        verify(editor).setHandler(any(IFile.class), any(FormFileEditor.HandlerSpec.class));
    }

    @Test
    public void stubPlacedInNamedRegionWithCrlfAndBom() {
        String source = "\uFEFF#Область Public\r\n#КонецОбласти\r\n#Область События\r\n#КонецОбласти\r\n";
        String stub = "Процедура ПриОткрытии()\r\nКонецПроцедуры\r\n";
        String result = ru.fedukhin.edt.mcp.core.api.BslMethodInsertion.insertMethod(source, stub, "\r\n", "События");
        assertTrue(result.startsWith(source.substring(0, source.lastIndexOf("#КонецОбласти"))));
        assertTrue(result.endsWith(stub + "\r\n#КонецОбласти\r\n"));
    }

    @Test
    public void dirtyFormModuleEditor_refusedBeforeBinding() throws Exception {
        FormFileEditor editor = mock(FormFileEditor.class);
        IWorkspaceRoot root = root();
        try {
            new SetFormHandlerTool(() -> root, editor, buffers(new AtomicInteger(), 0)).call(args());
            fail("модуль формы с несохранёнными правками обязан давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(MODULE));
            assertTrue(e.getMessage(), e.getMessage().contains("Nothing was written"));
        }
        verify(editor, never()).setHandler(any(IFile.class), any(FormFileEditor.HandlerSpec.class));
    }

    /** Редактор изменился между проверкой и записью заглушки: привязка уже есть, об этом сказано прямо. */
    @Test
    public void editorDirtyAfterBinding_messageSaysBindingWritten() throws Exception {
        FormFileEditor editor = mock(FormFileEditor.class);
        IWorkspaceRoot root = root();
        try {
            new SetFormHandlerTool(() -> root, editor, buffers(new AtomicInteger(), 1)).call(args());
            fail("правка в окне появилась после привязки");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("form binding is already written"));
            assertTrue(e.getMessage(), !e.getMessage().contains("Nothing was written"));
        }
        verify(editor).setHandler(any(IFile.class), any(FormFileEditor.HandlerSpec.class));
    }
}
