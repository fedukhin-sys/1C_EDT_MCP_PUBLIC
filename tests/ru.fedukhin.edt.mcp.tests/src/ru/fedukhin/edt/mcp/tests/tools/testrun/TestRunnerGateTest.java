package ru.fedukhin.edt.mcp.tests.tools.testrun;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectFactory;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.testrun.internal.IdeModuleScaffolder;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunnerInstaller;

/**
 * Решение контролёра: установка раннера идёт через гейт. Настоящие исполнитель, фабрика и строитель
 * модулей; модель и файловая система не затрагиваются, потому что отказ приходит раньше.
 */
public class TestRunnerGateTest {

    private final IBmModelManager models = mock(IBmModelManager.class);
    private final IProject project = mock(IProject.class);
    private final TestRunnerInstaller.ManagedAppModuleEditor editor = mock(TestRunnerInstaller.ManagedAppModuleEditor.class);

    private TestRunnerInstaller installer(boolean editable) {
        EObject root = mock(EObject.class);
        EditGate gate = new EditGate((p, target, check) -> check.apply("Configuration".equals(target.topFqn()) ? root : null),
            () -> new EditGate.EditingPolicy() {
                @Override public boolean canEdit(EObject o) { return editable; }
                @Override public boolean canDelete(EObject o) { return editable; }
            }, p -> false);
        BmPersistentExecutor executor = new BmPersistentExecutor(models, gate);
        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), new MdObjectRegistry());
        return new TestRunnerInstaller(new IdeModuleScaffolder(executor, factory, null, null, null, 300L), editor);
    }

    @Test
    public void lockedRoot_refusedWithExtensionHint_nothingWritten() throws Exception {
        when(project.getName()).thenReturn("Demo");
        IConfigurationProject v8 = mock(IConfigurationProject.class);
        when(v8.getProject()).thenReturn(project);
        try {
            installer(false).install(v8);
            fail("корень на поддержке обязан дать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("на поддержке"));
            assertTrue(e.getMessage(), e.getMessage().contains("Установите раннер в расширение"));
        }
        verify(models, never()).getGlobalEditingContext();
        verify(editor, never()).appendConfigurationHandler(any());
        verify(editor, never()).appendExtensionHandler(any());
    }

    /** Шов установщика: отказ приходит раньше обращения к модулям. */
    @Test
    public void installer_callsGateFirst() throws Exception {
        TestRunnerInstaller.ModuleScaffolder scaffolder = mock(TestRunnerInstaller.ModuleScaffolder.class);
        org.mockito.Mockito.doThrow(new ToolException("запрет")).when(scaffolder).requireInstallable(project);
        when(project.getName()).thenReturn("Demo");
        IConfigurationProject v8 = mock(IConfigurationProject.class);
        when(v8.getProject()).thenReturn(project);
        try {
            new TestRunnerInstaller(scaffolder, editor).install(v8);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("запрет"));
        }
        verify(scaffolder, never()).exists(any(), any());
        verify(scaffolder, never()).createClientModule(any(), any());
    }

    @Test
    public void editableRoot_gatePasses() throws Exception {
        TestRunnerInstaller.ModuleScaffolder scaffolder = new IdeModuleScaffolder(
            new BmPersistentExecutor(models, new EditGate((p, t, c) -> c.apply(null), () -> null, p -> true)),
            null, null, null, null, 300L);
        scaffolder.requireInstallable(project);
    }
}
