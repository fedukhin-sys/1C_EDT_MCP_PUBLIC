package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.md.internal.FormAdoptionStripper;
import ru.fedukhin.edt.mcp.tools.md.internal.FormReferenceCollector;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectBorrower;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import ru.fedukhin.edt.mcp.tools.md.internal.NestedAdoption;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code borrow_form} — заимствование (sub-borrow) Form'ы из base parent
 * в уже-adopted parent MdObject в extension (Stage 8d v2).
 *
 * <p>Args: {@code { project, parentFqn, formName }}
 * <p>Result: {@code { project, formFqn, adoptedFormUuid, baseFormUuid, mdoPath }}
 *
 * <p>Парент должен быть уже adopted через {@code borrow_md_object}. Form
 * добавляется inline в parent {@code .mdo} как {@code <forms uuid
 * extendedConfigurationObject>} с {@code objectBelonging=Adopted} +
 * {@code extension xsi:type="mdclassExtension:BasicFormExtension"} +
 * {@code <form>Extended</form>}.
 *
 * <p>Поддерживаемые parent-kinds (имеют формы): Catalog, Document,
 * DataProcessor, Report, InformationRegister, AccumulationRegister,
 * BusinessProcess, Task, ChartOfX.
 */
public final class BorrowFormTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private static final String XSI_NS = "http://www.w3.org/2001/XMLSchema-instance";

    /**
     * Kind'ы, у объектов которых бывают собственные формы. Имя папки — из
     * {@link MdObjectRegistry#folderName}; здесь только состав.
     */
    private static final Set<String> KINDS_WITH_FORMS = Set.of(
            "Catalog", "Document", "DataProcessor", "Report",
            "InformationRegister", "AccumulationRegister", "BusinessProcess", "Task",
            "ExchangePlan", "Enum", "DocumentJournal", "AccountingRegister", "CalculationRegister",
            "ChartOfAccounts", "ChartOfCalculationTypes", "ChartOfCharacteristicTypes");

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final IV8ProjectManager        projectManager;
    private final IBmModelManager          bmModelManager;

    @Inject
    public BorrowFormTool(IV8ProjectManager projectManager, IBmModelManager bmModelManager) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), projectManager, bmModelManager);
    }

    public BorrowFormTool(Supplier<IWorkspaceRoot> rootSupplier,
                          IV8ProjectManager projectManager,
                          IBmModelManager bmModelManager) {
        this.rootSupplier   = rootSupplier;
        this.projectManager = projectManager;
        this.bmModelManager = bmModelManager;
    }

    @Override public String name()        { return "borrow_form"; }
    @Override public String description() {
        return "Borrow a form and its pictures, styles and enum values. cascade=false skips dependencies.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("cascade", ToolProperty.described(Map.of("type", "boolean", "default", true),
            "Update dependent references during the rename"));
        props.put("project",    ToolProperty.described(str, "EDT workspace project name"));
        props.put("parentFqn",  ToolProperty.described(str, "Fully qualified name of the parent metadata object"));
        props.put("formName",   ToolProperty.described(str, "Name of the borrowed form"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "parentFqn", "formName"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String parentFqn   = requireString(args, "parentFqn");
        String formName    = requireString(args, "formName");

        int dot = parentFqn.indexOf('.');
        if (dot <= 0 || dot == parentFqn.length() - 1) {
            throw new ToolException("parentFqn must be 'Kind.Name': '" + parentFqn + "'");
        }
        String kind = parentFqn.substring(0, dot);
        var resolved = MdFqnResolver.parse(parentFqn + ".Form." + formName);
        if (!KINDS_WITH_FORMS.contains(kind)) {
            throw new ToolException("kind '" + kind + "' does not support forms; supported: "
                    + KINDS_WITH_FORMS);
        }

        IProject extIProject = rootSupplier.get().getProject(projectName);
        if (extIProject == null || !extIProject.exists() || !extIProject.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }
        IV8Project extV8 = projectManager.getProject(extIProject);
        if (!(extV8 instanceof IExtensionProject extProject)) {
            throw new ToolException("project '" + projectName + "' is not an Extension project");
        }
        IConfigurationProject baseProject = extProject.getParent();
        if (baseProject == null) {
            throw new ToolException("extension '" + projectName + "' has no parent configuration");
        }
        IProject baseIProject = baseProject.getProject();

        // Adopted parent .mdo must already exist in extension
        String mdoRel = MdFqnResolver.portable(resolved.mdoPath());
        IFile extMdoFile = extIProject.getFile(mdoRel);
        if (!extMdoFile.exists()) {
            throw new ToolException("parent '" + parentFqn + "' is not borrowed in extension yet — call borrow_md_object first");
        }

        // Read base parent .mdo and find <forms uuid> with matching <name>
        IFile baseMdoFile = baseIProject.getFile(mdoRel);
        if (!baseMdoFile.exists()) {
            throw new ToolException("base parent '.mdo' not found at " + mdoRel);
        }
        Document baseDoc = XmlFiles.read(baseMdoFile);
        String baseFormUuid = findBaseFormUuid(baseDoc, formName);
        if (baseFormUuid == null) {
            throw new ToolException("form '" + formName + "' not found in base " + parentFqn);
        }

        String formFolderRel = MdFqnResolver.portable(resolved.formPath().getParent());
        IFolder formFolder = extIProject.getFolder(formFolderRel);
        IFolder baseFormFolder = formFolder.getFolder("BaseForm");
        IFile extBaseForm = baseFormFolder.getFile("Form.form");
        IFile extForm     = formFolder.getFile("Form.form");

        IFile baseFormFile = baseIProject.getFile(formFolderRel + "/Form.form");
        if (!baseFormFile.exists()) {
            throw new ToolException("base Form.form not found at " + baseFormFile.getFullPath());
        }

        long baseStamp = baseFormFile.getModificationStamp();
        Document sourceForm = XmlFiles.read(baseFormFile);
        FormAdoptionStripper.strip(sourceForm);
        var parentDoc = XmlFiles.read(extMdoFile);
        NestedAdoption.requireSameSource(parentDoc.getDocumentElement(), baseDoc.getDocumentElement());
        if (findFormElementByName(parentDoc.getDocumentElement(), formName) != null) {
            throw new ToolException("form '" + formName + "' already borrowed in extension");
        }
        var dependencies = FormReferenceCollector.collect(sourceForm).dependencies(style ->
                baseIProject.getFile("src/StyleItems/" + style + "/" + style + ".mdo").exists());
        boolean cascade = !Boolean.FALSE.equals(args.get("cascade"));
        var buffers = new EditorBuffers();
        buffers.requireSaved(extMdoFile);
        if (cascade && !dependencies.isEmpty()) {
            var borrower = new MdObjectBorrower(projectManager, bmModelManager);
            for (String dependency : dependencies) borrower.ensureReference(extIProject, dependency);
        }
        byte[] baseline = XmlFiles.serialize(sourceForm);

        IFile module = formFolder.getFile("Module.bsl");
        String adoptedFormUuid = FileEditLocks.withLocks(List.of(extMdoFile, extBaseForm, extForm, module), () -> {
            if (baseFormFile.getModificationStamp() != baseStamp) throw new ToolException("Форма основы изменилась во время заимствования");
            buffers.requireSaved(extMdoFile);
            Document owner = XmlFiles.read(extMdoFile);
            NestedAdoption.requireSameSource(owner.getDocumentElement(), baseDoc.getDocumentElement());
            if (findFormElementByName(owner.getDocumentElement(), formName) != null) {
                throw new ToolException("form '" + formName + "' already borrowed in extension");
            }
            writeAdoptedFormFiles(baseline, formFolder, baseFormFolder, extBaseForm, extForm);
            return appendBorrowedFormEntry(extMdoFile, owner, formName, baseFormUuid);
        });

        // BM sync
        BmSyncWaiter.refresh(extIProject);
        BmSyncWaiter.awaitModelOrWarnNoRefresh(bmModelManager, extIProject);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("project",         projectName);
        result.put("formFqn",         parentFqn + ".Form." + formName);
        result.put("adoptedFormUuid", adoptedFormUuid);
        result.put("baseFormUuid",    baseFormUuid);
        result.put("mdoPath",         mdoRel);
        result.put("dependencies", dependencies);
        result.put("cascade", cascade);
        result.put("formFiles",       List.of(
                formFolderRel + "/BaseForm/Form.form",
                formFolderRel + "/Form.form",
                formFolderRel + "/Module.bsl"));
        return result;
    }

    private static void ensureFolder(IFolder folder) throws CoreException {
        if (folder.exists()) return;
        if (folder.getParent() instanceof IFolder parent) ensureFolder(parent);
        folder.create(/*force*/ false, /*local*/ true, new NullProgressMonitor());
    }

    private static byte[] readAll(IFile file) throws java.io.IOException, CoreException {
        try (java.io.InputStream in = file.getContents()) {
            return in.readAllBytes();
        }
    }

    private static String findBaseFormUuid(Document doc, String formName) {
        NodeList list = doc.getElementsByTagName("forms");
        for (int i = 0; i < list.getLength(); i++) {
            Element f = (Element) list.item(i);
            if (formName.equals(childText(f, "name"))) {
                return f.getAttribute("uuid");
            }
        }
        return null;
    }

    static Element findFormElementByName(Element root, String formName) {
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && "forms".equals(k.getNodeName())
                    && formName.equals(childText((Element) k, "name"))) {
                return (Element) k;
            }
        }
        return null;
    }

    /** Дописывает запись формы в родительский .mdo расширения; вызывается под замком файла. */
    private static String appendBorrowedFormEntry(IFile extMdoFile, Document extDoc, String formName, String baseFormUuid)
            throws ToolException {
        Element extRoot = extDoc.getDocumentElement();

        String adoptedFormUuid = UUID.randomUUID().toString();
        Element forms = extDoc.createElement("forms");
        forms.setAttribute("uuid", adoptedFormUuid);
        forms.setAttribute("extendedConfigurationObject", baseFormUuid);
        appendText(extDoc, forms, "name", formName);
        appendText(extDoc, forms, "objectBelonging", "Adopted");
        Element ext = extDoc.createElement("extension");
        ext.setAttributeNS(XSI_NS, "xsi:type", "mdclassExtension:BasicFormExtension");
        appendText(extDoc, ext, "extendedConfigurationObject", "Checked");
        appendText(extDoc, ext, "form", "Extended");
        forms.appendChild(ext);

        // Insert at end of root
        extRoot.appendChild(forms);
        XmlFiles.write(extMdoFile, extDoc, false);
        return adoptedFormUuid;
    }

    /** Кладёт пару .form и пустой модуль рядом; вызывается под замком обоих .form. */
    private static void writeAdoptedFormFiles(byte[] strippedBytes, IFolder formFolder, IFolder baseFormFolder,
            IFile extBaseForm, IFile extForm) throws ToolException {
        // 2026-05-18 fix: без .form файлов на диске EDT-редактор формы падает
        // «Блокирующая». Adopted-форма требует:
        //   Forms/<name>/BaseForm/Form.form  — копия base Form.form (read-only baseline)
        //   Forms/<name>/Form.form           — extension overlay (изначально copy base)
        //   Forms/<name>/Module.bsl          — extension module (изначально пустой)
        // Модуль расширения создаётся пустым, обе версии формы строятся из одной копии основы.
        try {
            ensureFolder(formFolder);
            ensureFolder(baseFormFolder);

            IFile extModule   = formFolder.getFile("Module.bsl");

            for (IFile target : List.of(extBaseForm, extForm)) {
                if (!target.exists()) {
                    target.create(new ByteArrayInputStream(strippedBytes), false, new NullProgressMonitor());
                } else if (!java.util.Arrays.equals(readAll(target), strippedBytes)) {
                    throw new ToolException("На месте заимствуемой формы есть другой файл: " + target.getFullPath());
                }
            }
            if (!extModule.exists()) {
                extModule.create(new java.io.ByteArrayInputStream(new byte[0]), true, new NullProgressMonitor());
            }
        } catch (CoreException | IOException e) {
            throw new ToolException("failed to write adopted form files: " + e.getMessage());
        }
    }

    private static void appendText(Document doc, Element parent, String tag, String text) {
        Element e = doc.createElement(tag);
        e.setTextContent(text);
        parent.appendChild(e);
    }

    private static String childText(Element parent, String tag) {
        NodeList n = parent.getChildNodes();
        for (int i = 0; i < n.getLength(); i++) {
            Node node = n.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && tag.equals(node.getNodeName())
                    && node.getParentNode() == parent) {
                return node.getTextContent();
            }
        }
        return null;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
