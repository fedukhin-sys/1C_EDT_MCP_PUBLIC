package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.wiring.ServiceAccess;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Stage 8d — заимствование (adopt) MdObject'а из base configuration в extension.
 *
 * <p>Шаги:
 * <ol>
 *   <li>Resolve parent project через {@link IExtensionProject#getParent()}.</li>
 *   <li>Прочитать base {@code .mdo}, извлечь {@code uuid} + {@code <producedTypes>}.</li>
 *   <li>Сгенерировать adopted {@code .mdo}:
 *     <ul>
 *       <li>{@code uuid="<NEW>"}, {@code extendedConfigurationObject="<BASE_UUID>"}</li>
 *       <li>{@code <producedTypes>} — те же tag'и, но все {@code typeId}/{@code valueTypeId} заново random.</li>
 *       <li>{@code <name>X</name>}</li>
 *       <li>{@code <objectBelonging>Adopted</objectBelonging>}</li>
 *       <li>{@code <extension xsi:type="mdclassExtension:<Kind>Extension">
 *           <extendedConfigurationObject>Checked</extendedConfigurationObject>
 *           </extension>}</li>
 *     </ul>
 *   </li>
 *   <li>Добавить ссылку в extension's {@code Configuration.mdo} (e.g. {@code <catalogs>Catalog.X</catalogs>}).</li>
 *   <li>refreshLocal + {@link IBmModelManager#waitModelSynchronization} для BM sync.</li>
 * </ol>
 *
 * <p>Sub-borrow (Form/TabularSection/EnumValue) — отдельная задача. Этот tool
 * только адоптирует top-level объект; sub-elements остаются «как в base» —
 * extension может дальше редактировать их через специальные tools.
 */
@Singleton
public class MdObjectBorrower {

    private static final String MDCLASS_NS     = "http://g5.1c.ru/v8/dt/metadata/mdclass";
    private static final String MDCLASS_EXT_NS = "http://g5.1c.ru/v8/dt/metadata/mdclass/extension";
    private static final String XSI_NS         = "http://www.w3.org/2001/XMLSchema-instance";

    /**
     * Метаданные для одного kind: имя папки в src/, имя plural-property в Configuration.mdo,
     * имя extension-типа.
     */
    public record KindMeta(String folder, String pluralProp, String extType) { }

    /** Поддерживаемые kinds. */
    private static final Map<String, KindMeta> KINDS = new LinkedHashMap<>();
    static {
        // С producedTypes
        KINDS.put("Catalog",                    new KindMeta("Catalogs",                    "catalogs",                    "CatalogExtension"));
        KINDS.put("Document",                   new KindMeta("Documents",                   "documents",                   "DocumentExtension"));
        KINDS.put("Enum",                       new KindMeta("Enums",                       "enums",                       "EnumExtension"));
        KINDS.put("InformationRegister",        new KindMeta("InformationRegisters",        "informationRegisters",        "InformationRegisterExtension"));
        KINDS.put("AccumulationRegister",       new KindMeta("AccumulationRegisters",       "accumulationRegisters",       "AccumulationRegisterExtension"));
        KINDS.put("DataProcessor",              new KindMeta("DataProcessors",              "dataProcessors",              "DataProcessorExtension"));
        KINDS.put("Report",                     new KindMeta("Reports",                     "reports",                     "ReportExtension"));
        KINDS.put("BusinessProcess",            new KindMeta("BusinessProcesses",           "businessProcesses",           "BusinessProcessExtension"));
        KINDS.put("Task",                       new KindMeta("Tasks",                       "tasks",                       "TaskExtension"));
        KINDS.put("ChartOfAccounts",            new KindMeta("ChartsOfAccounts",            "chartsOfAccounts",            "ChartOfAccountsExtension"));
        KINDS.put("ChartOfCalculationTypes",    new KindMeta("ChartsOfCalculationTypes",    "chartsOfCalculationTypes",    "ChartOfCalculationTypesExtension"));
        KINDS.put("ChartOfCharacteristicTypes", new KindMeta("ChartsOfCharacteristicTypes", "chartsOfCharacteristicTypes", "ChartOfCharacteristicTypesExtension"));
        KINDS.put("ExchangePlan",               new KindMeta("ExchangePlans",               "exchangePlans",               "ExchangePlanExtension"));
        KINDS.put("DocumentJournal",            new KindMeta("DocumentJournals",            "documentJournals",            "DocumentJournalExtension"));
        // Без producedTypes
        KINDS.put("Role",                       new KindMeta("Roles",                       "roles",                       "RoleExtension"));
        KINDS.put("StyleItem",                  new KindMeta("StyleItems",                  "styleItems",                  "StyleItemExtension"));
        KINDS.put("CommonModule",               new KindMeta("CommonModules",               "commonModules",               "CommonModuleExtension"));
        KINDS.put("CommonForm",                 new KindMeta("CommonForms",                 "commonForms",                 "CommonFormExtension"));
        KINDS.put("CommonPicture",              new KindMeta("CommonPictures",              "commonPictures",              "CommonPictureExtension"));
        KINDS.put("Constant",                   new KindMeta("Constants",                   "constants",                   "ConstantExtension"));
        KINDS.put("Subsystem",                  new KindMeta("Subsystems",                  "subsystems",                  "SubsystemExtension"));
    }

    /**
     * Kind'ы, которые умеет заимствовать этот класс.
     *
     * <p>Открыто наружу, чтобы {@link MdObjectRegistry} можно было сверять с этим списком тестом:
     * их рассинхрон уже приводил к тому, что заимствованные объекты были невидимы для
     * {@code list_md_objects} и {@code get_md_object}.
     */
    public static java.util.Set<String> supportedKinds() {
        return java.util.Collections.unmodifiableSet(KINDS.keySet());
    }

    /**
     * Имя папки в {@code src/} для kind'а по версии этого класса.
     *
     * <p>Открыто наружу ради теста-сверки с {@link MdObjectRegistry#folderName}: своя карта
     * здесь осталась потому, что {@link KindMeta} несёт ещё ns-prefix и имя extension-типа,
     * но имена папок в двух картах обязаны совпадать — иначе borrow положит объект не туда,
     * где его ищут остальные инструменты.
     */
    public static String folderOf(String kind) {
        KindMeta meta = KINDS.get(kind);
        return meta == null ? null : meta.folder();
    }

    public record BorrowResult(String project, String fqn, String adoptedUuid,
                                String baseUuid, String mdoPath,
                                List<String> cascadedOwners) {
        public BorrowResult(String project, String fqn, String adoptedUuid,
                            String baseUuid, String mdoPath) {
            this(project, fqn, adoptedUuid, baseUuid, mdoPath, List.of());
        }
    }

    private final IV8ProjectManager projectManager;
    private final IBmModelManager   bmModelManager;

    @Inject
    public MdObjectBorrower(IV8ProjectManager projectManager, IBmModelManager bmModelManager) {
        this.projectManager = projectManager;
        this.bmModelManager = bmModelManager;
    }

    public BorrowResult borrow(IProject extIProject, String fqn) throws ToolException {
        return borrow(extIProject, fqn, new HashSet<>(), false);
    }

    /** Повторный каскад принимает уже заимствованный объект с тем же UUID основы. */
    public BorrowResult ensureReference(IProject extension, String fqn) throws ToolException {
        return borrow(extension, fqn, new HashSet<>(), true);
    }

    /**
     * Внутренний рекурсивный borrow с visited-set для каскадного обхода owner-цепочек
     * (Bug A1, 2026-05-31). Catalog с {@code <owners>} требует, чтобы хотя бы один owner
     * был тоже adopted в extension'е, иначе deploy валится «нельзя добавлять без загрузки
     * родительского». Cascade: при borrow X — auto-borrow всех owners X, которых ещё нет.
     */
    private BorrowResult borrow(IProject extIProject, String fqn, Set<String> visited, boolean reuse)
            throws ToolException {
        // Parse fqn
        String[] path = fqn.split("\\.", -1);
        if (path.length < 2) throw new ToolException("Ожидается Kind.Name: " + fqn);
        for (String part : path) {
            if (!MdNames.isValid(part)) throw new ToolException("Некорректное имя метаданных: " + part);
        }
        String kind = path[0];
        String name = path[1];
        KindMeta meta = KINDS.get(kind);
        if (meta == null) {
            throw new ToolException("kind '" + kind + "' is not supported for borrow; supported: " + KINDS.keySet());
        }

        // Resolve extension + base
        IV8Project extV8 = projectManager.getProject(extIProject);
        if (!(extV8 instanceof IExtensionProject extProject)) {
            throw new ToolException("project '" + extIProject.getName()
                    + "' is not an Extension project — borrow_md_object works only for extensions");
        }
        IConfigurationProject baseProject = extProject.getParent();
        if (baseProject == null) {
            throw new ToolException("extension '" + extIProject.getName() + "' has no parent configuration");
        }
        IProject baseIProject = baseProject.getProject();

        // Already borrowed?
        IFile adoptedFile = extIProject.getFile("src/" + meta.folder + "/" + name + "/" + name + ".mdo");
        // Read base .mdo
        IFile baseFile = baseIProject.getFile("src/" + meta.folder + "/" + name + "/" + name + ".mdo");
        if (!baseFile.exists()) {
            throw new ToolException(kind + "." + name + " not found in base configuration '"
                    + baseIProject.getName() + "' at " + baseFile.getFullPath());
        }
        Document baseDoc = XmlFiles.read(baseFile);
        Element baseRoot = baseDoc.getDocumentElement();
        String baseUuid = baseRoot.getAttribute("uuid");
        if (baseUuid == null || baseUuid.isEmpty()) {
            throw new ToolException("base " + kind + "." + name + " has no 'uuid' attribute on root");
        }

        IFile registry = extIProject.getFile("src/Configuration/Configuration.mdo");
        if (!adoptedFile.exists()) new EditorBuffers().requireSaved(registry);
        if (path.length > 2) {
            var sources = NestedAdoption.sources(baseRoot, path);
            ensureReference(extIProject, kind + "." + name);
            var nested = FileEditLocks.withLock(adoptedFile, () -> {
                new EditorBuffers().requireSaved(adoptedFile);
                Document dest = XmlFiles.read(adoptedFile);
                NestedAdoption.requireSameSource(dest.getDocumentElement(), baseRoot);
                var result = NestedAdoption.apply(dest.getDocumentElement(), sources);
                if (result.changed()) XmlFiles.write(adoptedFile, dest, false);
                return result;
            });
            if (nested.changed()) BmSyncWaiter.awaitModelOrWarn(bmModelManager, extIProject);
            return new BorrowResult(extIProject.getName(), fqn, nested.uuid(),
                    sources.get(sources.size() - 1).getAttribute("uuid"), adoptedFile.getProjectRelativePath().toPortableString());
        }
        if (adoptedFile.exists()) {
            Element existing = XmlFiles.read(adoptedFile).getDocumentElement();
            NestedAdoption.requireSameSource(existing, baseRoot);
            // Повтор после сбоя регистрации восстанавливает запись уже созданного объекта с тем же UUID основы.
            boolean repaired = addToExtConfiguration(extIProject, meta.pluralProp, fqn);
            if (!repaired && !reuse) throw new ToolException(fqn + " already borrowed in extension '" + extIProject.getName() + "'");
            if (repaired) BmSyncWaiter.awaitModelOrWarn(bmModelManager, extIProject);
            return new BorrowResult(extIProject.getName(), fqn, existing.getAttribute("uuid"), baseUuid,
                    adoptedFile.getProjectRelativePath().toPortableString());
        }
        if ("Role".equals(kind) || "StyleItem".equals(kind)) {
            return FileEditLocks.withLock(adoptedFile, () -> adoptWithEdt(extProject, baseIProject, fqn, baseRoot, adoptedFile));
        }

        // A1 fix (cascade owners): для Catalog читаем <owners> из base. Для каждого
        // owner-fqn, который НЕ заимствован в extension'е и НЕ адаптирован уже —
        // borrow его рекурсивно (visited-set против циклов). Без этого Catalog с
        // owner-родителем валится на deploy «нельзя добавлять без загрузки родительского».
        List<String> ownersFqns = ("Catalog".equals(kind)) ? readOwners(baseRoot) : List.of();
        List<String> cascaded = new ArrayList<>();
        visited.add(fqn);
        for (String ownerFqn : ownersFqns) {
            if (visited.contains(ownerFqn)) continue;
            // Owner FQN format: "Catalog.X"
            int odot = ownerFqn.indexOf('.');
            if (odot <= 0) continue;
            String oName = ownerFqn.substring(odot + 1);
            IFile ownerAdopted = extIProject.getFile("src/Catalogs/" + oName + "/" + oName + ".mdo");
            if (ownerAdopted.exists()) continue; // уже borrowed
            try {
                borrow(extIProject, ownerFqn, visited, true);
                cascaded.add(ownerFqn);
            } catch (ToolException e) {
                throw new ToolException("cascade borrow of owner '" + ownerFqn + "' failed: "
                        + e.getMessage());
            }
        }

        // Build adopted doc
        String adoptedUuid = UUID.randomUUID().toString();
        Document adoptedDoc = buildAdoptedDoc(baseRoot, kind, name, adoptedUuid, baseUuid, meta,
                ownersFqns);

        XmlFiles.copyEol(baseDoc, adoptedDoc);

        // Write adopted .mdo
        try {
            ensureFolder((IFolder) adoptedFile.getParent());
        } catch (CoreException e) {
            throw new ToolException("failed to create folder for " + adoptedFile.getFullPath()
                    + ": " + e.getMessage());
        }
        // Проверка выше без замка: два параллельных заимствования одного объекта прошли бы её оба,
        // и второе затёрло бы первое с другим uuid. Решает повтор под замком файла.
        FileEditLocks.withLock(adoptedFile, () -> {
            if (adoptedFile.exists()) {
                throw new ToolException(kind + "." + name + " already borrowed in extension '"
                        + extIProject.getName() + "'");
            }
            XmlFiles.write(adoptedFile, adoptedDoc, !adoptedFile.exists());
            return null;
        });

        // CommonForm: kind содержит inline-nested Form.form + Module.bsl, которые
        // .mdo skeleton не передаёт. Без них редактор формы зависает и Enterprise
        // показывает пустую форму. Эталон полного borrow — реальные extensions:
        // 4 файла (.mdo с <form>Extended</form>, Form.form, BaseForm/Form.form, Module.bsl).
        if ("CommonForm".equals(kind)) {
            copyCommonFormFiles(baseIProject, extIProject, name);
        }

        // Update extension Configuration.mdo
        addToExtConfiguration(extIProject, meta.pluralProp, kind + "." + name);

        // BM sync
        BmSyncWaiter.refresh(extIProject);
        BmSyncWaiter.awaitModelOrWarnNoRefresh(bmModelManager, extIProject);

        return new BorrowResult(extIProject.getName(), fqn, adoptedUuid, baseUuid,
                "src/" + meta.folder + "/" + name + "/" + name + ".mdo",
                Collections.unmodifiableList(cascaded));
    }

    private BorrowResult adoptWithEdt(IExtensionProject extension, IProject base, String fqn,
                                      Element baseRoot, IFile file) throws ToolException {
        String baseUuid = baseRoot.getAttribute("uuid");
        IProject project = file.getProject();
        IModelObjectAdopter adopter = ServiceAccess.get(IModelObjectAdopter.class);
        if (adopter == null) throw new ToolException("В EDT недоступен сервис IModelObjectAdopter");
        // adoptAndAttach открывает собственную глобальную транзакцию после выхода из читающей.
        MdObject source = bmModelManager.executeReadOnlyTask(base,
                (IBmSingleNamespaceTask<MdObject>) tx -> (MdObject) tx.getTopObjectByFqn(fqn));
        if (source == null || !baseUuid.equals(String.valueOf(source.getUuid()))) {
            throw new ToolException("Модель основы не синхронизирована для " + fqn);
        }
        if (file.exists() || adopter.isAdopted(source, extension)) {
            throw new ToolException(fqn + " already borrowed in extension '" + project.getName() + "'");
        }
        if (!adopter.isAdoptable(source)) throw new ToolException("EDT не поддерживает заимствование " + fqn);
        MdObject adopted;
        try {
            adopted = adopter.adoptAndAttach(source, extension, new NullProgressMonitor());
        } catch (CoreException e) {
            throw new ToolException("Ошибка заимствования " + fqn + ": " + e.getMessage(), e);
        }
        String path = file.getProjectRelativePath().toPortableString();
        if (adopted == null || !BmSyncWaiter.awaitFile(project, path, 15000)) {
            throw new ToolException("EDT не подтвердил сохранение заимствованного " + fqn + " в " + path);
        }
        Element saved = XmlFiles.read(file).getDocumentElement();
        verifyNativeAdoption(baseRoot, saved);
        String uuid = saved.getAttribute("uuid");
        if (!uuid.equals(String.valueOf(adopted.getUuid()))) throw new ToolException("Не совпали UUID модели и .mdo для " + fqn);
        if ("Role".equals(baseRoot.getLocalName()) && !file.getParent().getFile(new org.eclipse.core.runtime.Path("Rights.rights")).exists()) {
            throw new ToolException("EDT не сохранил Rights.rights для " + fqn);
        }
        return new BorrowResult(project.getName(), fqn, uuid, baseUuid, path);
    }

    /** Проверяет сериализованное состояние тех видов, которые заимствует штатный сервис. */
    public static void verifyNativeAdoption(Element base, Element target) throws ToolException {
        NestedAdoption.requireSameSource(target, base);
        boolean role = "Role".equals(base.getLocalName());
        Element ext = firstChildByName(target, "extension");
        String feature = role ? "rights" : "type";
        Element state = ext == null ? null : firstChildByName(ext, feature);
        if (state == null || !(role ? "Extended" : "Checked").equals(state.getTextContent())) {
            throw new ToolException("В заимствованном .mdo не подтверждено свойство " + feature);
        }
        if (!role) {
            Element sourceType = firstChildByName(base, "type");
            Element targetType = firstChildByName(target, "type");
            String before = sourceType == null ? "Color" : sourceType.getTextContent();
            String after = targetType == null ? "Color" : targetType.getTextContent();
            if (!before.equals(after)) throw new ToolException("Тип элемента стиля отличается от основы");
        }
    }

    /** Читает {@code <owners>Catalog.X</owners>} child-элементы корня base catalog .mdo. */
    private static List<String> readOwners(Element baseRoot) {
        List<String> out = new ArrayList<>();
        NodeList kids = baseRoot.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE) continue;
            if (!"owners".equals(k.getNodeName())) continue;
            if (k.getParentNode() != baseRoot) continue;
            String txt = k.getTextContent();
            if (txt != null && !txt.isBlank()) out.add(txt.trim());
        }
        return out;
    }

    // -------------------------------------------------------------------------

    private static Document buildAdoptedDoc(Element baseRoot, String kind, String name,
                                            String adoptedUuid, String baseUuid,
                                            KindMeta meta, List<String> ownersFqns)
            throws ToolException {
        Document doc;
        try {
            doc = newDocumentBuilder().newDocument();
        } catch (ParserConfigurationException e) {
            throw new ToolException("failed to create XML doc: " + e.getMessage());
        }
        Element root = doc.createElementNS(MDCLASS_NS, "mdclass:" + kind);
        root.setAttribute("xmlns:xsi", XSI_NS);
        root.setAttribute("xmlns:mdclass", MDCLASS_NS);
        root.setAttribute("xmlns:mdclassExtension", MDCLASS_EXT_NS);
        root.setAttribute("uuid", adoptedUuid);
        root.setAttribute("extendedConfigurationObject", baseUuid);
        doc.appendChild(root);

        // producedTypes — те же tag'и, но новые UUIDs
        Element basePT = firstChildByName(baseRoot, "producedTypes");
        if (basePT != null) {
            Element pt = doc.createElement("producedTypes");
            NodeList kids = basePT.getChildNodes();
            for (int i = 0; i < kids.getLength(); i++) {
                Node k = kids.item(i);
                if (k.getNodeType() != Node.ELEMENT_NODE) continue;
                Element copy = doc.createElement(k.getNodeName());
                copy.setAttribute("typeId", UUID.randomUUID().toString());
                copy.setAttribute("valueTypeId", UUID.randomUUID().toString());
                pt.appendChild(copy);
            }
            root.appendChild(pt);
        }

        appendText(doc, root, "name", name);
        appendText(doc, root, "objectBelonging", "Adopted");

        // A1 fix: Catalog с <owners> — копируем owner-ссылки из base в adopted.
        // Документирует ownership-связь и помогает платформе резолвить «нельзя
        // добавлять без загрузки родительского». Cascade-borrow гарантирует, что
        // owner-catalog тоже adopted в этом extension'е.
        if (ownersFqns != null && !ownersFqns.isEmpty()) {
            for (String owner : ownersFqns) {
                appendText(doc, root, "owners", owner);
            }
        }

        Element ext = doc.createElement("extension");
        ext.setAttributeNS(XSI_NS, "xsi:type", "mdclassExtension:" + meta.extType);
        appendText(doc, ext, "extendedConfigurationObject", "Checked");
        // CommonForm — обязательный <form>Extended</form> в extension block,
        // без него EDT не понимает что форма расширяется (skeleton-only режим
        // ломает редактор и runtime).
        if ("CommonForm".equals(kind)) {
            appendText(doc, ext, "form", "Extended");
        }
        root.appendChild(ext);
        if ("CommonModule".equals(kind)) {
            for (String flag : List.of("global", "clientManagedApplication", "server", "externalConnection",
                    "serverCall", "clientOrdinaryApplication")) {
                appendText(doc, ext, flag, "Checked");
                Element value = firstChildByName(baseRoot, flag);
                if (value != null) root.appendChild(doc.importNode(value, true));
            }
        }

        return doc;
    }

    /** Обе версии общей формы получают одинаковое описание заимствования. Модуль расширения начинается пустым. */
    private static void copyCommonFormFiles(IProject baseProject, IProject extProject, String name)
            throws ToolException {
        IFile baseFormFile = baseProject.getFile("src/CommonForms/" + name + "/Form.form");
        if (baseFormFile.exists()) {
            IFile extFormFile     = extProject.getFile("src/CommonForms/" + name + "/Form.form");
            IFile extBaseFormFile = extProject.getFile("src/CommonForms/" + name + "/BaseForm/Form.form");
            try {
                ensureFolder((IFolder) extFormFile.getParent());
                ensureFolder((IFolder) extBaseFormFile.getParent());
            } catch (CoreException e) {
                throw new ToolException("failed to create CommonForm folders: " + e.getMessage());
            }
            FileEditLocks.withLocks(List.of(extFormFile, extBaseFormFile), () -> {
                Document form = XmlFiles.read(baseFormFile);
                FormAdoptionStripper.strip(form);
                XmlFiles.write(extFormFile, form, !extFormFile.exists());
                XmlFiles.write(extBaseFormFile, form, !extBaseFormFile.exists());
                return null;
            });
        }
        IFile extModule = extProject.getFile("src/CommonForms/" + name + "/Module.bsl");
        if (!extModule.exists()) {
            try {
                ensureFolder((IFolder) extModule.getParent());
                extModule.create(new ByteArrayInputStream(new byte[0]), true, new NullProgressMonitor());
            } catch (CoreException e) {
                throw new ToolException("failed to create empty Module.bsl: " + e.getMessage());
            }
        }
    }

    /**
     * Добавить {@code <pluralProp>Kind.Name</pluralProp>} в extension Configuration.mdo.
     * Якорь: после последнего существующего {@code <pluralProp>} элемента (если есть),
     * иначе append at end of root.
     */
    private static boolean addToExtConfiguration(IProject extProject, String pluralProp, String fqn)
            throws ToolException {
        IFile cfgFile = extProject.getFile("src/Configuration/Configuration.mdo");
        if (!cfgFile.exists()) {
            throw new ToolException("extension Configuration.mdo not found at " + cfgFile.getFullPath());
        }
        // Несколько заимствований подряд правят один Configuration.mdo: цикл целиком под замком.
        return FileEditLocks.withLock(cfgFile, () -> {
            Document doc = XmlFiles.read(cfgFile);
            Element root = doc.getDocumentElement();

            // Dup check
            NodeList existing = root.getElementsByTagName(pluralProp);
            for (int i = 0; i < existing.getLength(); i++) {
                if (fqn.equals(existing.item(i).getTextContent())) {
                    return false; // idempotent — already listed
                }
            }

            new EditorBuffers().requireSaved(cfgFile);
            Element entry = doc.createElement(pluralProp);
            entry.setTextContent(fqn);

            // Insert after last existing <pluralProp> element if any; else append at end
            Node anchor = null;
            if (existing.getLength() > 0) {
                anchor = existing.item(existing.getLength() - 1).getNextSibling();
            }
            if (anchor != null) root.insertBefore(entry, anchor);
            else                root.appendChild(entry);

            XmlFiles.write(cfgFile, doc, !cfgFile.exists());
            return true;
        });
    }

    // --- XML helpers ---

    private static DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        return dbf.newDocumentBuilder();
    }

    private static void appendText(Document doc, Element parent, String tag, String text) {
        Element e = doc.createElement(tag);
        e.setTextContent(text);
        parent.appendChild(e);
    }

    private static Element firstChildByName(Element parent, String tag) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) {
                return (Element) k;
            }
        }
        return null;
    }

    private static void ensureFolder(IFolder folder) throws CoreException {
        if (folder.exists()) return;
        if (folder.getParent() instanceof IFolder parent) ensureFolder(parent);
        folder.create(/*force*/ false, /*local*/ true, new NullProgressMonitor());
    }
}
