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
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.junit.Test;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.GetMdObjectTool;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import ru.fedukhin.edt.mcp.tools.md.internal.AttributeReader;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectLocator;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.md.internal.TypeStringFormatter;

public class GetMdObjectToolTest {

    @Test public void configurationRootReturnsVersionVendorAndTranslations() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        var cfg = MdClassFactory.eINSTANCE.createConfiguration();
        cfg.setName("Demo");
        cfg.setVersion("1.2");
        cfg.setVendor("Поставщик");
        cfg.getSynonym().put("ru", "Демо");
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Configuration")).thenReturn((IBmObject) cfg);
        var tool = makeToolWithBm(mock(IBmModelManager.class), txn, project, root);
        var result = (Map<?, ?>) tool.call(Map.of("project", "Demo", "fqn", "Configuration"));
        var properties = (Map<?, ?>) result.get("properties");
        assertEquals("1.2", properties.get("version"));
        assertEquals("Поставщик", properties.get("vendor"));
        assertEquals(Map.of("ru", "Демо"), properties.get("synonym"));
        assertEquals("Демо", result.get("synonym"));
    }

    @Test public void externalOwnersExposeNamedAttributes() {
        var factory = MdClassFactory.eINSTANCE;
        var report = factory.createExternalReport();
        var reportField = factory.createReportAttribute();
        reportField.setName("Период");
        report.getAttributes().add(reportField);
        var processor = factory.createExternalDataProcessor();
        var processorField = factory.createDataProcessorAttribute();
        processorField.setName("Источник");
        processor.getAttributes().add(processorField);
        assertEquals("Период", AttributeReader.readAll(report, "ExternalReport", null).get(0).get("name"));
        assertEquals("Источник", AttributeReader.readAll(processor, "ExternalDataProcessor", null).get(0).get("name"));
    }

    private GetMdObjectTool makeToolWithBm(IBmModelManager bm, IBmTransaction txn,
                                           IProject project, IWorkspaceRoot root) {
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(1);
            task.execute(txn);
            return null;
        }).when(bm).executeReadOnlyTask(eq(project), any());
        return new GetMdObjectTool(() -> root, bm,
                mock(IConfigurationProvider.class),
                mock(IV8ProjectManager.class),
                new MdObjectLocator(),
                new MdObjectRegistry(),
                new TypeStringFormatter());
    }

    /**
     * Если BM-задача не отработала (например, движок не выполнил read-only task), result[0]
     * оставался null и инструмент молча возвращал null вместо объекта — клиент получал
     * пустой ответ без объяснения. Должна быть внятная ошибка.
     */
    @Test
    public void bmTaskDidNotRun_throwsToolExceptionInsteadOfReturningNull() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        // executeReadOnlyTask — void-мок: задачу не выполняет, result[0] остаётся null.
        IBmModelManager bm = mock(IBmModelManager.class);
        GetMdObjectTool tool = new GetMdObjectTool(() -> root, bm,
                mock(IConfigurationProvider.class),
                mock(IV8ProjectManager.class),
                new MdObjectLocator(),
                new MdObjectRegistry(),
                new TypeStringFormatter());

        try {
            Object res = tool.call(Map.of("project", "Demo", "fqn", "Catalog.Goods"));
            fail("ожидался ToolException, вернулось: " + res);
        } catch (ToolException e) {
            assertTrue("сообщение должно называть fqn, было: " + e.getMessage(),
                    e.getMessage().contains("Catalog.Goods"));
        }
    }

    @Test
    public void commonModuleShowsFlagsAndReuseLiteral() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        var module = mock(com._1c.g5.v8.dt.metadata.mdclass.CommonModule.class,
                withSettings().extraInterfaces(IBmObject.class));
        when(module.getName()).thenReturn("Tests");
        when(module.isClientOrdinaryApplication()).thenReturn(true);
        when(module.isClientManagedApplication()).thenReturn(true);
        when(module.isServerCall()).thenReturn(true);
        var reuse = com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse.DURING_REQUEST;
        when(module.getReturnValuesReuse()).thenReturn(reuse);
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("CommonModule.Tests")).thenReturn((IBmObject) module);
        var tool = makeToolWithBm(mock(IBmModelManager.class), txn, project, root);
        var result = (Map<?, ?>) tool.call(Map.of("project", "Demo", "fqn", "CommonModule.Tests"));
        var properties = (Map<?, ?>) result.get("properties");
        assertEquals(true, properties.get("clientOrdinaryApplication"));
        assertEquals(properties.get("client"), properties.get("clientManagedApplication"));
        assertEquals(properties.get("serverCallsAllowed"), properties.get("serverCall"));
        assertEquals(reuse.getLiteral(), properties.get("returnValuesReuse"));
    }

    @Test
    public void happyPath_catalogWithOneAttribute() throws Exception {
        // Setup project
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        // Setup Catalog mock
        Catalog catalog = mock(Catalog.class, withSettings().extraInterfaces(IBmObject.class));
        when(catalog.getName()).thenReturn("Goods");
        EMap<String, String> synonymMap = new BasicEMap<>();
        synonymMap.put("ru", "Товары");
        when(catalog.getSynonym()).thenReturn(synonymMap);
        when(catalog.getComment()).thenReturn("Test catalog");

        // Setup CatalogAttribute
        CatalogAttribute attr = mock(CatalogAttribute.class);
        when(attr.getName()).thenReturn("Article");
        when(attr.getSynonym()).thenReturn(new BasicEMap<>());
        when(attr.getComment()).thenReturn("");
        EList<CatalogAttribute> attrs = new BasicEList<>(List.of(attr));
        when(catalog.getAttributes()).thenReturn(attrs);

        // Setup BM
        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Catalog.Goods")).thenReturn((IBmObject) catalog);

        IBmModelManager bm = mock(IBmModelManager.class);
        GetMdObjectTool tool = makeToolWithBm(bm, txn, project, root);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "fqn", "Catalog.Goods"));

        assertEquals("Catalog", result.get("kind"));
        assertEquals("Goods", result.get("name"));
        assertEquals("Catalog.Goods", result.get("fqn"));
        assertEquals("Товары", result.get("synonym"));
        assertEquals("Test catalog", result.get("comment"));
        assertNotNull(result.get("attributes"));
        List<?> attrList = (List<?>) result.get("attributes");
        assertEquals(1, attrList.size());
        Map<?, ?> attrEntry = (Map<?, ?>) attrList.get(0);
        assertEquals("Article", attrEntry.get("name"));
        assertEquals("Attribute", attrEntry.get("role"));
    }

    @Test(expected = ToolException.class)
    public void fqnNotFound_throwsToolException() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        IBmTransaction txn = mock(IBmTransaction.class);
        when(txn.getTopObjectByFqn("Catalog.Missing")).thenReturn(null);

        IBmModelManager bm = mock(IBmModelManager.class);
        GetMdObjectTool tool = makeToolWithBm(bm, txn, project, root);

        tool.call(Map.of("project", "Demo", "fqn", "Catalog.Missing"));
    }
}
