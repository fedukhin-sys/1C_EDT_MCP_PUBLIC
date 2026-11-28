package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;

/**
 * DOM-based editor для <code>&lt;Owner&gt;.mdo</code> файлов (Catalog/Document/etc).
 * Поддерживает Stage 8e операции: добавление TabularSection + колонок к нему.
 *
 * <p>Параллель {@code FormFileEditor} для form-XML — но работает с parent-MdObject .mdo.
 * Использует raw DOM (не EMF), чтобы не зависеть от BM-транзакции.
 */
@Singleton
public class MdoFileEditor {

    /** Spec для add_tabular_section. */
    public record TabularSectionSpec(String name) { }

    /** Spec для добавления column в TabularSection. */
    public record TsAttributeSpec(String tsName, String name, String type) { }

    /** Spec для добавления root-level &lt;attributes&gt; в parent .mdo (Catalog/Document/etc). */
    /**
     * @param types один или несколько type-выражений; несколько — составной тип
     */
    public record MdAttributeSpec(String name, List<String> types) {
        /** Реквизит одного типа. */
        public MdAttributeSpec(String name, String type) {
            this(name, List.of(type));
        }

        /** Первый тип — для совместимости со старыми вызовами/тестами. */
        public String type() {
            return types.get(0);
        }
    }

    /**
     * Spec для добавления Attribute/Dimension/Resource в Register .mdo
     * (AccumulationRegister/InformationRegister).
     *
     * <p>{@code types} — список type-выражений (для multi-type Dimension AccReg типично
     * передавать несколько DocumentRef.X — каждый записывается отдельным
     * {@code <types>X</types>} элементом). Qualifiers (numberQualifiers/stringQualifiers/
     * dateQualifiers) пишутся ТОЛЬКО для первого типа списка, как в каноническом .mdo.
     */
    public record RegisterAttrSpec(String role, String name, List<String> types) {
        public RegisterAttrSpec {
            if (role == null
                    || !(role.equals("Attribute") || role.equals("Dimension") || role.equals("Resource"))) {
                throw new IllegalArgumentException("role must be Attribute|Dimension|Resource, got: " + role);
            }
            if (types == null || types.isEmpty()) {
                throw new IllegalArgumentException("types must be non-empty");
            }
        }
    }

    private final IBmModelManager bmModelManager;
    private final EditGate gate;

    @Inject
    public MdoFileEditor(IBmModelManager bmModelManager) {
        this(bmModelManager, bmModelManager == null ? null : EditGate.forModel(bmModelManager));
    }

    /** Test seam. */
    public MdoFileEditor() { this(null); }

    /** Test seam. */
    public MdoFileEditor(IBmModelManager bmModelManager, EditGate gate) {
        this.bmModelManager = bmModelManager;
        this.gate = gate;
    }

    /**
     * Гейт для инструмента, который пишет соседние файлы до правки {@code .mdo}: отказ обязан прийти
     * раньше первой записи, иначе рядом с объектом на поддержке остался бы осиротевший файл.
     */
    public void requireEditable(IFile mdoFile) throws ToolException {
        if (gate != null) {
            gate.requireEditable(mdoFile.getProject(), mdoFile);
        }
    }

    /**
     * Добавить inline {@code <tabularSections>} block в parent .mdo.
     * Anchor: вставляется перед {@code <forms>} / {@code <commands>} / {@code <commandInterface>},
     * иначе append at end.
     */
    public void addTabularSection(IFile mdoFile, TabularSectionSpec spec) throws ToolException {
        edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            // Имя: идентификатор 1С, единственное в области имён объекта (T97).
            MdNames.requireValid(spec.name);
            MdNames.requireUniqueIn(doc, spec.name);

            Element ts = doc.createElement("tabularSections");
            ts.setAttribute("uuid", UUID.randomUUID().toString());

            // producedTypes: objectType + rowType (для TabularSection)
            Element pt = doc.createElement("producedTypes");
            Element objType = doc.createElement("objectType");
            objType.setAttribute("typeId",      UUID.randomUUID().toString());
            objType.setAttribute("valueTypeId", UUID.randomUUID().toString());
            pt.appendChild(objType);
            Element rowType = doc.createElement("rowType");
            rowType.setAttribute("typeId",      UUID.randomUUID().toString());
            rowType.setAttribute("valueTypeId", UUID.randomUUID().toString());
            pt.appendChild(rowType);
            ts.appendChild(pt);

            appendText(doc, ts, "name", spec.name);

            // Anchor
            Node anchor = firstChildByName(root, "forms");
            if (anchor == null) anchor = firstChildByName(root, "commands");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(ts, anchor);
            else                root.appendChild(ts);

            save(mdoFile, doc);
            return null;
        });
    }

    /**
     * Добавить inline {@code <attributes>} (column) в существующую {@code <tabularSections>}.
     * type-выражения те же что в add_attribute (String(N), Number(P,S), CatalogRef.X, ...).
     */
    public void addTabularSectionAttribute(IFile mdoFile, TsAttributeSpec spec) throws ToolException {
        edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            Element ts = findTabularSection(root, spec.tsName);
            if (ts == null) {
                throw new ToolException("tabular section '" + spec.tsName + "' not found in " + mdoFile.getName());
            }

            // Колонка: идентификатор 1С, единственная в табличной части (T97).
            MdNames.requireValid(spec.name);
            MdNames.requireUniqueIn(ts, spec.name, false);

            Element attr = doc.createElement("attributes");
            attr.setAttribute("uuid", UUID.randomUUID().toString());
            attr.appendChild(buildType(doc, spec.type));
            appendText(doc, attr, "name", spec.name);

            ts.appendChild(attr);
            save(mdoFile, doc);
            return null;
        });
    }

    /**
     * Добавить root-level {@code <attributes>} block в parent .mdo
     * (Catalog/Document/BusinessProcess/Task/ChartOfX).
     *
     * <p>2026-05-18 fix: AttributeFactory (BM-based) генерировал {@code <type>}
     * без {@code <types>X</types>} элемента из-за «отложенной» wiring
     * IEObjectTypeContainer (комментарий в коде). EDT-валидатор затем
     * жаловался «Тип не установлен». DOM-route обходит проблему: пишем XML
     * вручную с правильным {@code <types>X</types>}, как делает каноник.
     */
    public void addMdObjectAttribute(IFile mdoFile, MdAttributeSpec spec) throws ToolException {
        edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            // Имя: идентификатор 1С, единственное в области имён объекта: реквизиты, измерения, ресурсы,
            // табличные части и стандартные реквизиты без учёта регистра (T97).
            MdNames.requireValid(spec.name);
            MdNames.requireUniqueIn(doc, spec.name);

            Element attr = doc.createElement("attributes");
            attr.setAttribute("uuid", UUID.randomUUID().toString());
            // buildMultiType, а не buildType: раньше брался только первый тип, и составной тип
            // реквизита молча превращался в одиночный — при том, что для регистров он писался честно.
            attr.appendChild(buildMultiType(doc, spec.types));
            appendText(doc, attr, "name", spec.name);

            // Anchor: insert before tabularSections/forms/commands/commandInterface/extInfo
            Node anchor = firstChildByName(root, "tabularSections");
            if (anchor == null) anchor = firstChildByName(root, "forms");
            if (anchor == null) anchor = firstChildByName(root, "commands");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(attr, anchor);
            else                root.appendChild(attr);

            save(mdoFile, doc);
            return null;
        });
    }

    /**
     * Добавить inline {@code <attributes>} / {@code <dimensions>} / {@code <resources>}
     * в Register .mdo (AccumulationRegister/InformationRegister).
     *
     * <p>2026-05-18 v1.10.2 fix (Bug #2): AttributeFactory (BM-based) для Register kinds
     * писал пустой {@code <type/>} для REF-типов на Dimension (DocumentRef.X). EDT-валидатор
     * формально не флагит «Тип не установлен», но Dimension de-facto бесполезен — нельзя
     * записать в него движения. DOM-route обходит проблему: пишем XML вручную с правильным
     * {@code <types>DocumentRef.X</types>}, как делает каноник.
     *
     * <p>Для Dimension с несколькими типами (DocumentRef.X|DocumentRef.Y) в одной строке —
     * вставляем несколько {@code <types>} элементов.
     */
    public void addRegisterAttribute(IFile mdoFile, RegisterAttrSpec spec) throws ToolException {
        edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            String tag = switch (spec.role) {
                case "Attribute" -> "attributes";
                case "Dimension" -> "dimensions";
                case "Resource"  -> "resources";
                default -> throw new ToolException("unexpected role: " + spec.role);
            };

            // Измерение, ресурс и реквизит регистра делят одну область имён (T97, `sameNameAsResource`).
            MdNames.requireValid(spec.name);
            MdNames.requireUniqueIn(doc, spec.name);

            Element attr = doc.createElement(tag);
            attr.setAttribute("uuid", UUID.randomUUID().toString());
            attr.appendChild(buildMultiType(doc, spec.types));
            appendText(doc, attr, "name", spec.name);

            // Регистровая .mdo обычно завершается dimensions/resources blocks; вставляем
            // перед extInfo если есть, иначе перед recordSetExtInfo, иначе append at end.
            Node anchor = firstChildByName(root, "extInfo");
            if (anchor == null) anchor = firstChildByName(root, "recordSetExtInfo");
            if (anchor != null) root.insertBefore(attr, anchor);
            else                root.appendChild(attr);

            save(mdoFile, doc);
            return null;
        });
    }

    /**
     * Добавить {@code <registeredDocuments>Document.X</registeredDocuments>} в DocumentJournal
     * .mdo. Связь односторонняя — документ на журнал не ссылается. Идемпотентно.
     *
     * <p>Журнал без регистрируемых документов валиден структурно, но MdValidationChecker даёт
     * error «Для журнала не заданы регистрируемые документы» — этим методом create-пайплайн
     * доводит журнал до полноценного.
     *
     * @param mdoFile     .mdo журнала документов
     * @param documentFqn fqn документа вида {@code "Document.X"}
     */
    public boolean addRegisteredDocument(IFile mdoFile, String documentFqn) throws ToolException {
        if (documentFqn == null || documentFqn.isEmpty()) {
            throw new ToolException("document fqn is required");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            boolean changed = addRegisteredDocumentToDoc(doc, documentFqn);
            if (changed) {
                save(mdoFile, doc);
            }
            return changed;
        });
    }

    /** DOM-часть {@link #addRegisteredDocument} — выделена для юнит-тестов. */
    public static boolean addRegisteredDocumentToDoc(Document doc, String documentFqn) {
        Element root = doc.getDocumentElement();
        NodeList existing = root.getElementsByTagName("registeredDocuments");
        for (int i = 0; i < existing.getLength(); i++) {
            Element r = (Element) existing.item(i);
            if (r.getParentNode() != root) continue;
            if (documentFqn.equals(r.getTextContent())) {
                return false; // already present — no-op
            }
        }
        Element el = doc.createElement("registeredDocuments");
        el.setTextContent(documentFqn);
        // Канон: registeredDocuments после name/synonym/useStandardCommands/defaultForm,
        // перед standardAttributes/columns/forms.
        Node anchor = firstChildByName(root, "standardAttributes");
        if (anchor == null) anchor = firstChildByName(root, "columns");
        if (anchor == null) anchor = firstChildByName(root, "forms");
        if (anchor != null) root.insertBefore(el, anchor);
        else                root.appendChild(el);
        return true;
    }

    /**
     * Добавить {@code <recorders>Document.X</recorders>} в AccumulationRegister .mdo
     * (или AccountingRegister/CalculationRegister в будущем). Идемпотентно: если такая
     * recorder-строка уже есть — no-op.
     *
     * <p>Bug #1 fix: AccReg без хотя бы одного recorder'а валится на deploy с «Некорректный
     * состав регистраторов». Phase B приходилось править .mdo руками.
     *
     * @param mdoFile     .mdo регистра
     * @param documentFqn fqn документа вида {@code "Document.X"}
     */
    public boolean addRecorder(IFile mdoFile, String documentFqn) throws ToolException {
        if (documentFqn == null || documentFqn.isEmpty()) {
            throw new ToolException("document fqn is required");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            // Dup check
            NodeList existing = root.getElementsByTagName("recorders");
            for (int i = 0; i < existing.getLength(); i++) {
                Element r = (Element) existing.item(i);
                if (r.getParentNode() != root) continue;
                if (documentFqn.equals(r.getTextContent())) {
                    return false; // already present — no-op
                }
            }

            Element rec = doc.createElement("recorders");
            rec.setTextContent(documentFqn);

            // Анчор: после <registerType>/<dataLockControlMode>/<synonym>/<name>, перед
            // <dimensions>/<resources>/<attributes>. В каноне Phase B: после <dataLockControlMode>,
            // перед <registerType>. Используем перед первым из dimensions/resources/attributes/extInfo.
            Node anchor = firstChildByName(root, "dimensions");
            if (anchor == null) anchor = firstChildByName(root, "resources");
            if (anchor == null) anchor = firstChildByName(root, "attributes");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor == null) anchor = firstChildByName(root, "registerType");
            if (anchor != null) root.insertBefore(rec, anchor);
            else                root.appendChild(rec);

            save(mdoFile, doc);
            return true;
        });
    }

    /**
     * Locator для целевого Attribute/Dimension/Resource в parent .mdo.
     *
     * @param tag     XML-тэг: {@code attributes} / {@code dimensions} / {@code resources}
     * @param tsName  если ≠ null — Attribute является колонкой TabularSection с таким
     *                именем (только {@code tag="attributes"} имеет смысл с {@code tsName!=null})
     * @param name    имя самого Attribute
     */
    public record AttrLocator(String tag, String tsName, String name) {
        public AttrLocator {
            if (tag == null || name == null || name.isEmpty()) {
                throw new IllegalArgumentException("tag/name required");
            }
            if (!(tag.equals("attributes") || tag.equals("dimensions") || tag.equals("resources"))) {
                throw new IllegalArgumentException(
                        "tag must be attributes|dimensions|resources, got: " + tag);
            }
            if (tsName != null && !tag.equals("attributes")) {
                throw new IllegalArgumentException(
                        "TabularSection sub-attribute can only have tag=attributes");
            }
        }
    }

    /**
     * Установить {@code <type>} у произвольного Attribute/Dimension/Resource в parent
     * .mdo (Catalog/Document/Register/etc), replace-or-add семантика.
     *
     * <p>Поддерживает:
     * <ul>
     *   <li>root-level Attribute (Catalog/Document/BusinessProcess/Task) — {@code AttrLocator("attributes", null, name)};</li>
     *   <li>TabularSection-column (Catalog/Document) — {@code AttrLocator("attributes", tsName, name)};</li>
     *   <li>Register Dimension/Resource/Attribute (AccReg/InfReg) — {@code AttrLocator("dimensions"|"resources"|"attributes", null, name)}.</li>
     * </ul>
     *
     * <p>Если attribute с таким именем не найден — {@link ToolException} (используй
     * {@code add_attribute} / {@code add_tabular_section_attribute} для создания).
     *
     * @return {@code true} если {@code <type>} был перезаписан, {@code false} если добавлен впервые.
     */
    public boolean setAttributeType(IFile mdoFile, AttrLocator locator, List<String> types)
            throws ToolException {
        if (types == null || types.isEmpty()) {
            throw new ToolException("types must be non-empty");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            boolean replaced = applySetAttributeTypeToDoc(doc, locator, types);
            save(mdoFile, doc);
            return replaced;
        });
    }

    /**
     * Pure-DOM helper для {@link #setAttributeType}. Тестируется без живого IFile.
     *
     * @return {@code true} если был old {@code <type>}, который мы перезаписали;
     *         {@code false} если не было (просто добавили).
     * @throws ToolException если attribute не найден в .mdo.
     */
    public static boolean applySetAttributeTypeToDoc(Document doc, AttrLocator locator,
                                                     List<String> types) throws ToolException {
        Element root = doc.getDocumentElement();
        if (root == null) throw new ToolException("empty .mdo document");

        Element scope = root;
        if (locator.tsName != null) {
            Element ts = findTabularSection(root, locator.tsName);
            if (ts == null) {
                throw new ToolException("tabular section '" + locator.tsName + "' not found");
            }
            scope = ts;
        }

        Element attr = findChildNamed(scope, locator.tag, locator.name);
        if (attr == null) {
            String where = (locator.tsName == null)
                    ? "root .mdo (" + locator.tag + ")"
                    : "tabularSection '" + locator.tsName + "'";
            throw new ToolException(locator.tag + " '" + locator.name + "' not found in " + where);
        }

        // Реквизит, пришедший из основной конфигурации: его тип задаёт она, расширение лишь расширяет его через
        // typeExtension. Запись обычного <type> форматтер EDT выбрасывает при выгрузке, а ответ был бы успехом (A31).
        // Собственный реквизит расширения на заимствованном объекте объектом заимствования не помечен: пишется как обычно.
        requireNotAdopted(attr, "attribute '" + locator.name + "'");

        boolean hadType = firstChildByName(attr, "type") != null;
        Element newType = buildMultiType(doc, types);
        replaceType(attr, newType);
        return hadType;
    }

    /** Отказ, если элемент {@code .mdo} заимствован из основной конфигурации (ничего не записано). */
    private static void requireNotAdopted(Element element, String what) throws ToolException {
        if ("Adopted".equals(childText(element, "objectBelonging"))) {
            throw new ToolException(what + " is adopted from the main configuration: its type is defined there, an "
                + "extension may only extend it (typeExtension), and this tool does not write that block - a plain "
                + "<type> would be dropped by the EDT formatter on export. Change the type in the main configuration, "
                + "or add an attribute of the extension itself. Nothing was written");
        }
    }

    /** Свойства, зависящие от типа значения: после смены типа возвращаются к умолчанию (A30). */
    private static final List<String> TYPE_DEPENDENT = List.of("fillValue", "quickChoice", "indexing");

    /** Свойства с ограничениями под тип: не сбрасываются, но владельцу стоит их проверить. */
    private static final List<String> TYPE_BOUND_REVIEW = List.of(
        "minValue", "maxValue", "choiceParameters", "choiceParameterLinks", "format", "editFormat", "mask", "linkByType");

    /**
     * Меняет {@code <type>} на месте (канонический порядок {@code name, synonym, comment, type...} сохраняется);
     * без прежнего типа вставляет после {@code name}/{@code synonym}/{@code comment}. Если набор типов изменился,
     * зависимые свойства сбрасываются, а в предупреждении названо, что сброшено и что проверить.
     */
    private static void replaceType(Element attr, Element newType) {
        List<Element> old = new java.util.ArrayList<>();
        for (Node k = attr.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (k instanceof Element e && "type".equals(e.getNodeName())) old.add(e);
        }
        if (!old.isEmpty()) {
            // Добавление типа и смена порядка прежних типов не сбрасывает ничего: прежние значения остаются допустимыми.
            boolean changed = !typeNames(newType).containsAll(typeNames(old.get(0)));
            attr.insertBefore(newType, old.get(0));
            for (Element o : old) attr.removeChild(o);
            if (changed) resetTypeDependents(attr);
            return;
        }
        Node last = null;
        for (Node k = attr.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (k instanceof Element e && ("name".equals(e.getNodeName()) || "synonym".equals(e.getNodeName())
                    || "comment".equals(e.getNodeName()))) {
                last = k;
            }
        }
        if (last != null) {
            attr.insertBefore(newType, last.getNextSibling());
            return;
        }
        Node anchor = null;
        for (Node k = attr.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (k.getNodeType() == Node.ELEMENT_NODE && !"producedTypes".equals(k.getNodeName())) {
                anchor = k;
                break;
            }
        }
        if (anchor != null) attr.insertBefore(newType, anchor);
        else                attr.appendChild(newType);
    }

    private static List<String> typeNames(Element type) {
        List<String> names = new java.util.ArrayList<>();
        for (Node k = type.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (k instanceof Element e && "types".equals(e.getNodeName())) names.add(e.getTextContent().trim());
        }
        return names;
    }

    private static void resetTypeDependents(Element attr) {
        List<String> reset = new java.util.ArrayList<>();
        List<String> review = new java.util.ArrayList<>();
        for (Node k = attr.getFirstChild(); k != null; ) {
            Node next = k.getNextSibling();
            if (k instanceof Element e) {
                if (TYPE_DEPENDENT.contains(e.getNodeName())) {
                    attr.removeChild(e);
                    reset.add(e.getNodeName());
                } else if (TYPE_BOUND_REVIEW.contains(e.getNodeName())) {
                    review.add(e.getNodeName());
                }
            }
            k = next;
        }
        if (!reset.isEmpty() || !review.isEmpty()) {
            ToolWarnings.add("the type changed: " + (reset.isEmpty() ? "" : "properties tied to the old type were reset "
                + "to defaults (" + String.join(", ", reset) + ")")
                + (reset.isEmpty() || review.isEmpty() ? "" : "; ")
                + (review.isEmpty() ? "" : "check properties bound to the old type: " + String.join(", ", review)));
        }
    }

    private static Element findChildNamed(Element parent, String tag, String name) {
        NodeList list = parent.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node k = list.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !tag.equals(k.getNodeName())) continue;
            Element e = (Element) k;
            if (name.equals(childText(e, "name"))) return e;
        }
        return null;
    }

    /**
     * Установить {@code <type>} в Constant .mdo. Replace-or-add: если блок уже есть,
     * перезаписываем; иначе вставляем перед {@code <dataLockControlMode>} или в конец.
     *
     * <p>Поддерживает multi-typed (для составных типов вроде «Число или Строка»):
     * каждый элемент списка пишется отдельным {@code <types>X</types>}; qualifiers —
     * только для первого типа в каноне.
     *
     * @param mdoFile .mdo константы (или MdObject с feature {@code type} как TypeDescription)
     * @param types   список type-выражений в формате {@code String(N)} / {@code Number(P,S)} /
     *                {@code Date} / {@code Boolean} / {@code CatalogRef.X} / {@code AnyRef} / {@code UUID}
     */
    public boolean setConstantType(IFile mdoFile, List<String> types) throws ToolException {
        if (types == null || types.isEmpty()) {
            throw new ToolException("types must be non-empty");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();
            requireNotAdopted(root, "constant '" + childText(root, "name") + "'");

            // Найти существующий root-level <type> и удалить
            NodeList existing = root.getElementsByTagName("type");
            for (int i = existing.getLength() - 1; i >= 0; i--) {
                Element t = (Element) existing.item(i);
                if (t.getParentNode() == root) {
                    root.removeChild(t);
                }
            }

            Element typeEl = buildMultiType(doc, types);

            // Anchor: перед dataLockControlMode/extInfo, иначе перед первым «не верхним» feature.
            // Каноник Constant: producedTypes, name, synonym, type, dataLockControlMode.
            Node anchor = firstChildByName(root, "dataLockControlMode");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(typeEl, anchor);
            else                root.appendChild(typeEl);

            save(mdoFile, doc);
            return true;
        });
    }

    /**
     * Добавить {@code <content>Kind.Name</content>} в Subsystem .mdo.
     * Идемпотентно. Используется {@code add_subsystem_content} для биндинга объектов
     * расширения к подсистемам (command interface).
     *
     * @param mdoFile    .mdo подсистемы
     * @param contentFqn fqn объекта вида {@code "Catalog.X"} / {@code "Document.Y"} / etc.
     */
    public boolean addSubsystemContent(IFile mdoFile, String contentFqn) throws ToolException {
        if (contentFqn == null || contentFqn.isEmpty()) {
            throw new ToolException("content fqn is required");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            NodeList existing = root.getElementsByTagName("content");
            for (int i = 0; i < existing.getLength(); i++) {
                Element c = (Element) existing.item(i);
                if (c.getParentNode() != root) continue;
                if (contentFqn.equals(c.getTextContent())) {
                    return false; // already present — no-op
                }
            }

            Element ce = doc.createElement("content");
            ce.setTextContent(contentFqn);

            // Анчор: перед subsystems/explanation/extInfo, иначе в конец.
            Node anchor = firstChildByName(root, "subsystems");
            if (anchor == null) anchor = firstChildByName(root, "explanation");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(ce, anchor);
            else                root.appendChild(ce);

            save(mdoFile, doc);
            return true;
        });
    }

    /**
     * Добавить в Report .mdo блок {@code <templates>} для DCS-template и
     * {@code <mainDataCompositionSchema>Report.X.Template.NAME</mainDataCompositionSchema>}.
     * Идемпотентно: если template/main ссылка уже есть — соответствующая часть
     * пропускается. Возвращает {@code true} если хотя бы один из элементов был добавлен.
     */
    public boolean addReportDcsTemplate(IFile reportMdoFile, String reportName, String templateName)
            throws ToolException {
        return addDcsTemplateForReport(reportMdoFile, "Report." + reportName, templateName);
    }

    public boolean addDcsTemplateForReport(IFile reportMdoFile, String reportFqn, String templateName)
            throws ToolException {
        if (templateName == null || templateName.isEmpty()) {
            throw new ToolException("templateName required");
        }
        return edit(reportMdoFile, () -> {
            Document doc = load(reportMdoFile);
            Element root = doc.getDocumentElement();
            boolean changed = false;

            // Добавить mainDataCompositionSchema если нет
            if (firstChildByName(root, "mainDataCompositionSchema") == null) {
                Element main = doc.createElement("mainDataCompositionSchema");
                main.setTextContent(reportFqn + ".Template." + templateName);
                // Anchor: перед templates, иначе перед forms/commands/extInfo, иначе append.
                Node anchor = firstChildByName(root, "templates");
                if (anchor == null) anchor = firstChildByName(root, "forms");
                if (anchor == null) anchor = firstChildByName(root, "commands");
                if (anchor == null) anchor = firstChildByName(root, "extInfo");
                if (anchor != null) root.insertBefore(main, anchor);
                else                root.appendChild(main);
                changed = true;
            }

            // Добавить <templates> entry с этим именем если ещё нет
            NodeList tps = root.getElementsByTagName("templates");
            boolean templateExists = false;
            for (int i = 0; i < tps.getLength(); i++) {
                Element t = (Element) tps.item(i);
                if (t.getParentNode() != root) continue;
                if (templateName.equals(childText(t, "name"))) {
                    templateExists = true;
                    break;
                }
            }
            if (!templateExists) {
                Element t = doc.createElement("templates");
                t.setAttribute("uuid", UUID.randomUUID().toString());
                appendText(doc, t, "name", templateName);
                appendText(doc, t, "templateType", "DataCompositionSchema");
                Node anchor = firstChildByName(root, "forms");
                if (anchor == null) anchor = firstChildByName(root, "commands");
                if (anchor == null) anchor = firstChildByName(root, "extInfo");
                if (anchor != null) root.insertBefore(t, anchor);
                else                root.appendChild(t);
                changed = true;
            }

            if (changed) save(reportMdoFile, doc);
            return changed;
        });
    }

    /**
     * Добавить в .mdo (ExternalDataProcessor/ExternalReport/DataProcessor/Report/Catalog/Document/…)
     * блок {@code <templates>} для spreadsheet-макета печатной формы ({@code .mxlx}).
     *
     * <p>В отличие от {@link #addReportDcsTemplate} (DCS-схема) — здесь
     * {@code <templateType>} НЕ пишется: для spreadsheet-макета это default,
     * и в каноне EDT тег отсутствует (проверено по эталонным внешним обработкам).
     *
     * <p>Идемпотентно: если {@code <templates>} с таким именем уже есть — no-op,
     * возвращает {@code false}.
     *
     * <p>Anchor: перед {@code commands}/{@code commandInterface}/{@code help}/{@code extInfo}
     * (templates идут ПОСЛЕ forms, но ПЕРЕД commands), иначе append at end.
     *
     * @param synonym ru-синоним (может быть null/пусто — тогда {@code <synonym>} не пишется)
     * @return {@code true} если template был добавлен
     */
    public boolean addSpreadsheetTemplate(IFile mdoFile, String templateName, String synonym)
            throws ToolException {
        if (templateName == null || templateName.isEmpty()) {
            throw new ToolException("templateName required");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            NodeList tps = root.getElementsByTagName("templates");
            for (int i = 0; i < tps.getLength(); i++) {
                Element t = (Element) tps.item(i);
                if (t.getParentNode() != root) continue;
                if (templateName.equals(childText(t, "name"))) {
                    return false; // already present
                }
            }

            Element t = doc.createElement("templates");
            t.setAttribute("uuid", UUID.randomUUID().toString());
            appendText(doc, t, "name", templateName);
            if (synonym != null && !synonym.isEmpty()) {
                Element syn = doc.createElement("synonym");
                appendText(doc, syn, "key", "ru");
                appendText(doc, syn, "value", synonym);
                t.appendChild(syn);
            }

            Node anchor = firstChildByName(root, "commands");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "help");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(t, anchor);
            else                root.appendChild(t);

            save(mdoFile, doc);
            return true;
        });
    }

    /**
     * Дописать в InformationRegister .mdo явный {@code <writeMode>Independent</writeMode>},
     * если такого тега нет.
     *
     * <p>Why: {@code MdObjectFactory.applyKindDefaults} выставляет
     * {@code writeMode=Independent} в BM-модель, но EDT XML-serializer пропускает
     * значения, равные default'у enum'а. В результате в .mdo {@code <writeMode>}
     * вообще отсутствует, и при чтении .mdo каким-нибудь pre-flight инструментом
     * (вне EDT) регистр выглядит «безрежимным». Косметика, но раздражающая.
     *
     * <p>Идемпотентно: если {@code <writeMode>} уже есть — no-op.
     *
     * @return {@code true} если тег был добавлен, {@code false} если уже присутствовал
     *         (или корень не {@code informationRegister}).
     */
    public boolean ensureInfRegWriteMode(IFile mdoFile) throws ToolException {
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            boolean changed = applyInfRegWriteModeToDoc(doc);
            if (changed) save(mdoFile, doc);
            return changed;
        });
    }

    /**
     * Pure-DOM helper для {@link #ensureInfRegWriteMode}. Тестируется без живого
     * IFile (см. {@code MdoFileEditorWriteModeTest}).
     */
    public static boolean applyInfRegWriteModeToDoc(Document doc) {
        Element root = doc.getDocumentElement();
        if (root == null) return false;
        String localName = root.getLocalName();
        if (localName == null) localName = root.getNodeName();
        // namespace prefix может быть mdclass:InformationRegister — берём local part
        int colon = localName.indexOf(':');
        if (colon >= 0) localName = localName.substring(colon + 1);
        if (!"InformationRegister".equals(localName)) return false;
        if (firstChildByName(root, "writeMode") != null) return false;

        Element wm = doc.createElement("writeMode");
        wm.setTextContent("Independent");

        // Канонический порядок Register .mdo: producedTypes, name, synonym, comment,
        // dataLockControlMode, writeMode, ..., dimensions, resources, attributes,
        // recordSetExtInfo, extInfo. Вставляем перед dimensions/resources/attributes/
        // recordSetExtInfo/extInfo если они есть, иначе append at end.
        Node anchor = firstChildByName(root, "dimensions");
        if (anchor == null) anchor = firstChildByName(root, "resources");
        if (anchor == null) anchor = firstChildByName(root, "attributes");
        if (anchor == null) anchor = firstChildByName(root, "recordSetExtInfo");
        if (anchor == null) anchor = firstChildByName(root, "extInfo");
        if (anchor != null) root.insertBefore(wm, anchor);
        else                root.appendChild(wm);
        return true;
    }

    /**
     * Добавить {@code <registerRecords>AccumulationRegister.X</registerRecords>} в Document .mdo.
     * Идемпотентно.
     *
     * <p>Bug #1 fix: вторая половина связи Document↔Register. Без этого блока документ
     * не виден EDT как regorder, и движения по регистру из ObjectModule.bsl не оформляются.
     *
     * @param mdoFile     .mdo документа
     * @param registerFqn fqn регистра вида {@code "AccumulationRegister.X"} / {@code "InformationRegister.Y"}
     */
    public boolean addRegisterRecord(IFile mdoFile, String registerFqn) throws ToolException {
        if (registerFqn == null || registerFqn.isEmpty()) {
            throw new ToolException("register fqn is required");
        }
        return edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            // Dup check
            NodeList existing = root.getElementsByTagName("registerRecords");
            for (int i = 0; i < existing.getLength(); i++) {
                Element r = (Element) existing.item(i);
                if (r.getParentNode() != root) continue;
                if (registerFqn.equals(r.getTextContent())) {
                    return false; // already present — no-op
                }
            }

            Element rec = doc.createElement("registerRecords");
            rec.setTextContent(registerFqn);

            // Анчор: перед <attributes>/<tabularSections>/<forms>/<commands>/<commandInterface>/<extInfo>.
            // В каноне Phase B: после <unpostInPrivilegedMode>, перед <attributes>.
            Node anchor = firstChildByName(root, "attributes");
            if (anchor == null) anchor = firstChildByName(root, "tabularSections");
            if (anchor == null) anchor = firstChildByName(root, "forms");
            if (anchor == null) anchor = firstChildByName(root, "commands");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(rec, anchor);
            else                root.appendChild(rec);

            save(mdoFile, doc);
            return true;
        });
    }

    /**
     * BUG-16: reads attributes / dimensions / resources straight from the .mdo on
     * disk, so {@code list_attributes} never returns stale data after a DOM-route
     * mutation (the BM model lags behind the file by the last mutation).
     *
     * @param kind owner kind — registers also contribute dimensions and resources
     */
    public List<Map<String, Object>> readAttributes(IFile mdoFile, String kind) throws ToolException {
        Document doc = load(mdoFile);
        Element root = doc.getDocumentElement();
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        readAttrTag(root, "attributes", "Attribute", out);
        if ("InformationRegister".equals(kind) || "AccumulationRegister".equals(kind)) {
            readAttrTag(root, "dimensions", "Dimension", out);
            readAttrTag(root, "resources",  "Resource",  out);
        }
        return out;
    }

    /**
     * Читает значения перечисления прямо из {@code .mdo} на диске.
     *
     * @return {@code [{name, synonym, comment}]}; пустой список, если значений нет
     */
    public List<Map<String, Object>> readEnumValues(IFile mdoFile) throws ToolException {
        Document doc = load(mdoFile);
        Element root = doc.getDocumentElement();
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !"enumValues".equals(k.getNodeName())) {
                continue;
            }
            Element v = (Element) k;
            Map<String, Object> value = new java.util.LinkedHashMap<>();
            String name = childText(v, "name");
            value.put("name", name != null ? name : "");
            value.put("synonym", synonymRu(v));
            String comment = childText(v, "comment");
            value.put("comment", comment != null ? comment : "");
            out.add(value);
        }
        return out;
    }

    /**
     * Добавляет значение в перечисление.
     *
     * <p>DOM-маршрутом — как {@code add_attribute} после v1.10.2: BM-route на .mdo даёт гонки
     * сериализации. Порядок и состав тегов — как в типовых конфигурациях:
     * {@code <enumValues uuid><name/>[<synonym/>][<comment/>]</enumValues>}.
     *
     * @param synonym ru-синоним (null/пусто — {@code <synonym>} не пишется)
     * @param comment комментарий (null/пусто — {@code <comment>} не пишется)
     * @throws ToolException если значение с таким именем уже есть
     */
    public void addEnumValue(IFile mdoFile, String valueName, String synonym, String comment)
            throws ToolException {
        if (valueName == null || valueName.isEmpty()) {
            throw new ToolException("enum value name required");
        }
        edit(mdoFile, () -> {
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();

            NodeList existing = root.getChildNodes();
            for (int i = 0; i < existing.getLength(); i++) {
                Node k = existing.item(i);
                if (k.getNodeType() != Node.ELEMENT_NODE || !"enumValues".equals(k.getNodeName())) {
                    continue;
                }
                if (valueName.equals(childText((Element) k, "name"))) {
                    throw new ToolException("enum value '" + valueName + "' already exists in "
                        + mdoFile.getName());
                }
            }

            Element value = doc.createElement("enumValues");
            value.setAttribute("uuid", UUID.randomUUID().toString());
            appendText(doc, value, "name", valueName);
            if (synonym != null && !synonym.isEmpty()) {
                Element syn = doc.createElement("synonym");
                appendText(doc, syn, "key", "ru");
                appendText(doc, syn, "value", synonym);
                value.appendChild(syn);
            }
            if (comment != null && !comment.isEmpty()) {
                appendText(doc, value, "comment", comment);
            }

            Node anchor = firstChildByName(root, "forms");
            if (anchor == null) anchor = firstChildByName(root, "commands");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(value, anchor);
            else                root.appendChild(value);

            save(mdoFile, doc);
            return null;
        });
    }

    /**
     * Читает табличные части и их колонки прямо из {@code .mdo} на диске — тем же disk-route,
     * что и {@link #readAttributes} (BM-модель отстаёт от файла на последнюю DOM-мутацию).
     *
     * <p>Колонки ТЧ лежат inline внутри {@code <tabularSections>} — ровно так их пишет
     * {@link #addTabularSectionAttribute}.
     *
     * @return {@code [{name, synonym, attributes: [...]}]}; пустой список, если ТЧ нет
     */
    public List<Map<String, Object>> readTabularSections(IFile mdoFile) throws ToolException {
        Document doc = load(mdoFile);
        Element root = doc.getDocumentElement();
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !"tabularSections".equals(k.getNodeName())) {
                continue;
            }
            Element ts = (Element) k;
            Map<String, Object> section = new java.util.LinkedHashMap<>();
            String name = childText(ts, "name");
            section.put("name", name != null ? name : "");
            section.put("synonym", synonymRu(ts));
            List<Map<String, Object>> columns = new java.util.ArrayList<>();
            readAttrTag(ts, "attributes", "Attribute", columns);
            section.put("attributes", columns);
            out.add(section);
        }
        return out;
    }

    private static void readAttrTag(Element root, String tag, String role,
                                    List<Map<String, Object>> out) {
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !tag.equals(k.getNodeName())) {
                continue;
            }
            Element a = (Element) k;
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            String name = childText(a, "name");
            m.put("name", name != null ? name : "");
            m.put("role", role);
            m.put("type", formatTypeElement(firstChildByName(a, "type")));
            m.put("synonym", synonymRu(a));
            String comment = childText(a, "comment");
            m.put("comment", comment != null ? comment : "");
            out.add(m);
        }
    }

    /** Formats an attribute {@code <type>} DOM element back to a type string (or list for composite). */
    private static Object formatTypeElement(Node typeNode) {
        if (!(typeNode instanceof Element typeEl)) {
            return "";
        }
        List<String> rawTypes = new java.util.ArrayList<>();
        Element stringQ = null;
        Element numberQ = null;
        NodeList kids = typeEl.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            switch (k.getNodeName()) {
                case "types"            -> rawTypes.add(k.getTextContent().trim());
                case "stringQualifiers" -> stringQ = (Element) k;
                case "numberQualifiers" -> numberQ = (Element) k;
                default                 -> { /* dateQualifiers etc. — not needed for the short form */ }
            }
        }
        if (rawTypes.isEmpty()) {
            return "";
        }
        List<String> formatted = new java.util.ArrayList<>(rawTypes.size());
        for (String t : rawTypes) {
            if ("String".equals(t) && stringQ != null) {
                String len = childText(stringQ, "length");
                formatted.add(isPositiveInt(len) ? "String(" + len.trim() + ")" : "String");
            } else if ("Number".equals(t) && numberQ != null) {
                String precision = childText(numberQ, "precision");
                String scale = childText(numberQ, "scale");
                if (isPositiveInt(precision)) {
                    formatted.add(isPositiveInt(scale)
                            ? "Number(" + precision.trim() + "," + scale.trim() + ")"
                            : "Number(" + precision.trim() + ")");
                } else {
                    formatted.add("Number");
                }
            } else {
                formatted.add(t);
            }
        }
        return formatted.size() == 1 ? formatted.get(0) : formatted;
    }

    private static boolean isPositiveInt(String s) {
        if (s == null || s.isBlank()) {
            return false;
        }
        try {
            return Integer.parseInt(s.trim()) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Reads the {@code ru} value among an element's {@code <synonym>} children, or "". */
    private static String synonymRu(Element parent) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !"synonym".equals(k.getNodeName())) {
                continue;
            }
            Element syn = (Element) k;
            if ("ru".equals(childText(syn, "key"))) {
                String v = childText(syn, "value");
                return v != null ? v : "";
            }
        }
        return "";
    }

    // ---

    /**
     * Build {@code <type><types>X</types>...<types>Y</types>[<qualifiers>...</qualifiers>]</type>}
     * для multi-typed Dimension (AccReg). Qualifiers пишутся только для первого типа.
     */
    private static Element buildMultiType(Document doc, List<String> types) throws ToolException {
        if (types == null || types.isEmpty()) {
            throw new ToolException("types is empty");
        }
        TypeStringParser.requireBoundedStringInComposite(types);
        Element t = doc.createElement("type");
        // В каноническом .mdo все <types> идут подряд, квалификаторы после. Квалификатор пишется для каждого типа,
        // который его задаёт, независимо от позиции в списке (раньше длина строки не первой пропадала); пустой
        // квалификатор нужен только первому типу, повтор одноимённого не пишется.
        java.util.List<Element> qualifiers = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < types.size(); i++) {
            Element part = doc.createElement("type");
            appendTypeAndQualifiers(doc, part, types.get(i));
            for (Node k = part.getFirstChild(); k != null; ) {
                Node next = k.getNextSibling();
                if (k instanceof Element e) {
                    if ("types".equals(e.getNodeName())) {
                        t.appendChild(e);
                    } else if (!seen.contains(e.getNodeName()) && (i == 0 || e.hasChildNodes())) {
                        seen.add(e.getNodeName());
                        qualifiers.add(e);
                    }
                }
                k = next;
            }
        }
        for (Element q : qualifiers) {
            t.appendChild(q);
        }
        return t;
    }

    private static Node firstNonTypesChild(Element parent) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && !"types".equals(k.getNodeName())) {
                return k;
            }
        }
        return null;
    }

    private static String baseOf(String typeExpr) {
        int paren = typeExpr.indexOf('(');
        return (paren < 0 ? typeExpr : typeExpr.substring(0, paren)).trim();
    }

    /** Append {@code <types>X</types>} + optional qualifiers block to a parent {@code <type>} element. */
    private static void appendTypeAndQualifiers(Document doc, Element typeParent, String type)
            throws ToolException {
        if (type == null || type.isEmpty()) {
            throw new ToolException("type is required");
        }
        int paren = type.indexOf('(');
        String base = (paren < 0 ? type : type.substring(0, paren)).trim();
        String args = paren < 0 ? "" : type.substring(paren + 1, type.lastIndexOf(')')).trim();

        switch (base) {
            case "String": {
                appendText(doc, typeParent, "types", "String");
                Element q = doc.createElement("stringQualifiers");
                if (!args.isEmpty()) appendText(doc, q, "length", args);
                typeParent.appendChild(q);
                break;
            }
            case "Number": {
                appendText(doc, typeParent, "types", "Number");
                Element q = doc.createElement("numberQualifiers");
                if (!args.isEmpty()) {
                    String[] parts = args.split(",");
                    appendText(doc, q, "precision", parts[0].trim());
                    if (parts.length > 1) appendText(doc, q, "scale", parts[1].trim());
                }
                typeParent.appendChild(q);
                break;
            }
            case "Date": {
                appendText(doc, typeParent, "types", "Date");
                Element q = doc.createElement("dateQualifiers");
                if (!args.isEmpty()) appendText(doc, q, "dateFractions", args);
                typeParent.appendChild(q);
                break;
            }
            case "Boolean":
            case "UUID":
            case "ValueStorage":   // «Хранилище значения»
            case "AnyRef":         // «Любая ссылка»
                appendText(doc, typeParent, "types", base);
                break;
            default:
                if (base.contains("Ref.") || base.contains("Object.")) {
                    appendText(doc, typeParent, "types", base);
                } else {
                    throw new ToolException("unsupported type '" + type + "'");
                }
        }
    }

    /** Build {@code <type><types>X</types>[<qualifiers>...</qualifiers>]</type>} for TS attribute. */
    private static Element buildType(Document doc, String type) throws ToolException {
        Element t = doc.createElement("type");
        appendTypeAndQualifiers(doc, t, type);
        return t;
    }

    private static Element findTabularSection(Element root, String name) {
        NodeList list = root.getElementsByTagName("tabularSections");
        for (int i = 0; i < list.getLength(); i++) {
            Element ts = (Element) list.item(i);
            if (ts.getParentNode() != root) continue;
            if (name.equals(childText(ts, "name"))) return ts;
        }
        return null;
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

    private static Node firstChildByName(Element parent, String tag) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) return k;
        }
        return null;
    }

    /**
     * Фабрика для инструментов бандлов без инъекции менеджера модели: сервис берётся при вызове. Недоступный
     * менеджер модели не отказ: ожидание модели тогда пропускается, как в тестовом конструкторе.
     */
    public static MdoFileEditor fromPlatform() {
        IBmModelManager models = null;
        try {
            models = com._1c.g5.wiring.ServiceAccess.get(IBmModelManager.class);
        } catch (RuntimeException | LinkageError e) {
            // менеджера нет: правка файла выполнится без ожидания модели
        }
        return new MdoFileEditor(models, EditGate.fromPlatform());
    }

    /**
     * Создаёт (при наличии заменяет) файл прав роли {@code Rights.rights} и сверяет записанное с диском
     * (T79, A14). Гейт редактируемости, замок файла и ожидание модели те же, что у остальных DOM-правок
     * ({@link #edit}). Права разрешены вызывающим заранее ({@link RoleRights#parse}); здесь только запись.
     *
     * @return что реально лежит в файле после записи
     */
    public RoleRights.Counts createRoleRights(IFile rightsFile, List<RoleRights.Grant> grants) throws ToolException {
        byte[] bytes = RoleRights.bytes(RoleRights.toXml(grants));
        edit(rightsFile, () -> {
            try {
                if (rightsFile.exists()) {
                    rightsFile.setContents(new ByteArrayInputStream(bytes), true, true, new NullProgressMonitor());
                } else {
                    createParentFolders(rightsFile);
                    rightsFile.create(new ByteArrayInputStream(bytes), true, new NullProgressMonitor());
                }
            } catch (CoreException e) {
                throw new ToolException("не удалось записать " + rightsFile.getFullPath() + ": " + e.getMessage());
            }
            return Boolean.TRUE;
        });
        return RoleRights.count(readBytes(rightsFile));
    }

    private static void createParentFolders(IFile file) throws CoreException {
        java.util.ArrayDeque<org.eclipse.core.resources.IFolder> missing = new java.util.ArrayDeque<>();
        for (org.eclipse.core.resources.IContainer c = file.getParent();
                c instanceof org.eclipse.core.resources.IFolder folder && !c.exists(); c = c.getParent()) {
            missing.push(folder);
        }
        for (org.eclipse.core.resources.IFolder folder : missing) {
            folder.create(true, true, new NullProgressMonitor());
        }
    }

    private static byte[] readBytes(IFile file) throws ToolException {
        try (InputStream in = file.getContents()) {
            return in == null ? new byte[0] : in.readAllBytes();
        } catch (IOException | CoreException e) {
            throw new ToolException("не удалось прочитать " + file.getFullPath() + ": " + e.getMessage());
        }
    }

    /** Итог {@link #ensureModuleExtended}. */
    public enum ModuleMark {
        /** Объект не заимствованный или {@code .mdo} нет: файл не тронут. */
        NOT_APPLICABLE,
        /** Объект заимствованный, но блока {@code extension} в {@code .mdo} нет: поставить признак некуда, файл не тронут. */
        NO_EXTENSION_BLOCK,
        /** Признак уже стоял: файл не тронут. */
        ALREADY,
        /** Признак поставлен в {@code .mdo}. */
        SET
    }

    /**
     * Ставит {@code <element>Extended</element>} в блок {@code extension} заимствованного объекта (A15):
     * без признака EDT не считает модуль расширяющим основной. Свой объект расширения и уже расширенный
     * модуль файл не меняют. Запись под замком {@code .mdo} за гейтом редактируемости, затем ожидание модели.
     *
     * @param element имя свойства модуля: {@code module}, {@code objectModule}, {@code managerModule}, ...
     */
    public ModuleMark ensureModuleExtended(IFile mdoFile, String element) throws ToolException {
        return edit(mdoFile, () -> {
            if (!mdoFile.exists()) {
                return ModuleMark.NOT_APPLICABLE;
            }
            Document doc = load(mdoFile);
            Element root = doc.getDocumentElement();
            if (!"Adopted".equals(childText(root, "objectBelonging"))) {
                return ModuleMark.NOT_APPLICABLE;
            }
            Node extNode = firstChildByName(root, "extension");
            if (!(extNode instanceof Element ext)) {
                return ModuleMark.NO_EXTENSION_BLOCK;
            }
            Node existing = firstChildByName(ext, element);
            if (existing != null && MODULE_EXTENDED.equals(existing.getTextContent())) {
                return ModuleMark.ALREADY;
            }
            if (existing != null) {
                existing.setTextContent(MODULE_EXTENDED);
            } else {
                Element mark = doc.createElement(element);
                mark.setTextContent(MODULE_EXTENDED);
                Node base = firstChildByName(ext, "extendedConfigurationObject");
                ext.insertBefore(mark, base == null ? ext.getFirstChild() : base.getNextSibling());
            }
            save(mdoFile, doc);
            return ModuleMark.SET;
        });
    }

    /**
     * Заимствованный ли объект: чтение без замка и гейта (своим объектам расширения правка {@code .mdo} не нужна, и
     * ждать модель ради этого незачем). Нечитаемый файл считается заимствованным: решит {@link #ensureModuleExtended}.
     */
    public static boolean isAdopted(IFile mdoFile) {
        try {
            return mdoFile.exists() && "Adopted".equals(childText(load(mdoFile).getDocumentElement(), "objectBelonging"));
        } catch (ToolException e) {
            return true;
        }
    }

    /** Значение признака модуля так, как оно лежит в {@code .mdo} на диске ({@code null}: нет файла или признака). */
    public static String readModuleMark(IFile mdoFile, String element) throws ToolException {
        if (!mdoFile.exists()) {
            return null;
        }
        Element root = load(mdoFile).getDocumentElement();
        Node extNode = firstChildByName(root, "extension");
        if (!(extNode instanceof Element ext)) {
            return null;
        }
        Node mark = firstChildByName(ext, element);
        return mark == null ? null : mark.getTextContent();
    }

    private static final String MODULE_EXTENDED = "Extended";

    /**
     * Единственный вход в цикл «чтение, правка, запись». Сначала гейт редактируемости (A12): файл
     * существует, цель резолвится, отказ приходит до чтения и записи. Затем тело под замком файла, иначе
     * параллельные вызовы затирают правки друг друга (A13). Ожидание BM-синхронизации снаружи замка:
     * она не часть цикла, а на большой конфигурации упиралась бы в предел ожидания следующий вызов.
     */
    private <T> T edit(IFile file, Callable<T> body) throws ToolException {
        if (gate != null) {
            gate.requireEditable(file.getProject(), file);
        }
        T result = FileEditLocks.withLock(file, body);
        awaitModel(file);
        return result;
    }

    /**
     * Запись дошла до диска, а модель могла её не принять: файл верный, повторного импорта не будет, и объект в модели
     * расходится с файлом молча (живой зонд 1.28.0). После ожидания модели проверка простая: есть ли реквизит в объекте.
     * Нет ответа — ничего: проверка только добавляет предупреждение.
     *
     * @param accessor {@code getAttributes}, {@code getDimensions} или {@code getResources}
     */
    public void warnIfNotInModel(IProject project, String fqn, String accessor, String name) {
        if (bmModelManager == null) return;
        Boolean present;
        try {
            present = bmModelManager.executeReadOnlyTask(project,
                (com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask<Boolean>) txn -> hasMember(txn.getTopObjectByFqn(fqn), accessor, name));
        } catch (RuntimeException | LinkageError e) {
            return;
        }
        if (Boolean.FALSE.equals(present)) {
            ToolWarnings.add("'" + name + "' is written to the .mdo file, but the EDT model of " + fqn + " does not have it "
                + "after synchronization: get_md_object may not show it until the file changes again. Compare with "
                + "list_attributes; rewrite the file (any later edit of this object) or reopen the project");
        }
    }

    /** {@code null} — объект или коллекцию не прочитать. */
    public static Boolean hasMember(Object owner, String accessor, String name) {
        if (owner == null) return null;
        try {
            if (!(owner.getClass().getMethod(accessor).invoke(owner) instanceof Iterable<?> members)) return null;
            for (Object member : members) {
                if (member instanceof com._1c.g5.v8.dt.metadata.mdclass.MdObject md && name.equals(md.getName())) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private void awaitModel(IFile file) {
        BmSyncWaiter.awaitModelOrWarnNoRefresh(bmModelManager, file.getProject());
    }

    private static Document load(IFile file) throws ToolException {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            DocumentBuilder db = dbf.newDocumentBuilder();
            Document doc;
            try (InputStream in = file.getContents()) {
                doc = db.parse(in);
            }
            stripWhitespace(doc.getDocumentElement());
            return doc;
        } catch (CoreException | ParserConfigurationException | SAXException | IOException e) {
            throw new ToolException("failed to parse " + file.getFullPath() + ": " + e.getMessage());
        }
    }

    private static void stripWhitespace(Node node) {
        NodeList kids = node.getChildNodes();
        for (int i = kids.getLength() - 1; i >= 0; i--) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.TEXT_NODE && k.getTextContent().isBlank()) {
                node.removeChild(k);
            } else if (k.getNodeType() == Node.ELEMENT_NODE) {
                stripWhitespace(k);
            }
        }
    }

    private void save(IFile file, Document doc) throws ToolException {
        try {
            TransformerFactory tf = TransformerFactory.newInstance();
            Transformer t = tf.newTransformer();
            t.setOutputProperty(OutputKeys.INDENT, "yes");
            t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            t.transform(new DOMSource(doc), new StreamResult(baos));
            byte[] bytes = baos.toByteArray();
            file.setContents(new ByteArrayInputStream(bytes), true, true, new NullProgressMonitor());
        } catch (TransformerException | CoreException e) {
            throw new ToolException("failed to write " + file.getFullPath() + ": " + e.getMessage());
        }
    }
}
