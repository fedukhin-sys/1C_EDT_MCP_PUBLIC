package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import java.util.HashMap;
import java.util.Map;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.emf.common.util.BasicEList;
import org.junit.Test;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.CreateMdObjectTool;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectFactory;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.md.internal.ModuleFileBootstrap;

public class CreateMdObjectToolTest {

    private final MdObjectRegistry registry = new MdObjectRegistry();

    /** Настоящие EMF-объекты, а файловая система и транзакция заменены для теста. */
    private Configuration createWithoutEdtFactory(String kind, Map<String, Object> options) throws Exception {
        IProject project = makeProjectWithModuleFs("Probe");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = MdClassFactory.eINSTANCE.createConfiguration();
        when(txn.getTopObjectByFqn("Configuration")).thenReturn((IBmObject) cfg);
        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> inv.<IBmSingleNamespaceTask<?>>getArgument(2).execute(txn))
                .when(executor).execute(eq(project), any(), any());
        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        var tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());
        Map<String, Object> args = new HashMap<>(options);
        args.putAll(Map.of("project", "Demo", "kind", kind, "name", "Probe"));
        tool.call(args);
        return cfg;
    }

    @Test public void commonCommand_rejectsRegisterReferenceBeforeMutation() {
        assertThrows(ToolException.class, () -> createWithoutEdtFactory("CommonCommand",
                Map.of("parameterType", "InformationRegisterRef.Цены")));
    }

    @Test public void commonCommand_preservesExistingModule() {
        var project = makeProjectWithModuleFs("Probe");
        when(project.getFile("src/CommonCommands/Probe/CommandModule.bsl").exists()).thenReturn(true);
        var root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        var executor = mock(BmPersistentExecutor.class);
        var factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        var tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());
        var error = assertThrows(ToolException.class, () -> tool.call(Map.of(
                "project", "Demo", "kind", "CommonCommand", "name", "Probe")));
        assertTrue(error.getMessage(), error.getMessage().contains("Модуль команды уже существует"));
        verifyNoMoreInteractions(executor);
    }

    @Test public void commonCommand_created() throws Exception {
        var command = createWithoutEdtFactory("CommonCommand", Map.of("parameterUseMode", "Multiple"))
                .getCommonCommands().get(0);
        assertEquals("Multiple", command.getParameterUseMode().getLiteral());
        assertEquals("CommandModule.bsl", registry.get("CommonCommand").moduleFileName());
    }

    @Test public void commonModule_serverByDefault() throws Exception {
        var module = createWithoutEdtFactory("CommonModule", Map.of()).getCommonModules().get(0);
        assertTrue(module.isServer());
        assertFalse(module.isExternalConnection());
        assertEquals(ReturnValuesReuse.DONT_USE, module.getReturnValuesReuse());
    }

    @Test public void context_applied() throws Exception {
        var module = createWithoutEdtFactory("CommonModule", Map.of(
                "context", Map.of("server", false, "clientManagedApplication", true),
                "returnValuesReuse", "DuringRequest")).getCommonModules().get(0);
        assertFalse(module.isServer());
        assertTrue(module.isClientManagedApplication());
        assertEquals(ReturnValuesReuse.DURING_REQUEST, module.getReturnValuesReuse());
    }

    @Test public void dataProcessor_useStandardCommands() throws Exception {
        assertTrue(createWithoutEdtFactory("DataProcessor", Map.of()).getDataProcessors().get(0).isUseStandardCommands());
    }

    @Test public void report_useStandardCommands() throws Exception {
        assertTrue(createWithoutEdtFactory("Report", Map.of()).getReports().get(0).isUseStandardCommands());
    }

    @Test public void factoryMissing_fallsBack() throws Exception {
        var plan = createWithoutEdtFactory("ExchangePlan", Map.of()).getExchangePlans().get(0);
        assertNotNull(plan.getUuid());
        assertNotNull(plan.getThisNode());
        assertNotEquals(plan.getUuid(), plan.getThisNode());
    }

    @Test public void invalidModuleOptionsRejected() {
        assertThrows(ToolException.class, () -> createWithoutEdtFactory("CommonModule", Map.of("context", Map.of("server", false, "serverCall", true))));
        assertThrows(ToolException.class, () -> createWithoutEdtFactory("Catalog", Map.of("context", Map.of())));
        assertThrows(ToolException.class, () -> createWithoutEdtFactory("CommonModule", Map.of("context", Map.of("server", "false"))));
        assertThrows(ToolException.class, () -> createWithoutEdtFactory("CommonModule", Map.of("context", Map.of("bogus", true))));
        assertThrows(ToolException.class, () -> createWithoutEdtFactory("CommonModule", Map.of("returnValuesReuse", "Unknown")));
    }

    /** Builds IProject mock that satisfies ModuleFileBootstrap filesystem calls. */
    private IProject makeProjectWithModuleFs(String modName) {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");

        IFolder srcFolder       = mock(IFolder.class);
        IFolder commonModules   = mock(IFolder.class);
        IFolder moduleFolder    = mock(IFolder.class);
        IFile   moduleFile      = mock(IFile.class);

        when(project.getFile("src/CommonCommands/" + modName + "/CommandModule.bsl")).thenReturn(moduleFile);
        when(project.getFolder("src")).thenReturn(srcFolder);
        when(srcFolder.getFolder("CommonCommands")).thenReturn(commonModules);
        when(moduleFolder.getFile("CommandModule.bsl")).thenReturn(moduleFile);
        when(srcFolder.getFolder("CommonModules")).thenReturn(commonModules);
        when(commonModules.getFolder(modName)).thenReturn(moduleFolder);
        when(moduleFolder.getFile("Module.bsl")).thenReturn(moduleFile);
        when(moduleFolder.exists()).thenReturn(false);
        when(moduleFile.exists()).thenReturn(false);
        return project;
    }

    @Test
    public void createCatalog_returnsModulePath() throws Exception {
        // Bug #4 fix: Catalog теперь возвращает modulePath (ObjectModule.bsl),
        // файл lazy (не создаётся физически — только путь для add_extension_method_override).
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        // Setup BM so factory can create the catalog
        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = mock(Configuration.class,
                withSettings().extraInterfaces(IBmObject.class));
        when(cfg.getCatalogs()).thenReturn(new BasicEList<>());
        when(txn.getTopObjectByFqn(eq("Configuration"))).thenReturn((IBmObject) cfg);
        when(txn.getTopObjectByFqn(eq("Catalog.Goods"))).thenReturn(null);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        CreateMdObjectTool tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "kind", "Catalog", "name", "Goods"));

        assertEquals("Catalog.Goods", result.get("fqn"));
        assertEquals("Catalog", result.get("kind"));
        assertEquals("Goods", result.get("name"));
        assertEquals("src/Catalogs/Goods/ObjectModule.bsl", result.get("modulePath"));
        var uuid = java.util.UUID.randomUUID();
        Map<?, ?> explicit = (Map<?, ?>) tool.call(Map.of("project", "Demo", "kind", "Catalog",
                "name", "OtherGoods", "uuid", uuid.toString()));
        assertEquals(uuid, cfg.getCatalogs().get(1).getUuid());
        assertEquals(uuid.toString(), explicit.get("uuid"));
        assertTrue(explicit.get("warning").toString().contains("producedTypes"));
        assertThrows(ToolException.class, () -> tool.call(Map.of("project", "Demo", "kind", "Catalog",
                "name", "Broken", "uuid", "1-2-3-4-5")));
        assertEquals(2, cfg.getCatalogs().size());
    }

    @Test
    public void createDocument_returnsModulePath() throws Exception {
        // Bug #4 fix: Document modulePath возвращается лениво (без физического файла).
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = mock(Configuration.class,
                withSettings().extraInterfaces(IBmObject.class));
        when(cfg.getDocuments()).thenReturn(new BasicEList<>());
        when(txn.getTopObjectByFqn(eq("Configuration"))).thenReturn((IBmObject) cfg);
        when(txn.getTopObjectByFqn(eq("Document.Invoice"))).thenReturn(null);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        CreateMdObjectTool tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "kind", "Document", "name", "Invoice"));

        assertEquals("src/Documents/Invoice/ObjectModule.bsl", result.get("modulePath"));
    }

    /**
     * Реестр знает kind'ы, которые можно читать и заимствовать, но не создавать с нуля
     * (CommonForm без Form.form, CommonPicture без файла картинки, непроверенные ChartOf* и др.).
     * Такой kind обязан отбиваться внятной ошибкой, а не создавать битый объект.
     */
    @Test
    public void nonCreatableKind_isRejectedWithClearMessage() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        MdObjectFactory factory =
                new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        CreateMdObjectTool tool =
                new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());

        try {
            tool.call(Map.of("project", "Demo", "kind", "CommonForm", "name", "МояФорма"));
            fail("не-creatable kind обязан отбиваться");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("CommonForm"));
            assertTrue("сообщение обязано подсказывать про borrow_md_object: " + expected.getMessage(),
                    expected.getMessage().contains("borrow_md_object"));
        }
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    public void createCommonModule_returnsModulePath() throws Exception {
        IProject project = makeProjectWithModuleFs("Helper");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = mock(Configuration.class,
                withSettings().extraInterfaces(IBmObject.class));
        when(cfg.getCommonModules()).thenReturn(new BasicEList<>());
        when(txn.getTopObjectByFqn(eq("Configuration"))).thenReturn((IBmObject) cfg);
        when(txn.getTopObjectByFqn(eq("CommonModule.Helper"))).thenReturn(null);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        CreateMdObjectTool tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "kind", "CommonModule", "name", "Helper"));

        assertEquals("CommonModule.Helper", result.get("fqn"));
        assertEquals("src/CommonModules/Helper/Module.bsl", result.get("modulePath"));
    }

    /**
     * BUG-18-паттерн: если .mdo не доехал на диск за отведённые 3с, инструмент рапортовал
     * чистый успех — агент шёл дальше и получал «файл не найден» на следующем вызове.
     * Факт неудавшегося ожидания обязан быть виден в результате.
     */
    @Test
    public void createCatalog_mdoNeverReachesDisk_resultCarriesWarning() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IFile missing = mock(IFile.class);
        when(missing.exists()).thenReturn(false);      // .mdo так и не появился
        when(project.getFile(anyString())).thenReturn(missing);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        IBmTransaction txn = mock(IBmTransaction.class);
        Configuration cfg = mock(Configuration.class,
                withSettings().extraInterfaces(IBmObject.class));
        when(cfg.getCatalogs()).thenReturn(new BasicEList<>());
        when(txn.getTopObjectByFqn(eq("Configuration"))).thenReturn((IBmObject) cfg);
        when(txn.getTopObjectByFqn(eq("Catalog.Goods"))).thenReturn(null);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(txn);
        }).when(executor).execute(eq(project), any(), any());

        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        CreateMdObjectTool tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "kind", "Catalog", "name", "Goods"));

        assertEquals("Catalog.Goods", result.get("fqn"));
        Object warning = result.get("warning");
        assertNotNull("не дождались .mdo — обязан быть warning", warning);
        assertTrue("warning должен называть путь .mdo, был: " + warning,
                String.valueOf(warning).contains("src/Catalogs/Goods/Goods.mdo"));
    }

    @Test(expected = ToolException.class)
    public void unknownKind_throwsToolException() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        doAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(2);
            return task.execute(mock(IBmTransaction.class));
        }).when(executor).execute(eq(project), any(), any());

        MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
        CreateMdObjectTool tool = new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap());
        tool.call(Map.of("project", "Demo", "kind", "Frobnicator", "name", "Foo"));
    }

    // ---------------------------------------------------------------- T79: роль с файлом прав (A14)

    /** Образец минимального файла прав: корень Rights и три флага false. Допущение, сверяется живым образцом. */
    static final String MINIMAL_RIGHTS = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<Rights xmlns=\"http://v8.1c.ru/8.2/roles\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
        + "xsi:type=\"Rights\">\n"
        + "  <setForNewObjects>false</setForNewObjects>\n"
        + "  <setForAttributesByDefault>false</setForAttributesByDefault>\n"
        + "  <independentRightsOfChildObjects>false</independentRightsOfChildObjects>\n"
        + "</Rights>\n";

    @org.junit.Rule public org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    /** Проект с ролью: создание идёт через подменённый BM, файл прав пишется в память. */
    private final class RoleFixture {
        final IProject project = mock(IProject.class);
        final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        final BmPersistentExecutor executor = mock(BmPersistentExecutor.class);
        final IFile rightsFile = mock(IFile.class);
        final byte[][] rights = new byte[1][];
        int rightsWrites;

        RoleFixture(String roleName, boolean staleRights) throws Exception {
            when(project.exists()).thenReturn(true);
            when(project.isOpen()).thenReturn(true);
            when(project.getName()).thenReturn("Demo");
            when(root.getProject("Demo")).thenReturn(project);
            // .mdo роли «появился на диске»: ожидание стабильного файла проходит быстро.
            java.nio.file.Path mdoOnDisk = tmp.newFile(roleName + ".mdo").toPath();
            java.nio.file.Files.writeString(mdoOnDisk, "<x/>");
            IFile mdo = mock(IFile.class);
            when(mdo.exists()).thenReturn(true);
            when(mdo.getLocation()).thenReturn(org.eclipse.core.runtime.Path.fromOSString(mdoOnDisk.toString()));
            when(project.getFile("src/Roles/" + roleName + "/" + roleName + ".mdo")).thenReturn(mdo);
            when(project.getFile("src/Roles/" + roleName + "/Rights.rights")).thenReturn(rightsFile);
            if (staleRights) {
                rights[0] = "<old/>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            when(rightsFile.exists()).thenAnswer(inv -> rights[0] != null);
            when(rightsFile.getProject()).thenReturn(project);
            when(rightsFile.getFullPath()).thenReturn(
                new org.eclipse.core.runtime.Path("/Demo/src/Roles/" + roleName + "/Rights.rights"));
            when(rightsFile.getContents()).thenAnswer(inv -> new java.io.ByteArrayInputStream(rights[0]));
            doAnswer(inv -> {
                rightsWrites++;
                rights[0] = ((java.io.InputStream) inv.getArgument(0)).readAllBytes();
                return null;
            }).when(rightsFile).create(any(java.io.InputStream.class), anyBoolean(),
                any(org.eclipse.core.runtime.IProgressMonitor.class));
            // объект для выдачи прав существует в проекте
            IFile catalog = mock(IFile.class);
            when(catalog.exists()).thenReturn(true);
            when(project.getFile("src/Catalogs/Goods/Goods.mdo")).thenReturn(catalog);
        }

        CreateMdObjectTool tool() {
            IBmTransaction txn = mock(IBmTransaction.class);
            Configuration cfg = mock(Configuration.class, withSettings().extraInterfaces(IBmObject.class));
            when(cfg.getRoles()).thenReturn(new BasicEList<>());
            when(txn.getTopObjectByFqn(eq("Configuration"))).thenReturn((IBmObject) cfg);
            doAnswer(inv -> {
                IBmSingleNamespaceTask<?> task = inv.getArgument(2);
                return task.execute(txn);
            }).when(executor).execute(eq(project), any(), any());
            MdObjectFactory factory = new MdObjectFactory(executor, mock(IConfigurationProvider.class), registry);
            return new CreateMdObjectTool(() -> root, factory, registry, new ModuleFileBootstrap(), null,
                new ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor());
        }

        String rightsText() {
            return rights[0] == null ? null : new String(rights[0], java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> roleCall(CreateMdObjectTool tool, Map<String, Object> extra) throws Exception {
        Map<String, Object> args = new java.util.LinkedHashMap<>();
        args.put("project", "Demo"); args.put("kind", "Role"); args.put("name", "Manager");
        args.putAll(extra);
        return (Map<String, Object>) tool.call(args);
    }

    /** Файл на диске, а не ответ: у аналогов маркеры чисты и persisted:true, а падает загрузка конфигурации. */
    @Test
    public void role_createsRightsFile() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        Map<String, Object> result = roleCall(f.tool(), Map.of());
        assertEquals("Role.Manager", result.get("fqn"));
        assertEquals(1, f.rightsWrites);
        assertNotNull("файл прав обязан лежать рядом с .mdo", f.rightsText());
        assertEquals("src/Roles/Manager/Rights.rights", result.get("rightsFile"));
        assertEquals(Map.of("objects", 0, "rights", 0, "conditions", 0), result.get("rightsApplied"));
    }

    @Test
    public void role_rightsFileMatchesSample() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        roleCall(f.tool(), Map.of());
        assertEquals(MINIMAL_RIGHTS, f.rightsText());
    }

    @Test
    public void role_withRights_countsWhatIsOnDisk() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        Map<String, Object> result = roleCall(f.tool(), Map.of("rights", java.util.List.of(Map.of(
            "object", "Catalog.Goods", "rights", java.util.List.of("Read", "Update"),
            "conditions", Map.of("Read", "Организация = &Организация")))));
        assertEquals(Map.of("objects", 1, "rights", 2, "conditions", 1), result.get("rightsApplied"));
        assertTrue(f.rightsText(), f.rightsText().contains("<name>Catalog.Goods</name>"));
        assertTrue(f.rightsText(), f.rightsText().contains("<condition>Организация = &amp;Организация</condition>"));
        assertEquals(Map.of("setForNewObjects", false, "setForAttributesByDefault", false,
            "independentRightsOfChildObjects", false), result.get("rightsFlags"));
    }

    /** Запись Rights.rights упала после создания роли: роль остаётся, ответ без rightsFile и с предупреждением. */
    @Test
    public void role_rightsWriteFails_warnsAndHasNoRightsFile() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        doAnswer(inv -> {
            throw new org.eclipse.core.runtime.CoreException(new org.eclipse.core.runtime.Status(
                org.eclipse.core.runtime.IStatus.ERROR, "test", "диск только для чтения"));
        }).when(f.rightsFile).create(any(java.io.InputStream.class), anyBoolean(),
            any(org.eclipse.core.runtime.IProgressMonitor.class));
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        Map<String, Object> result;
        java.util.List<String> warnings;
        try {
            result = roleCall(f.tool(), Map.of());
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals("Role.Manager", result.get("fqn"));
        assertTrue(!result.containsKey("rightsFile"));
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("не записан")));
    }

    /** Права, о которых EDT не судила, сопровождаются предупреждением проверить маркеры и деплой. */
    @Test
    public void role_withRights_warnsRightsAreNotValidatedByEdt() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        java.util.List<String> warnings;
        try {
            roleCall(f.tool(), Map.of("rights", java.util.List.of(
                Map.of("object", "Catalog.Goods", "rights", java.util.List.of("Read")))));
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("check_list_markers")));
    }

    /** Неизвестное право: отказ раньше любой записи, роль не создаётся, права не выдаются без RLS. */
    @Test
    public void role_unknownRight_refusedBeforeAnyWrite() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        try {
            roleCall(f.tool(), Map.of("rights", java.util.List.of(
                Map.of("object", "Catalog.Goods", "rights", java.util.List.of("Read", "Frobnicate")))));
            fail("неизвестное право обязано давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Frobnicate"));
        }
        verify(f.executor, never()).execute(any(), any(), any());
        assertEquals(0, f.rightsWrites);
    }

    @Test
    public void role_rightOnMissingObject_refusedBeforeAnyWrite() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        try {
            roleCall(f.tool(), Map.of("rights", java.util.List.of(
                Map.of("object", "Catalog.Nope", "rights", java.util.List.of("Read")))));
            fail("право на несуществующий объект обязано давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Catalog.Nope"));
        }
        verify(f.executor, never()).execute(any(), any(), any());
    }

    @Test
    public void rights_forNonRoleKind_refused() throws Exception {
        RoleFixture f = new RoleFixture("Manager", false);
        Map<String, Object> args = new java.util.LinkedHashMap<>();
        args.put("project", "Demo"); args.put("kind", "Catalog"); args.put("name", "Other");
        args.put("rights", java.util.List.of(Map.of("object", "Catalog.Goods", "rights", java.util.List.of("Read"))));
        try {
            f.tool().call(args);
            fail("rights допустим только для kind=Role");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Role"));
        }
        verify(f.executor, never()).execute(any(), any(), any());
    }

    /** Остаток от удалённой роли не затирается молча: файл с тем же путём уже есть. */
    @Test
    public void role_staleRightsFile_refusedBeforeAnyWrite() throws Exception {
        RoleFixture f = new RoleFixture("Manager", true);
        try {
            roleCall(f.tool(), Map.of());
            fail("существующий Rights.rights обязан давать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Rights.rights"));
        }
        verify(f.executor, never()).execute(any(), any(), any());
        assertEquals("<old/>", f.rightsText());
    }
}
