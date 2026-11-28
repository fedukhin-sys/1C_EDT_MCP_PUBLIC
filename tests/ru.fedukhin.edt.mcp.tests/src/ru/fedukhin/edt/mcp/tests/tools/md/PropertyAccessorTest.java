package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.BasicEMap;
import org.eclipse.emf.common.util.EMap;
import org.junit.Test;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.PropertyAccessor;

public class PropertyAccessorTest {

    private final com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory model =
            com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE;
    private final PropertyAccessor accessor = new PropertyAccessor(null);

    @Test public void extensionRootHasItsOwnVersionAndSynonym() throws Exception {
        var cfg = model.createConfiguration();
        cfg.setObjectBelonging(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        accessor.set(cfg, "Configuration", null, "version", "01.11.2026");
        accessor.set(cfg, "Configuration", null, "synonym", "Расширение");
        accessor.set(cfg, "Configuration", null, "namePrefix", "Проба_");
        assertEquals("Проба_", cfg.getNamePrefix());
        assertEquals("01.11.2026", cfg.getVersion());
        assertEquals("Расширение", cfg.getSynonym().get("ru"));
    }

    @Test public void protectedFieldsDoNotLeakThroughProperties() throws Exception {
        var client = model.createWebSocketClient();
        client.setPassword("test-password");
        var properties = ru.fedukhin.edt.mcp.tools.md.internal.MdScalarProperty.read(client);
        assertFalse(properties.containsKey("password"));
        assertThrows(ToolException.class, () -> accessor.set(client, "WebSocketClient", null, "password", "test"));
        assertThrows(ToolException.class, () -> accessor.set(client, "WebSocketClient", null, "objectBelonging", "Adopted"));
    }

    @Test public void integerConversionChecksRangeBeforeWriting() throws Exception {
        var catalog = model.createCatalog();
        accessor.set(catalog, "Catalog", null, "codeLength", 9);
        assertThrows(ToolException.class, () -> accessor.set(catalog, "Catalog", null, "codeLength", Long.MAX_VALUE));
        assertEquals(9, catalog.getCodeLength());
    }

    @Test public void adoptedScalarUsesEdtExtensionServiceAndKeepsControlledProperty() throws Exception {
        var catalog = model.createCatalog();
        catalog.setObjectBelonging(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        var feature = catalog.eClass().getEStructuralFeature("hierarchical");
        var types = mock(IMdPropertyTypeProvider.class);
        var adopted = mock(IMdAdoptedPropertyAccess.class);
        var projects = mock(IV8ProjectManager.class);
        IProject project = mock(IProject.class);
        var v8 = mock(com._1c.g5.v8.dt.core.platform.IV8Project.class);
        when(projects.getProject(project)).thenReturn(v8);
        var properties = new PropertyAccessor(projects, adopted, types);
        when(types.getPropertyType(catalog, feature, v8.getVersion())).thenReturn(MdPropertyType.CHECKABLE);
        when(adopted.hasPropertyState(catalog, feature,
                com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState.EXTENDED)).thenReturn(true);
        assertThrows(ToolException.class, () -> properties.set(catalog, "Catalog", project, "hierarchical", true));
        verify(adopted, never()).setValue(any(), any(), any(), any());
        when(types.getPropertyType(catalog, feature, v8.getVersion())).thenReturn(MdPropertyType.EXTENSIBLE);
        properties.set(catalog, "Catalog", project, "hierarchical", true);
        verify(adopted).setValue(catalog, feature, MdPropertyType.EXTENSIBLE, true);

        var presentation = catalog.eClass().getEStructuralFeature("listPresentation");
        when(types.getPropertyType(catalog, presentation, v8.getVersion())).thenReturn(MdPropertyType.EXTENSIBLE);
        properties.set(catalog, "Catalog", project, "listPresentation", java.util.Map.of("ru", "Список"));
        assertEquals("Список", catalog.getListPresentation().get("ru"));
        verify(adopted).setPropertyState(catalog, presentation,
                com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState.EXTENDED);
    }

    @Test public void anyBooleanAttribute_set() throws Exception {
        var obj = model.createReport();
        accessor.set(obj, "Report", null, "useStandardCommands", true);
        assertTrue(obj.isUseStandardCommands());
    }

    @Test public void enumLiteral_set() throws Exception {
        var catalog = model.createCatalog();
        accessor.set(catalog, "Catalog", null, "dataLockControlMode", "Managed");
        assertEquals("Managed", catalog.getDataLockControlMode().getLiteral());
        assertThrows(ToolException.class, () -> accessor.set(catalog, "Catalog", null, "dataLockControlMode", "Bad"));
    }

    @Test public void reference_refused() {
        assertThrows(ToolException.class, () -> accessor.set(model.createConfiguration(),
                "Configuration", null, "defaultLanguage", "Language.Other"));
    }

    @Test public void containment_refused() {
        assertThrows(ToolException.class, () -> accessor.set(model.createCatalog(),
                "Catalog", null, "attributes", java.util.List.of()));
    }

    @Test public void configurationRoot_versionVendor() throws Exception {
        var cfg = model.createConfiguration();
        accessor.set(cfg, "Configuration", null, "version", "1.2.3");
        accessor.set(cfg, "Configuration", null, "vendor", "Test");
        assertEquals("1.2.3", cfg.getVersion());
        assertEquals("Test", cfg.getVendor());
    }

    @Test public void sessionMaxAge_preservesLongAndRejectsFraction() throws Exception {
        var service = model.createHTTPService();
        accessor.set(service, "HTTPService", null, "sessionMaxAge", 4_000_000_000L);
        assertEquals(4_000_000_000L, service.getSessionMaxAge());
        assertThrows(ToolException.class, () -> accessor.set(service, "HTTPService", null, "sessionMaxAge", 1.25));
    }

    @Test public void listValidatesAllValuesBeforeReplacing() throws Exception {
        var cfg = model.createConfiguration();
        var purposes = com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.VALUES;
        var values = purposes.stream().map(v -> v.getLiteral()).toList();
        accessor.set(cfg, "Configuration", null, "usePurposes", values);
        assertEquals(purposes, cfg.getUsePurposes());
        assertThrows(ToolException.class, () -> accessor.set(cfg, "Configuration", null, "usePurposes",
                java.util.List.of(values.get(0), "Bad")));
        assertEquals(purposes, cfg.getUsePurposes());
    }

    @Test public void localizedSynonymPreservesOtherLanguages() throws Exception {
        var cfg = model.createConfiguration();
        cfg.getSynonym().put("de", "Alt");
        accessor.set(cfg, "Configuration", null, "synonym", java.util.Map.of("ru", "Новое", "en", "New"));
        assertEquals("New", cfg.getSynonym().get("en"));
        assertEquals("Alt", cfg.getSynonym().get("de"));
    }

    @Test public void scheduledJobRequiresModuleQualifiedMethod() throws Exception {
        var job = model.createScheduledJob();
        accessor.set(job, "ScheduledJob", null, "methodName", "CommonModule.Модуль.Метод");
        assertThrows(ToolException.class, () -> accessor.set(job, "ScheduledJob", null, "methodName", "Модуль.Метод"));
        assertEquals("CommonModule.Модуль.Метод", job.getMethodName());
    }

    @Test
    public void setCommentOnCatalog() throws Exception {
        Catalog cat = mock(Catalog.class);
        IProject project = mock(IProject.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cat, "Catalog", project, "comment", "Hello");
        verify(cat).setComment("Hello");
    }

    /** D4: метод есть, упал сам сеттер: «missing on class» было неправдой и прятало настоящую причину. */
    @Test
    public void setterFailure_reportsCause_notMissingMethod() throws Exception {
        Catalog cat = mock(Catalog.class);
        doThrow(new IllegalStateException("объект вне транзакции")).when(cat).setComment("Hello");
        try {
            new PropertyAccessor(mock(IV8ProjectManager.class)).set(cat, "Catalog", mock(IProject.class), "comment", "Hello");
            fail("сбой сеттера не должен быть успехом");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("объект вне транзакции"));
            assertFalse(e.getMessage(), e.getMessage().contains("missing"));
        }
    }

    /** D4: блокировка BM идёт в контекст редактирования: он откатывает и повторяет задачу сам. */
    @Test(expected = com._1c.g5.v8.bm.core.BmDeadlockDetectedException.class)
    public void bmDeadlock_propagatesForRetry() throws Exception {
        Catalog cat = mock(Catalog.class);
        doThrow(new com._1c.g5.v8.bm.core.BmDeadlockDetectedException()).when(cat).setComment("Hello");
        new PropertyAccessor(mock(IV8ProjectManager.class)).set(cat, "Catalog", mock(IProject.class), "comment", "Hello");
    }

    @Test
    public void setSynonymOnCatalog_writesToEMapWithFallbackLang() throws Exception {
        Catalog cat = mock(Catalog.class);
        EMap<String, String> map = new BasicEMap<>();
        when(cat.getSynonym()).thenReturn(map);
        IProject project = mock(IProject.class);

        // IV8ProjectManager returns null project — falls back to "ru"
        IV8ProjectManager pm = mock(IV8ProjectManager.class);
        when(pm.getProject(project)).thenReturn(null);

        new PropertyAccessor(pm).set(cat, "Catalog", project, "synonym", "Справочник");
        assertEquals("Справочник", map.get("ru"));
    }

    @Test
    public void commonModuleFlagsAcceptBooleanStringsAndEnumLiterals() throws Exception {
        CommonModule module = mock(CommonModule.class);
        PropertyAccessor accessor = new PropertyAccessor(null);
        accessor.set(module, "CommonModule", null, "clientOrdinaryApplication", "true");
        accessor.set(module, "CommonModule", null, "clientManagedApplication", "false");
        verify(module).setClientOrdinaryApplication(true);
        verify(module).setClientManagedApplication(false);
        var reuse = com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse.DURING_SESSION;
        accessor.set(module, "CommonModule", null, "returnValuesReuse", reuse.getLiteral());
        verify(module).setReturnValuesReuse(reuse);
        assertThrows(ToolException.class, () -> accessor.set(module, "CommonModule", null, "server", "truthy"));
        assertThrows(ToolException.class, () -> accessor.set(module, "CommonModule", null, "returnValuesReuse", "x"));
    }

    @Test
    public void setServerOnCommonModule() throws Exception {
        CommonModule cm = mock(CommonModule.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cm, "CommonModule", mock(IProject.class), "server", true);
        verify(cm).setServer(true);
    }

    @Test
    public void setClientOnCommonModule_callsSetClientManagedApplication() throws Exception {
        CommonModule cm = mock(CommonModule.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cm, "CommonModule", mock(IProject.class), "client", true);
        verify(cm).setClientManagedApplication(true);
    }

    @Test
    public void setServerCallsAllowedOnCommonModule_callsSetServerCall() throws Exception {
        CommonModule cm = mock(CommonModule.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cm, "CommonModule", mock(IProject.class), "serverCallsAllowed", false);
        verify(cm).setServerCall(false);
    }

    @Test(expected = ToolException.class)
    public void setServerOnCatalogRejected() throws Exception {
        Catalog cat = mock(Catalog.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cat, "Catalog", mock(IProject.class), "server", true);
    }

    @Test(expected = ToolException.class)
    public void setUnknownPropertyRejected() throws Exception {
        Catalog cat = mock(Catalog.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cat, "Catalog", mock(IProject.class), "frobnicate", "x");
    }

    @Test(expected = ToolException.class)
    public void setCommentWithWrongTypeRejected() throws Exception {
        Catalog cat = mock(Catalog.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cat, "Catalog", mock(IProject.class), "comment", 42);
    }

    @Test(expected = ToolException.class)
    public void setTypeOnAttributeRejected() throws Exception {
        Catalog cat = mock(Catalog.class);
        new PropertyAccessor(mock(IV8ProjectManager.class))
                .set(cat, "Attribute", mock(IProject.class), "type", "String");
    }
}
