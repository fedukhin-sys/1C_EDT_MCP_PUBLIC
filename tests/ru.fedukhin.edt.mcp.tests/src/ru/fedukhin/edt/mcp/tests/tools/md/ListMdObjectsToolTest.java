package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.BasicEMap;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.EList;
import org.junit.Test;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.ListMdObjectsTool;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;

public class ListMdObjectsToolTest {

    @Test
    public void returnsAllCatalogs_whenKindFilterIsCatalog() throws Exception {
        // --- project setup ---
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        // --- BM mocks ---
        IBmModelManager bm = mock(IBmModelManager.class);
        IConfigurationProvider cfgP = mock(IConfigurationProvider.class);
        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = mock(Configuration.class,
                withSettings().extraInterfaces(IBmObject.class));
        Catalog goods = mock(Catalog.class);
        when(goods.getName()).thenReturn("Goods");
        EList<Catalog> catalogs = new BasicEList<>(List.of(goods));
        when(cfg.getCatalogs()).thenReturn(catalogs);
        when(txn.getTopObjectByFqn("Configuration")).thenReturn((IBmObject) cfg);

        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(1);
            task.execute(txn);
            return null;
        }).when(bm).executeReadOnlyTask(eq(project), any());

        // --- invoke ---
        ListMdObjectsTool tool = new ListMdObjectsTool(() -> root, bm, cfgP, new MdObjectRegistry());
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(Map.of("project", "Demo", "kind", "Catalog"));

        // --- assert ---
        List<?> objects = (List<?>) result.get("objects");
        assertEquals(1, objects.size());
        Map<?, ?> entry = (Map<?, ?>) objects.get(0);
        assertEquals("Catalog", entry.get("kind"));
        assertEquals("Goods", entry.get("name"));
        assertEquals("Catalog.Goods", entry.get("fqn"));
    }

    @Test(expected = ToolException.class)
    public void projectNotFoundThrows() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject missing = mock(IProject.class);
        when(missing.exists()).thenReturn(false);
        when(root.getProject("Missing")).thenReturn(missing);

        new ListMdObjectsTool(() -> root, mock(IBmModelManager.class),
                mock(IConfigurationProvider.class), new MdObjectRegistry())
                .call(Map.of("project", "Missing"));
    }

    private static Map<String, Object> callWith(Catalog goods, Map<String, Object> args) throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        IBmModelManager bm = mock(IBmModelManager.class);
        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = mock(Configuration.class, withSettings().extraInterfaces(IBmObject.class));
        Catalog other = mock(Catalog.class);
        when(other.getName()).thenReturn("Services");
        when(cfg.getCatalogs()).thenReturn(new BasicEList<>(List.of(goods, other)));
        when(txn.getTopObjectByFqn("Configuration")).thenReturn((IBmObject) cfg);
        doAnswer(inv -> {
            ((IBmSingleNamespaceTask<?>) inv.getArgument(1)).execute(txn);
            return null;
        }).when(bm).executeReadOnlyTask(eq(project), any());
        ListMdObjectsTool tool = new ListMdObjectsTool(() -> root, bm,
                mock(IConfigurationProvider.class), new MdObjectRegistry());
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(args);
        return result;
    }

    @Test
    public void unknownKind_refused() throws Exception {
        Catalog goods = mock(Catalog.class);
        when(goods.getName()).thenReturn("Goods");
        ToolException ex = assertThrows(ToolException.class,
                () -> callWith(goods, Map.of("project", "Demo", "kind", "Catalogue")));
        assertTrue(ex.getMessage(), ex.getMessage().contains("Catalogue"));
        assertTrue(ex.getMessage(), ex.getMessage().contains("Catalog"));
        assertTrue(ex.getMessage(), ex.getMessage().contains("Document"));
    }

    @Test
    public void kind_caseInsensitive() throws Exception {
        Catalog goods = mock(Catalog.class);
        when(goods.getName()).thenReturn("Goods");
        List<?> objects = (List<?>) callWith(goods, Map.of("project", "Demo", "kind", "cATALOG")).get("objects");
        assertEquals(2, objects.size());
        assertEquals("Catalog", ((Map<?, ?>) objects.get(0)).get("kind"));
    }

    @Test
    public void textFilter_matchesSynonym() throws Exception {
        Catalog goods = mock(Catalog.class);
        when(goods.getName()).thenReturn("Goods");
        EMap<String, String> syn = new BasicEMap<>();
        syn.put("ru", "Номенклатура");
        when(goods.getSynonym()).thenReturn(syn);

        List<?> bySynonym = (List<?>) callWith(goods,
                Map.of("project", "Demo", "kind", "Catalog", "textFilter", "НОМЕНКЛ")).get("objects");
        assertEquals(1, bySynonym.size());
        assertEquals("Goods", ((Map<?, ?>) bySynonym.get(0)).get("name"));

        List<?> byName = (List<?>) callWith(goods,
                Map.of("project", "Demo", "textFilter", "servic")).get("objects");
        assertEquals(1, byName.size());
        assertEquals("Services", ((Map<?, ?>) byName.get(0)).get("name"));
    }

    private static IProject openProject(IWorkspaceRoot root) {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        when(root.getProject("Demo")).thenReturn(project);
        return project;
    }

    /**
     * Живой факт: у проекта внешних объектов без единого объекта нет папок src/External*, он шёл по маршруту
     * конфигурации, провайдер отдавал Configuration базового проекта, и toTransactionObject падал
     * BmAssertionException (41 запись ERROR за 2 минуты).
     */
    @Test
    @SuppressWarnings("unchecked")
    public void emptyExternalProject_doesNotTouchBm() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = openProject(root);
        IBmModelManager bm = mock(IBmModelManager.class);
        ListMdObjectsTool tool = new ListMdObjectsTool(() -> root, bm, mock(IConfigurationProvider.class),
            new MdObjectRegistry(), p -> true);

        Map<String, Object> out = (Map<String, Object>) tool.call(Map.of("project", "Demo"));

        assertEquals(List.of(), out.get("objects"));
        verify(bm, never()).executeReadOnlyTask(eq(project), any());
    }

    /** Живой факт: {@code this.platform} null, пока BM не поднят. Отказ, а не NPE и ERROR в журнале. */
    @Test
    public void bmNotStarted_understandableRefusal() {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = openProject(root);
        IBmModelManager bm = mock(IBmModelManager.class);
        when(bm.executeReadOnlyTask(eq(project), any())).thenThrow(new NullPointerException("this.platform is null"));
        ListMdObjectsTool tool = new ListMdObjectsTool(() -> root, bm, mock(IConfigurationProvider.class),
            new MdObjectRegistry());
        try {
            tool.call(Map.of("project", "Demo"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ещё не готов"));
            assertTrue(e.getMessage(), e.getMessage().contains("Demo"));
        }
    }

    @Test
    public void inactiveNamespaceInsideTask_understandableRefusal() {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = openProject(root);
        IBmModelManager bm = mock(IBmModelManager.class);
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Configuration")).thenThrow(new IllegalStateException("The namespace 'Demo' is inactive"));
        doAnswer(inv -> ((IBmSingleNamespaceTask<?>) inv.getArgument(1)).execute(txn))
            .when(bm).executeReadOnlyTask(eq(project), any());
        ListMdObjectsTool tool = new ListMdObjectsTool(() -> root, bm, mock(IConfigurationProvider.class),
            new MdObjectRegistry());
        try {
            tool.call(Map.of("project", "Demo"));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ещё не готов"));
        }
    }

    /** Наш собственный NPE внутри задачи — дефект: он обязан дойти до журнала, а не притвориться неготовностью. */
    @Test(expected = NullPointerException.class)
    public void ownFailureInsideTask_notDisguised() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = openProject(root);
        IBmModelManager bm = mock(IBmModelManager.class);
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Configuration")).thenThrow(new NullPointerException("дефект"));
        doAnswer(inv -> ((IBmSingleNamespaceTask<?>) inv.getArgument(1)).execute(txn))
            .when(bm).executeReadOnlyTask(eq(project), any());
        new ListMdObjectsTool(() -> root, bm, mock(IConfigurationProvider.class), new MdObjectRegistry())
            .call(Map.of("project", "Demo"));
    }

    private void assertRethrown(RuntimeException failure) {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = openProject(root);
        IBmModelManager bm = mock(IBmModelManager.class);
        when(bm.executeReadOnlyTask(eq(project), any())).thenThrow(failure);
        ListMdObjectsTool tool = new ListMdObjectsTool(() -> root, bm, mock(IConfigurationProvider.class),
            new MdObjectRegistry());
        try {
            tool.call(Map.of("project", "Demo"));
            fail("ожидалось исходное исключение");
        } catch (ToolException e) {
            fail("настоящая ошибка выдана за неготовность: " + e.getMessage());
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }
    }

    /** До входа в задачу не всякий сбой значит «не готов»: настоящая ошибка и отмена идут как есть. */
    @Test
    public void realFailureBeforeTask_notDisguisedAsNotReady() {
        assertRethrown(new IllegalArgumentException("проект не найден"));
        assertRethrown(new org.eclipse.core.runtime.OperationCanceledException());
    }

    /** BmAssertionException про чужое пространство имён — дефект вызова, а не неготовность модели. */
    @Test(expected = IllegalStateException.class)
    public void foreignNamespaceInsideTask_notDisguised() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = openProject(root);
        IBmModelManager bm = mock(IBmModelManager.class);
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Configuration"))
            .thenThrow(new IllegalStateException("The object belongs to namespace 'A' whereas the transaction is bound to namespace 'B'"));
        doAnswer(inv -> ((IBmSingleNamespaceTask<?>) inv.getArgument(1)).execute(txn))
            .when(bm).executeReadOnlyTask(eq(project), any());
        new ListMdObjectsTool(() -> root, bm, mock(IConfigurationProvider.class), new MdObjectRegistry())
            .call(Map.of("project", "Demo"));
    }
}
