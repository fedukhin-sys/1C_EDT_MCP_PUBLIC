package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.EList;
import org.junit.Test;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.SetMdPropertyTool;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectLocator;
import ru.fedukhin.edt.mcp.tools.md.internal.PropertyAccessor;

public class SetMdPropertyToolTest {

    /** Отказ гейта приходит раньше пишущей транзакции: задача не запускается. */
    @Test
    public void lockedObject_refusedBeforeTransaction() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        org.mockito.Mockito.doThrow(new ru.fedukhin.edt.mcp.core.api.ToolException("на поддержке"))
            .when(executor).requireEditable(project, "Catalog.Goods");
        SetMdPropertyTool tool = new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(),
            new PropertyAccessor(mock(IV8ProjectManager.class)));
        try {
            tool.call(Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "comment", "value", "x"));
            org.junit.Assert.fail("объект на поддержке обязан дать отказ");
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
            assertEquals("на поддержке", e.getMessage());
        }
        org.mockito.Mockito.verify(executor, org.mockito.Mockito.never()).execute(any(), any(), any());
    }

    @Test
    public void setCommentOnCatalog_callsAccessorWithParent() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        Catalog catalog = mock(Catalog.class, withSettings().extraInterfaces(IBmObject.class));

        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Catalog.Goods")).thenReturn((IBmObject) catalog);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        PropertyAccessor accessor = new PropertyAccessor(mock(IV8ProjectManager.class));
        SetMdPropertyTool tool = new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(), accessor);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "comment", "value", "My comment"));

        assertEquals("Catalog.Goods", result.get("fqn"));
        assertEquals("comment", result.get("property"));
        assertEquals("My comment", result.get("value"));
        verify(catalog).setComment("My comment");
    }

    @Test
    public void setCommentOnAttribute_viaParsedPath() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        CatalogAttribute attr = mock(CatalogAttribute.class);
        when(attr.getName()).thenReturn("Code");

        EList<CatalogAttribute> attrs = new BasicEList<>(java.util.List.of(attr));
        Catalog catalog = mock(Catalog.class, withSettings().extraInterfaces(IBmObject.class));
        when(catalog.getAttributes()).thenReturn(attrs);

        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Catalog.Goods")).thenReturn((IBmObject) catalog);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        PropertyAccessor accessor = new PropertyAccessor(mock(IV8ProjectManager.class));
        SetMdPropertyTool tool = new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(), accessor);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(Map.of(
                "project", "Demo",
                "fqn", "Catalog.Goods",
                "path", "Attributes/Code",
                "property", "comment",
                "value", "attr comment"));

        assertEquals("Catalog.Goods", result.get("fqn"));
        assertEquals("Attributes/Code", result.get("path"));
        verify(attr).setComment("attr comment");
    }

    @Test(expected = ToolException.class)
    public void whitelistViolation_surfacesAsToolException() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        Catalog catalog = mock(Catalog.class, withSettings().extraInterfaces(IBmObject.class));

        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Catalog.Goods")).thenReturn((IBmObject) catalog);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        PropertyAccessor accessor = new PropertyAccessor(mock(IV8ProjectManager.class));
        SetMdPropertyTool tool = new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(), accessor);

        // "server" is not whitelisted for Catalog kind — should throw ToolException
        tool.call(Map.of("project", "Demo", "fqn", "Catalog.Goods",
                "property", "server", "value", true));
    }

    @Test
    public void bmNotReady_understandableRefusal() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        when(executor.execute(eq(project), any(), any()))
            .thenThrow(new IllegalStateException("The namespace 'Demo' is inactive"));
        SetMdPropertyTool tool = new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(),
            new PropertyAccessor(mock(IV8ProjectManager.class)));
        try {
            tool.call(Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "comment", "value", "x"));
            org.junit.Assert.fail("ожидался отказ");
        } catch (ToolException e) {
            org.junit.Assert.assertTrue(e.getMessage(), e.getMessage().contains("ещё не готов"));
        }
    }

    private SetMdPropertyTool toolThrowing(RuntimeException failure) {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        when(executor.execute(eq(project), any(), any())).thenThrow(failure);
        return new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(),
            new PropertyAccessor(mock(IV8ProjectManager.class)));
    }

    @Test
    public void npeBeforeTask_understandableRefusal() throws Exception {
        try {
            toolThrowing(new NullPointerException("this.platform is null"))
                .call(Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "comment", "value", "x"));
            org.junit.Assert.fail("ожидался отказ");
        } catch (ToolException e) {
            org.junit.Assert.assertTrue(e.getMessage(), e.getMessage().contains("ещё не готов"));
        }
    }

    @Test
    public void realFailureBeforeTask_notDisguisedAsNotReady() throws Exception {
        IllegalArgumentException failure = new IllegalArgumentException("нет проекта");
        try {
            toolThrowing(failure)
                .call(Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "comment", "value", "x"));
            org.junit.Assert.fail("ожидалось исходное исключение");
        } catch (ToolException e) {
            org.junit.Assert.fail("настоящая ошибка выдана за неготовность: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            org.junit.Assert.assertSame(failure, e);
        }
    }

    // ---------------- T97 (A31): заимствованный объект ----------------

    private Catalog adoptedCatalog(IProject[] projectOut, BmPersistentExecutor[] executorOut, SetMdPropertyTool[] toolOut)
            throws Exception {
        return adoptedCatalog(projectOut, executorOut, toolOut, new PropertyAccessor(mock(IV8ProjectManager.class)));
    }

    private Catalog adoptedCatalog(IProject[] projectOut, BmPersistentExecutor[] executorOut, SetMdPropertyTool[] toolOut,
                                   PropertyAccessor accessor) throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        Catalog catalog = mock(Catalog.class, withSettings().extraInterfaces(IBmObject.class));
        when(catalog.getObjectBelonging()).thenReturn(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Catalog.Goods")).thenReturn((IBmObject) catalog);
        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());
        toolOut[0] = new SetMdPropertyTool(() -> root, executor, new MdObjectLocator(), accessor);
        projectOut[0] = project;
        executorOut[0] = executor;
        return catalog;
    }

    @Test
    public void adoptedObject_nativeProperty_refused() throws Exception {
        SetMdPropertyTool[] tool = new SetMdPropertyTool[1];
        Catalog catalog = adoptedCatalog(new IProject[1], new BmPersistentExecutor[1], tool);
        try {
            tool[0].call(Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "synonym", "value", "Товары"));
            org.junit.Assert.fail("свойство заимствованного объекта: отказ, а не ложный успех");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("adopted from the main configuration"));
            assertTrue("отказ называет, что потеря подтверждена: " + e.getMessage(), e.getMessage().contains("confirmed"));
        }
        verify(catalog, never()).getSynonym();
        verify(catalog, never()).setComment(any());
    }

    @Test
    public void adoptedObject_comment_stillWritten() throws Exception {
        SetMdPropertyTool[] tool = new SetMdPropertyTool[1];
        Catalog catalog = adoptedCatalog(new IProject[1], new BmPersistentExecutor[1], tool);
        tool[0].call(Map.of("project", "Demo", "fqn", "Catalog.Goods", "property", "comment", "value", "заметка"));
        verify(catalog).setComment("заметка");
    }

    @Test
    public void adoptedObject_unconfirmedProperty_warnsNotRefuses() throws Exception {
        Catalog catalog = mock(Catalog.class);
        when(catalog.getObjectBelonging()).thenReturn(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);

        String warning = SetMdPropertyTool.checkAdopted(catalog, "hierarchical", "Catalog.Goods");

        assertTrue(String.valueOf(warning), warning.contains("check property 'hierarchical' after export"));
        assertNull("comment подтверждён: без предупреждения", SetMdPropertyTool.checkAdopted(catalog, "comment", "Catalog.Goods"));
        try {
            SetMdPropertyTool.checkAdopted(catalog, "synonym", "Catalog.Goods");
            org.junit.Assert.fail("synonym теряется подтверждённо: отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("confirmed"));
        }
    }

    @Test
    public void nativeObject_anyProperty_noWarning() throws Exception {
        Catalog catalog = mock(Catalog.class);
        when(catalog.getObjectBelonging()).thenReturn(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.NATIVE);
        assertNull(SetMdPropertyTool.checkAdopted(catalog, "synonym", "Catalog.Goods"));
    }
}
