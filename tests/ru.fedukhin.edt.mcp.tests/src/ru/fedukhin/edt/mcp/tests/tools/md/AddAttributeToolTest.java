package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.AddAttributeTool;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.TypeStringParser;

/**
 * Все supported kinds (Catalog/Document/InfReg/AccReg) роутятся через
 * {@link MdoFileEditor} (DOM). Тесты проверяют что:
 *  - non-Register kind → {@code addMdObjectAttribute}
 *  - Register kind + role → {@code addRegisterAttribute} с правильной ролью и списком типов
 *  - Register kind без role → ToolException
 */
public class AddAttributeToolTest {

    /**
     * synonym/comment были объявлены в inputSchema, но никогда не читались в call() —
     * клиент передавал их и молча терял. Рабочий путь — set_md_property (PropertyAccessor
     * умеет synonym/comment на Attribute/Dimension/Resource).
     */
    @Test
    public void inputSchema_doesNotDeclareUnimplementedSynonymAndComment() {
        AddAttributeTool tool = new AddAttributeTool(
                () -> mock(IWorkspaceRoot.class), new MdObjectRegistry(),
                new TypeStringParser(), mock(MdoFileEditor.class));
        @SuppressWarnings("unchecked")
        Map<String, Object> props = (Map<String, Object>) tool.inputSchema().get("properties");

        assertFalse("synonym не реализован — не должен объявляться", props.containsKey("synonym"));
        assertFalse("comment не реализован — не должен объявляться", props.containsKey("comment"));
        assertTrue("description обязан подсказывать рабочий путь: " + tool.description(),
                tool.description().contains("set_md_property"));
    }

    @Test
    public void unknownArgumentHint_pointsSynonymAndCommentToSetMdProperty() {
        AddAttributeTool tool = new AddAttributeTool(
                () -> mock(IWorkspaceRoot.class), new MdObjectRegistry(),
                new TypeStringParser(), mock(MdoFileEditor.class));
        assertTrue(tool.unknownArgumentHint("synonym").contains("set_md_property"));
        assertTrue(tool.unknownArgumentHint("comment").contains("set_md_property"));
        assertNull(tool.unknownArgumentHint("zzz"));
    }

    private final MdObjectRegistry registry = new MdObjectRegistry();
    private final TypeStringParser parser   = new TypeStringParser();

    private IProject mockProject() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        IFile mdoFile = mock(IFile.class);
        when(mdoFile.exists()).thenReturn(true);
        when(project.getFile(anyString())).thenReturn(mdoFile);
        return project;
    }

    @Test
    public void addStringAttributeToCatalog_happyPath() throws Exception {
        IProject project = mockProject();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        MdoFileEditor mdoEditor = mock(MdoFileEditor.class);
        AddAttributeTool tool = new AddAttributeTool(() -> root, registry, parser, mdoEditor);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(Map.of(
                "project", "Demo",
                "fqn", "Catalog.Goods",
                "name", "Article",
                "type", "String(25)"));

        assertEquals("Catalog.Goods", result.get("fqn"));
        assertEquals("Article",       result.get("attributeName"));
        assertEquals("Attribute",     result.get("role"));

        ArgumentCaptor<MdoFileEditor.MdAttributeSpec> cap =
                ArgumentCaptor.forClass(MdoFileEditor.MdAttributeSpec.class);
        verify(mdoEditor).addMdObjectAttribute(any(), cap.capture());
        assertEquals("Article",   cap.getValue().name());
        assertEquals("String(25)", cap.getValue().type());
    }

    /**
     * Составной тип на не-регистровом kind'е молча обрезался до первого типа: бралcя
     * {@code typeExprList.get(0)}, хотя для регистров multi-type писался честно.
     */
    @Test
    public void compositeTypeOnCatalog_isWrittenWhole() throws Exception {
        IProject project = mockProject();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        MdoFileEditor mdoEditor = mock(MdoFileEditor.class);
        AddAttributeTool tool = new AddAttributeTool(() -> root, registry, parser, mdoEditor);

        tool.call(Map.of(
                "project", "Demo",
                "fqn", "Catalog.Goods",
                "name", "Владелец",
                "type", java.util.List.of("CatalogRef.Партнёры", "DocumentRef.Заказ")));

        ArgumentCaptor<MdoFileEditor.MdAttributeSpec> cap =
                ArgumentCaptor.forClass(MdoFileEditor.MdAttributeSpec.class);
        verify(mdoEditor).addMdObjectAttribute(any(), cap.capture());
        assertEquals(java.util.List.of("CatalogRef.Партнёры", "DocumentRef.Заказ"),
                cap.getValue().types());
    }

    @Test(expected = ToolException.class)
    public void registerWithoutRole_throwsToolException() throws Exception {
        IProject project = mockProject();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        AddAttributeTool tool = new AddAttributeTool(() -> root, registry, parser, mock(MdoFileEditor.class));
        tool.call(Map.of(
                "project", "Demo",
                "fqn", "InformationRegister.Sales",
                "name", "Period",
                "type", "Date"));
    }

    @Test
    public void addDimensionToAccReg_writesMultiRefTypes() throws Exception {
        // Bug #2 fix: REF-Dimension на Register раньше уходил в AttributeFactory (BM-path),
        // который для REF-типов писал пустой <type/>. Теперь идём через DOM с
        // <types>DocumentRef.X</types><types>DocumentRef.Y</types>.
        IProject project = mockProject();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        MdoFileEditor mdoEditor = mock(MdoFileEditor.class);
        AddAttributeTool tool = new AddAttributeTool(() -> root, registry, parser, mdoEditor);

        Map<String, Object> result = (Map<String, Object>) tool.call(Map.of(
                "project", "Demo",
                "fqn", "AccumulationRegister.TestReg",
                "name", "Документ",
                "role", "Dimension",
                "type", List.of("DocumentRef.Order", "DocumentRef.Invoice")));

        assertEquals("Dimension", result.get("role"));

        ArgumentCaptor<MdoFileEditor.RegisterAttrSpec> cap =
                ArgumentCaptor.forClass(MdoFileEditor.RegisterAttrSpec.class);
        verify(mdoEditor).addRegisterAttribute(any(), cap.capture());
        assertEquals("Dimension", cap.getValue().role());
        assertEquals("Документ",  cap.getValue().name());
        assertEquals(List.of("DocumentRef.Order", "DocumentRef.Invoice"), cap.getValue().types());
    }

    @Test
    public void addNumberResourceToInfReg() throws Exception {
        IProject project = mockProject();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);

        MdoFileEditor mdoEditor = mock(MdoFileEditor.class);
        AddAttributeTool tool = new AddAttributeTool(() -> root, registry, parser, mdoEditor);

        Map<String, Object> result = (Map<String, Object>) tool.call(Map.of(
                "project", "Demo",
                "fqn", "InformationRegister.Sales",
                "name", "Amount",
                "role", "Resource",
                "type", "Number(15,2)"));

        assertEquals("Resource", result.get("role"));
        ArgumentCaptor<MdoFileEditor.RegisterAttrSpec> cap =
                ArgumentCaptor.forClass(MdoFileEditor.RegisterAttrSpec.class);
        verify(mdoEditor).addRegisterAttribute(any(), cap.capture());
        assertEquals("Resource",         cap.getValue().role());
        assertEquals(List.of("Number(15,2)"), cap.getValue().types());
    }

    // ---------------- T97: проверки имён и типов (A35) ----------------

    private static final String MDO_NS = "xmlns:mdclass='http://g5.1c.ru/v8/dt/metadata/mdclass'";

    /** .mdo в памяти: что записал редактор, лежит в {@code saved}. */
    private static IFile mdoInMemory(String xml, java.util.List<byte[]> saved) throws Exception {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getName()).thenReturn("X.mdo");
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/Demo/src/X/X.mdo"));
        when(file.getContents()).thenAnswer(inv -> (java.io.InputStream) new java.io.ByteArrayInputStream(
            saved.isEmpty() ? xml.getBytes(java.nio.charset.StandardCharsets.UTF_8) : saved.get(saved.size() - 1)));
        org.mockito.Mockito.doAnswer(inv -> {
            saved.add(((java.io.InputStream) inv.getArgument(0)).readAllBytes());
            return null;
        }).when(file).setContents(any(java.io.InputStream.class), org.mockito.ArgumentMatchers.anyBoolean(),
            org.mockito.ArgumentMatchers.anyBoolean(), any());
        return file;
    }

    private AddAttributeTool realEditorTool(IFile mdo) {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        when(project.getFile(anyString())).thenAnswer(inv -> {
            String path = inv.getArgument(0);
            if (path.endsWith("/X/X.mdo")) return mdo;
            IFile absent = mock(IFile.class);
            when(absent.exists()).thenReturn(false);
            return absent;
        });
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Demo")).thenReturn(project);
        return new AddAttributeTool(() -> root, registry, parser, new MdoFileEditor());
    }

    private static final String REGISTER_MDO = "<mdclass:InformationRegister " + MDO_NS + "><name>X</name>"
        + "<resources uuid='r'><name>Сумма</name><type><types>Number</types></type></resources>"
        + "<dimensions uuid='d'><name>Клиент</name><type><types>String</types></type></dimensions>"
        + "</mdclass:InformationRegister>";

    private static final String CATALOG_MDO = "<mdclass:Catalog " + MDO_NS + "><name>X</name>"
        + "<attributes uuid='a'><name>Article</name><type><types>String</types></type></attributes>"
        + "</mdclass:Catalog>";

    private void refusedWithoutWrite(String fqn, String mdoXml, String name, Object type, String role,
                                     String fragment) throws Exception {
        java.util.List<byte[]> saved = new java.util.ArrayList<>();
        AddAttributeTool tool = realEditorTool(mdoInMemory(mdoXml, saved));
        java.util.Map<String, Object> args = new java.util.HashMap<>(Map.of(
            "project", "Demo", "fqn", fqn, "name", name, "type", type));
        if (role != null) args.put("role", role);
        try {
            tool.call(args);
            fail("ожидался отказ для '" + name + "'");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(fragment));
        }
        assertTrue("при отказе файл не пишется", saved.isEmpty());
    }

    @Test
    public void sameNameAsResource_refused() throws Exception {
        refusedWithoutWrite("InformationRegister.X", REGISTER_MDO, "Сумма", "Number(15,2)", "Dimension",
            "a resource");
    }

    @Test
    public void sameNameOtherCase_refused() throws Exception {
        refusedWithoutWrite("Catalog.X", CATALOG_MDO, "ARTICLE", "String(10)", null, "case-insensitively");
    }

    @Test
    public void standardAttributeName_refused() throws Exception {
        refusedWithoutWrite("Catalog.X", CATALOG_MDO, "Code", "String(10)", null, "standard attribute");
        refusedWithoutWrite("Catalog.X", CATALOG_MDO, "Код", "String(10)", null, "standard attribute");
    }

    @Test
    public void invalidName_refused() throws Exception {
        refusedWithoutWrite("Catalog.X", CATALOG_MDO, "Имя.Точка", "String(10)", null, "not a valid 1C name");
        refusedWithoutWrite("Catalog.X", CATALOG_MDO, "1Цифра", "String(10)", null, "not a valid 1C name");
    }

    @Test
    public void compositeStringWithoutLength_refused() throws Exception {
        refusedWithoutWrite("Catalog.X", CATALOG_MDO, "Составной",
            List.of("String", "CatalogRef.Партнёры"), null, "unbounded 'String'");
    }

    @Test
    public void compositeStringWithLength_ok() throws Exception {
        java.util.List<byte[]> saved = new java.util.ArrayList<>();
        realEditorTool(mdoInMemory(CATALOG_MDO, saved)).call(Map.of("project", "Demo", "fqn", "Catalog.X",
            "name", "Составной", "type", List.of("String(100)", "CatalogRef.Партнёры")));
        assertEquals(1, saved.size());
    }

    @Test
    public void compositeStringLength_writtenInAnyPosition() throws Exception {
        java.util.List<byte[]> saved = new java.util.ArrayList<>();
        realEditorTool(mdoInMemory(CATALOG_MDO, saved)).call(Map.of("project", "Demo", "fqn", "Catalog.X",
            "name", "Составной", "type", List.of("CatalogRef.X", "String(100)", "Number(10,2)")));
        String xml = new String(saved.get(0), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(xml, xml.contains("<length>100</length>"));
        assertTrue(xml, xml.contains("<precision>10</precision>"));
        assertTrue(xml, xml.indexOf("<types>String</types>") < xml.indexOf("<stringQualifiers>"));
    }

    @Test
    public void singleStringWithoutLength_ok() throws Exception {
        java.util.List<byte[]> saved = new java.util.ArrayList<>();
        realEditorTool(mdoInMemory(CATALOG_MDO, saved)).call(Map.of("project", "Demo", "fqn", "Catalog.X",
            "name", "Описание", "type", "String"));
        assertEquals(1, saved.size());
    }

    @Test
    public void refToMissingObject_warns() throws Exception {
        java.util.List<byte[]> saved = new java.util.ArrayList<>();
        AddAttributeTool tool = realEditorTool(mdoInMemory(CATALOG_MDO, saved));
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        List<String> warnings;
        try {
            tool.call(Map.of("project", "Demo", "fqn", "Catalog.X", "name", "Партнёр", "type", "CatalogRef.Партнёры"));
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertEquals("запись идёт, предупреждение одно", 1, saved.size());
        assertEquals(warnings.toString(), 1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).contains("Catalog.Партнёры"));
    }

    @Test
    public void refToExistingObject_noWarning() throws Exception {
        java.util.List<byte[]> saved = new java.util.ArrayList<>();
        AddAttributeTool tool = realEditorTool(mdoInMemory(CATALOG_MDO, saved));
        ru.fedukhin.edt.mcp.core.api.ToolWarnings.begin();
        List<String> warnings;
        try {
            // Catalog.X лежит в проекте (mdoInMemory отвечает по пути X/X.mdo)
            tool.call(Map.of("project", "Demo", "fqn", "Catalog.X", "name", "Сам", "type", "CatalogRef.X"));
        } finally {
            warnings = ru.fedukhin.edt.mcp.core.api.ToolWarnings.end();
        }
        assertTrue(warnings.toString(), warnings.isEmpty());
    }
}
