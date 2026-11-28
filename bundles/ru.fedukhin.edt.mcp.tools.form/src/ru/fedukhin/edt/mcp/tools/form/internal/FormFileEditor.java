package ru.fedukhin.edt.mcp.tools.form.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormItem;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.resources.IProject;
import jakarta.inject.Singleton;
import java.util.concurrent.Callable;
import org.eclipse.core.resources.IFile;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.OpenEditors;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * Утилиты для модификации Form.form (EMF-сериализованного XML формы) через DOM.
 *
 * <p>Подход: загрузить полный XML, манипулировать DOM, сохранить через IFile API
 * (Eclipse заметит изменение + откроет dirty-state в редакторах, если форма
 * уже открыта). Stage 8b ограничивается одиночными insert'ами (attribute,
 * command) — для более сложного редактирования item-tree это будет Stage 8c.
 *
 * <p>ID allocation: каждый item/attribute/command имеет уникальный {@code <id>}
 * в скоупе одной формы. {@link #nextId(IFile, Document)} возвращает max+1 текущих ID,
 * включая вложенные contextMenu/extendedTooltip-id.
 */
@Singleton
public class FormFileEditor {

    private static final String FORM_NS = "http://g5.1c.ru/v8/dt/form";
    private static final String XSI_NS  = "http://www.w3.org/2001/XMLSchema-instance";

    private final IBmModelManager bmModelManager;
    private final EditGate gate;
    private final OpenEditors openEditors;

    @Inject
    public FormFileEditor(IBmModelManager bmModelManager) {
        this(bmModelManager, bmModelManager == null ? null : EditGate.forModel(bmModelManager));
    }

    /** Test seam. */
    public FormFileEditor(IBmModelManager bmModelManager, EditGate gate) {
        this(bmModelManager, gate, new OpenEditors());
    }

    /** Test seam: свой опрос открытых редакторов. */
    public FormFileEditor(IBmModelManager bmModelManager, EditGate gate, OpenEditors openEditors) {
        this.bmModelManager = bmModelManager;
        this.gate = gate;
        this.openEditors = openEditors;
    }

    /** Test seam — позволяет создавать без BM (юнит-тесты DOM-логики). */
    public FormFileEditor() {
        this(null);
    }

    /** Spec для add_form_attribute. */
    public record ColumnSpec(String name, String type, String title) { }

    public record AttributeSpec(String name, String type, String titleRu, boolean main, boolean replaceMain,
                               List<ColumnSpec> columns, List<String> itemTypes, String mainTable) {
        public AttributeSpec {
            columns = List.copyOf(columns);
            itemTypes = List.copyOf(itemTypes);
        }
        public AttributeSpec(String name, String type, String titleRu, boolean main, boolean replaceMain) {
            this(name, type, titleRu, main, replaceMain, List.of(), List.of(), null);
        }

        public AttributeSpec(String name, String type, String titleRu, boolean main) {
            this(name, type, titleRu, main, false);
        }
    }

    /** Spec для add_form_command. */
    public record CommandSpec(String name, String titleRu, String handlerName) { }

    /** Spec для add_form_field — FormField bound to data path. */
    public record FieldSpec(String name, String dataPath, String parentPath, String titleRu, String fieldType) {
        public FieldSpec(String name, String dataPath, String parentPath, String titleRu) {
            this(name, dataPath, parentPath, titleRu, null);
        }
    }

    /** Spec для add_form_group. groupType ∈ {Pages, Page, UsualGroup}. */
    public record GroupSpec(String name, String groupType, String parentPath, String titleRu) { }

    /** Spec для add_form_button — Button bound to FormCommand by short name. */
    public record ButtonSpec(String name, String commandName, String parentPath, String titleRu) { }

    /**
     * Что записано для кнопки.
     *
     * @param commandName ссылка на команду в {@code <commandName>} ({@code Form.Command.X},
     *                    {@code CommonCommand.X}, …)
     * @param type        тип кнопки: {@code CommandBarButton} в командной панели (EDT его не
     *                    пишет — значение по умолчанию), иначе {@code UsualButton}
     */
    public record ButtonResult(String commandName, String type) { }

    /** Spec для add_form_table — Table bound to data path (tabular section / dynamic list). */
    public record TableSpec(String name, String dataPath, String parentPath, String titleRu) { }

    /**
     * Spec для set_form_handler.
     * {@code itemPath == null} — form-level handler ({@code <handlers>} на root формы,
     * e.g. ПриСозданииНаСервере, ПриОткрытииНаКлиенте).
     * {@code itemPath != null} — handler на конкретный item (field/group/table/button)
     * по пути через "/" от root.
     */
    public record HandlerSpec(String itemPath, String event, String handlerName, String callType) {
        public HandlerSpec(String itemPath, String event, String handlerName) {
            this(itemPath, event, handlerName, null);
        }
    }

    /** Загрузить XML, добавить &lt;attributes&gt;, сохранить. Бросает если name уже есть. */
    public void addAttribute(IFile formFile, AttributeSpec spec) throws ToolException {
        edit(formFile, () -> {
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();

            // Duplicate check
            NodeList existing = root.getElementsByTagName("attributes");
            for (int i = 0; i < existing.getLength(); i++) {
                Element a = (Element) existing.item(i);
                // only direct children of root
                if (a.getParentNode() != root) continue;
                String existingName = childText(a, "name");
                // Имена 1С без учёта регистра: «Список» и «список» — один реквизит.
                if (existingName != null && spec.name.equalsIgnoreCase(existingName)) {
                    throw new ToolException("attribute '" + spec.name + "' already exists in form '"
                            + formFile.getName() + "'" + (spec.name.equals(existingName) ? ""
                            : " as '" + existingName + "' (names are case-insensitive)"));
                }
            }
            // Реквизит — своя область имён: совпадение с именем элемента формы допустимо.
            Element valueType = buildValueType(doc, spec.type);
            if (spec.main) {
                resolveMainConflict(root, spec.replaceMain);
            }

            int id = nextId(formFile, doc);
            // No-namespace children — match original EDT layout: root has xmlns:form prefix
            // but child elements like <attributes>/<formCommands>/<items> live in empty ns.
            // createElementNS(FORM_NS, ...) would serialize as <attributes xmlns="..."/> — wrong.
            Element attr = doc.createElement("attributes");
            appendText(doc, attr, "name", spec.name);
            if (spec.titleRu != null && !spec.titleRu.isEmpty()) {
                Element title = doc.createElement("title");
                appendText(doc, title, "key", "ru");
                appendText(doc, title, "value", spec.titleRu);
                attr.appendChild(title);
            }
            appendText(doc, attr, "id", Integer.toString(id));
            attr.appendChild(valueType);
            Element view = doc.createElement("view");
            appendText(doc, view, "common", "true");
            attr.appendChild(view);
            Element edit = doc.createElement("edit");
            appendText(doc, edit, "common", "true");
            attr.appendChild(edit);
            if (spec.main) {
                appendText(doc, attr, "main", "true");
                appendText(doc, attr, "savedData", "true");
            }

            appendAttributeDetails(doc, attr, spec, id, childText(valueType, "types"));
            Node anchor = firstChildByName(root, "formCommands");
            if (anchor == null) anchor = firstChildByName(root, "parameters");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) {
                root.insertBefore(attr, anchor);
            } else {
                root.appendChild(attr);
            }

            save(formFile, doc);
            return null;
        });
    }

    /** Колонки реквизита имеют собственные имена и общую с формой нумерацию. */
    private static void appendAttributeDetails(Document doc, Element attr, AttributeSpec spec, int id, String baseType) throws ToolException {
        if (!spec.columns.isEmpty() && !List.of("ValueTable", "ValueTree").contains(baseType)) {
            throw new ToolException("columns допустимы у ValueTable и ValueTree");
        }
        if (!spec.itemTypes.isEmpty() && !"ValueList".equals(baseType)) {
            throw new ToolException("itemTypes допустимы у ValueList");
        }
        if (spec.mainTable != null && !"DynamicList".equals(baseType)) {
            throw new ToolException("mainTable применяется к DynamicList");
        }
        var names = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (ColumnSpec column : spec.columns) {
            if (column.name() == null || column.name().isBlank() || !names.add(column.name())) {
                throw new ToolException("Пустое или повторное имя колонки: " + column.name());
            }
            Element element = doc.createElement("columns");
            appendText(doc, element, "name", column.name());
            if (column.title() != null) {
                Element title = doc.createElement("title");
                appendText(doc, title, "key", "ru");
                appendText(doc, title, "value", column.title());
                element.appendChild(title);
            }
            appendText(doc, element, "id", Integer.toString(++id));
            element.appendChild(buildValueType(doc, column.type()));
            for (String right : List.of("view", "edit")) {
                Element permission = doc.createElement(right);
                appendText(doc, permission, "common", "true");
                element.appendChild(permission);
            }
            attr.appendChild(element);
        }
        if ("ValueList".equals(baseType)) {
            Element info = doc.createElement("extInfo");
            info.setAttributeNS(XSI_NS, "xsi:type", "form:ValueListExtInfo");
            if (!spec.itemTypes.isEmpty()) {
                Element types = doc.createElement("itemValueType");
                var used = new java.util.HashSet<String>();
                for (String itemType : spec.itemTypes) {
                    Element parsed = buildValueType(doc, itemType);
                    Element type = firstChildElement(parsed, "types");
                    if (!used.add(type.getTextContent())) throw new ToolException("Повтор типа элемента списка: " + itemType);
                    Node firstQualifier = types.getFirstChild();
                    while (firstQualifier != null && "types".equals(firstQualifier.getNodeName())) {
                        firstQualifier = firstQualifier.getNextSibling();
                    }
                    types.insertBefore(type, firstQualifier);
                    while (parsed.hasChildNodes()) types.appendChild(parsed.getFirstChild());
                }
                info.appendChild(types);
            }
            attr.appendChild(info);
        } else if ("DynamicList".equals(baseType)) {
            if (spec.mainTable == null || spec.mainTable.isBlank()) throw new ToolException("Для DynamicList укажите mainTable");
            Element info = doc.createElement("extInfo");
            info.setAttributeNS(XSI_NS, "xsi:type", "form:DynamicListExtInfo");
            appendText(doc, info, "mainTable", spec.mainTable);
            appendText(doc, info, "dynamicDataRead", "true");
            appendText(doc, info, "autoFillAvailableFields", "true");
            appendText(doc, info, "autoSaveUserSettings", "true");
            appendText(doc, info, "getInvisibleFieldPresentations", "true");
            attr.appendChild(info);
        }
    }

    /** Загрузить XML, добавить &lt;formCommands&gt;, сохранить. */
    public void addCommand(IFile formFile, CommandSpec spec) throws ToolException {
        edit(formFile, () -> {
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();

            // Duplicate check
            NodeList existing = root.getElementsByTagName("formCommands");
            for (int i = 0; i < existing.getLength(); i++) {
                Element c = (Element) existing.item(i);
                if (c.getParentNode() != root) continue;
                String existingName = childText(c, "name");
                if (spec.name.equals(existingName)) {
                    throw new ToolException("command '" + spec.name + "' already exists in form '"
                            + formFile.getName() + "'");
                }
            }

            int id = nextId(formFile, doc);
            Element cmd = doc.createElement("formCommands");
            appendText(doc, cmd, "name", spec.name);
            if (spec.titleRu != null && !spec.titleRu.isEmpty()) {
                Element title = doc.createElement("title");
                appendText(doc, title, "key", "ru");
                appendText(doc, title, "value", spec.titleRu);
                cmd.appendChild(title);
            }
            appendText(doc, cmd, "id", Integer.toString(id));
            Element use = doc.createElement("use");
            appendText(doc, use, "common", "true");
            cmd.appendChild(use);
            // action with handler
            Element action = doc.createElement("action");
            action.setAttributeNS(XSI_NS, "xsi:type", "form:FormCommandHandlerContainer");
            Element handler = doc.createElement("handler");
            appendText(doc, handler, "name",
                    spec.handlerName != null && !spec.handlerName.isEmpty()
                            ? spec.handlerName : spec.name);
            action.appendChild(handler);
            cmd.appendChild(action);
            appendText(doc, cmd, "currentRowUse", "Auto");

            Node anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) {
                root.insertBefore(cmd, anchor);
            } else {
                root.appendChild(cmd);
            }

            save(formFile, doc);
            return null;
        });
    }

    // ----------------------------------------------------------------
    // Stage 8c: UI items — fields, groups, buttons, tables, handlers
    // ----------------------------------------------------------------

    /** Добавить FormField (InputField, биндинг к dataPath). */
    public void addField(IFile formFile, FieldSpec spec) throws ToolException {
        insertField(formFile, spec, false);
    }

    @FunctionalInterface
    public interface ExportCheck {
        boolean skipsPath() throws ToolException;
    }

    private record TentativeWrite(byte[] original, long stamp) { }

    /** Для проверки EDT нужен импортированный объект. При отказе восстанавливаем именно свою версию файла. */
    public void addCheckedField(IFile file, FieldSpec spec, ExportCheck check) throws ToolException {
        FileEditLocks.withLock(file, () -> {
            verifyInsertedField(file, spec, check);
            return null;
        });
    }

    private void verifyInsertedField(IFile file, FieldSpec spec, ExportCheck check) throws ToolException {
        TentativeWrite write = insertField(file, spec, true);
        try {
            if (!check.skipsPath()) return;
            throw new ToolException("EDT исключает путь " + spec.dataPath() + " из выгрузки. Создайте поле в "
                    + "ПриСозданииНаСервере (После) или вызовите add_form_field с generateProgrammaticField=true");
        } catch (ToolException | RuntimeException | LinkageError e) {
            try {
                restore(file, write);
            } catch (ToolException rollback) {
                throw new ToolException(e.getMessage() + ". Не удалось восстановить форму: " + rollback.getMessage()
                        + ". Проверьте сохранённое поле перед повтором", rollback);
            }
            awaitModel(file);
            throw new ToolException(e.getMessage() + ". Исходная форма восстановлена", e);
        }
    }

    private static byte[] readBytes(IFile file) throws ToolException {
        try (var input = file.getContents()) {
            return input.readAllBytes();
        } catch (CoreException | IOException e) {
            throw new ToolException("Ошибка чтения " + file.getFullPath(), e);
        }
    }

    private void restore(IFile file, TentativeWrite write) throws ToolException {
        requireSaved(file);
        writeIfUnchanged(file, true, write.stamp(), write.original());
    }

    private static long writeIfUnchanged(IFile file, boolean existed, long stamp, byte[] content) throws ToolException {
        long[] writtenStamp = new long[1];
        try {
            file.getWorkspace().run((org.eclipse.core.runtime.ICoreRunnable) monitor -> {
                if (existed != file.exists() || stamp != file.getModificationStamp()) {
                    throw new CoreException(org.eclipse.core.runtime.Status.error("Файл изменился во время операции: " + file.getFullPath()));
                }
                var bytes = new ByteArrayInputStream(content);
                if (existed) file.setContents(bytes, false, true, monitor);
                else file.create(bytes, false, monitor);
                writtenStamp[0] = file.getModificationStamp();
            }, file.getParent(), org.eclipse.core.resources.IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
        } catch (CoreException e) {
            throw new ToolException(e.getMessage(), e);
        }
        return writtenStamp[0];
    }

    /** Создаёт поле при запуске формы. Сохраняет чужой обработчик После и его исходный модуль. */
    public String addProgrammaticField(IFile formFile, IFile module, FieldSpec spec) throws ToolException {
        return edit(formFile, () -> {
            requireSaved(formFile);
            requireSaved(module);
            long formStamp = formFile.getModificationStamp();
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();
            requireFreeItemName(doc, spec.name(), false);
            resolveParent(root, spec.parentPath());
            String kind = resolveFieldType(root, spec);
            String event = "OnCreateAtServer";
            Element binding = null;
            for (Node child = root.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element e && "handlers".equals(e.getNodeName()) && event.equals(childText(e, "event"))) {
                    if (binding != null || !"After".equals(childText(e, "callType"))) {
                        throw new ToolException("У формы уже есть несовместимый обработчик ПриСозданииНаСервере");
                    }
                    binding = e;
                }
            }
            String previous = binding == null ? null : childText(binding, "name");
            boolean exists = module.exists();
            long moduleStamp = module.getModificationStamp();
            String source = exists ? new String(readBytes(module), StandardCharsets.UTF_8) : "";
            var plan = ProgrammaticFormField.plan(source, previous, spec, kind);
            TentativeWrite bindingWrite = null;
            if (!plan.handler().equals(previous)) {
                byte[] original = readBytes(formFile);
                if (binding == null) {
                    binding = doc.createElement("handlers");
                    binding.setAttributeNS(XSI_NS, "xsi:type", "form:EventHandlerExtension");
                    appendText(doc, binding, "event", event);
                    appendText(doc, binding, "name", plan.handler());
                    appendText(doc, binding, "callType", "After");
                    root.insertBefore(binding, firstChildByName(root, "extInfo"));
                } else {
                    Node name = firstChildByName(binding, "name");
                    if (name == null) throw new ToolException("У обработчика формы отсутствует имя");
                    name.setTextContent(plan.handler());
                }
                bindingWrite = new TentativeWrite(original, save(formFile, doc, formStamp));
            }
            try {
                if (!source.equals(plan.module())) {
                    requireSaved(module);
                    writeIfUnchanged(module, exists, moduleStamp, plan.module().getBytes(StandardCharsets.UTF_8));
                }
            } catch (ToolException e) {
                if (bindingWrite != null) restore(formFile, bindingWrite);
                throw new ToolException("Не удалось записать обработчик: " + e.getMessage(), e);
            }
            return plan.handler();
        }, module);
    }

    private TentativeWrite insertField(IFile formFile, FieldSpec spec, boolean forExport) throws ToolException {
        return edit(formFile, () -> {
            long stamp = formFile.getModificationStamp();
            byte[] original = forExport ? readBytes(formFile) : null;
            Document doc = XmlFiles.read(formFile);
            appendField(formFile, spec, doc);
            if (forExport) return new TentativeWrite(original, save(formFile, doc, stamp));
            save(formFile, doc);
            return null;
        });
    }

    private static void appendField(IFile formFile, FieldSpec spec, Document doc) throws ToolException {
        Element root = doc.getDocumentElement();
        Element parentItem = resolveParent(root, spec.parentPath);

        requireFreeItemName(doc, spec.name, true);
        String fieldType = resolveFieldType(root, spec);

        int id    = nextId(formFile, doc);
        int tipId = nextIdAfter(doc, id);
        int menId = nextIdAfter(doc, tipId);

        Element item = doc.createElement("items");
        item.setAttributeNS(XSI_NS, "xsi:type", "form:FormField");
        appendText(doc, item, "name", spec.name);
        appendText(doc, item, "id",   Integer.toString(id));
        if (spec.titleRu != null && !spec.titleRu.isEmpty()) {
            Element title = doc.createElement("title");
            appendText(doc, title, "key", "ru");
            appendText(doc, title, "value", spec.titleRu);
            item.appendChild(title);
        }
        appendText(doc, item, "visible", "true");
        appendText(doc, item, "enabled", "true");
        Element uv = doc.createElement("userVisible");
        appendText(doc, uv, "common", "true");
        item.appendChild(uv);
        Element dp = doc.createElement("dataPath");
        dp.setAttributeNS(XSI_NS, "xsi:type", "form:DataPath");
        appendText(doc, dp, "segments", spec.dataPath);
        item.appendChild(dp);
        item.appendChild(buildExtendedTooltip(doc, spec.name, tipId));
        item.appendChild(buildContextMenu(doc, spec.name, menId));
        appendText(doc, item, "type", fieldType);
        boolean inTable = false;
        for (Node ancestor = parentItem; ancestor instanceof Element element; ancestor = ancestor.getParentNode()) {
            if ("Table".equals(localType(element))) {
                inTable = true;
                break;
            }
        }
        appendText(doc, item, "editMode", inTable ? "Auto" : "Enter");
        Element extInfo = doc.createElement("extInfo");
        if (CHECK_BOX_FIELD.equals(fieldType)) {
            extInfo.setAttributeNS(XSI_NS, "xsi:type", "form:CheckBoxFieldExtInfo");
        } else {
            extInfo.setAttributeNS(XSI_NS, "xsi:type", "form:InputFieldExtInfo");
            appendText(doc, extInfo, "autoMaxWidth", "true");
            appendText(doc, extInfo, "autoMaxHeight", "true");
            appendText(doc, extInfo, "chooseType", "true");
            appendText(doc, extInfo, "typeDomainEnabled", "true");
            appendText(doc, extInfo, "textEdit", "true");
        }
        item.appendChild(extInfo);

        insertItem(root, parentItem, item);
        registerListColumn(doc, root, spec.dataPath);
    }

    private static final String INPUT_FIELD = "InputField";
    private static final String CHECK_BOX_FIELD = "CheckBoxField";

    /**
     * Вид поля: явный {@code fieldType}, иначе {@code CheckBoxField} для реквизита формы с единственным
     * типом {@code Boolean} (путь из одного сегмента), иначе {@code InputField}. Тип реквизита объекта
     * ({@code Объект.Флаг}) без метаданных неизвестен: поле ввода и предупреждение.
     */
    private static String resolveFieldType(Element root, FieldSpec spec) throws ToolException {
        if (spec.fieldType != null && !spec.fieldType.isEmpty()) {
            if (INPUT_FIELD.equals(spec.fieldType) || CHECK_BOX_FIELD.equals(spec.fieldType)) {
                return spec.fieldType;
            }
            throw new ToolException("fieldType must be one of {" + INPUT_FIELD + ", " + CHECK_BOX_FIELD
                    + "}, got: '" + spec.fieldType + "'");
        }
        String[] segments = spec.dataPath.split("\\.");
        if (segments.length == 1) {
            Element attribute = findAttribute(root, segments[0]);
            if (attribute != null && isBooleanOnly(attribute)) return CHECK_BOX_FIELD;
        } else if (segments.length > 1 && !isDynamicListPath(root, segments)) {
            ToolWarnings.add("the type of data path '" + spec.dataPath + "' is not known without metadata, the "
                    + "field is created as InputField; for a Boolean value pass fieldType=CheckBoxField");
        }
        return INPUT_FIELD;
    }

    private static Element findAttribute(Element root, String name) {
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && "attributes".equals(k.getNodeName())
                    && name.equalsIgnoreCase(childText((Element) k, "name"))) {
                return (Element) k;
            }
        }
        return null;
    }

    /** Единственный тип значения реквизита — {@code Boolean}. */
    private static boolean isBooleanOnly(Element attribute) {
        Element valueType = firstChildElement(attribute, "valueType");
        if (valueType == null) return false;
        int count = 0;
        boolean isBoolean = false;
        for (Node n = valueType.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "types".equals(e.getTagName())) {
                count++;
                isBoolean = "Boolean".equals(e.getTextContent().trim());
            }
        }
        return count == 1 && isBoolean;
    }

    private static boolean isDynamicList(Element attribute) {
        Element valueType = firstChildElement(attribute, "valueType");
        if (valueType == null) return false;
        for (Node n = valueType.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "types".equals(e.getTagName())
                    && "DynamicList".equals(e.getTextContent().trim())) {
                return true;
            }
        }
        return false;
    }

    /** Путь {@code Список.Колонка} (ровно два сегмента) к реквизиту-динамическому списку. */
    private static boolean isDynamicListPath(Element root, String[] segments) {
        if (segments.length != 2) return false;
        Element attribute = findAttribute(root, segments[0]);
        return attribute != null && isDynamicList(attribute);
    }

    /**
     * Колонка динамического списка без {@code notDefaultUseAlwaysAttributes} проходит валидатор, но
     * сборка внешнего файла падает (A32). Узел — {@code form:DataPath} с одним сегментом, после
     * {@code edit} и уже имеющихся таких узлов, до {@code main}. Вложенный путь
     * ({@code Список.Ссылка.Наименование}) не регистрируется: это не колонка списка.
     */
    private static void registerListColumn(Document doc, Element root, String dataPath) {
        String[] segments = dataPath.split("\\.");
        if (!isDynamicListPath(root, segments)) return;
        Element attribute = findAttribute(root, segments[0]);
        Node last = null;
        for (Node n = attribute.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "notDefaultUseAlwaysAttributes".equals(e.getTagName())) {
                if (dataPath.equals(childText(e, "segments"))) return;
                last = e;
            }
        }
        Element node = doc.createElement("notDefaultUseAlwaysAttributes");
        node.setAttributeNS(XSI_NS, "xsi:type", "form:DataPath");
        appendText(doc, node, "segments", dataPath);
        if (last == null) last = firstChildByName(attribute, "edit");
        if (last == null) last = firstChildByName(attribute, "view");
        if (last == null) last = firstChildByName(attribute, "valueType");
        if (last != null && last.getNextSibling() != null) {
            attribute.insertBefore(node, last.getNextSibling());
        } else {
            attribute.appendChild(node);
        }
        ToolWarnings.add("column '" + dataPath + "' is registered in notDefaultUseAlwaysAttributes of the "
                + "dynamic list; its presence in the list query is not checked");
    }

    /** Элементы формы с именем: сами элементы, командные панели, меню, подсказки, дополнения таблиц. */
    private static final java.util.Set<String> NAMED_ITEM_TAGS = java.util.Set.of(
        "items", "autoCommandBar", "contextMenu", "extendedTooltip",
        "searchStringAddition", "viewStatusAddition", "searchControlAddition");

    /** Разделы формы, где {@code <name>} относится не к элементам (своя область имён). */
    private static final java.util.Set<String> NON_ITEM_TAGS = java.util.Set.of(
        "attributes", "formCommands", "parameters", "commandInterface", "handlers");

    /** Имена всех элементов формы (нижний регистр: как записано). */
    private static java.util.Map<String, String> itemNames(Document doc) {
        java.util.Map<String, String> names = new java.util.HashMap<>();
        collectItemNames(doc.getDocumentElement(), names);
        return names;
    }

    private static void collectItemNames(Element node, java.util.Map<String, String> names) {
        for (Node k = node.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (!(k instanceof Element e) || NON_ITEM_TAGS.contains(e.getTagName())) continue;
            if (NAMED_ITEM_TAGS.contains(e.getTagName())) {
                String n = childText(e, "name");
                if (n != null && !n.isBlank()) {
                    names.putIfAbsent(n.trim().toLowerCase(java.util.Locale.ROOT), n.trim());
                }
            }
            collectItemNames(e, names);
        }
    }

    /**
     * Имя элемента уникально по всей форме без учёта регистра, включая командные панели и контекстные
     * меню. {@code withGenerated}: те же правила для имён, которые инструмент порождает сам
     * ({@code <Имя>РасширеннаяПодсказка}, {@code <Имя>КонтекстноеМеню}).
     */
    private static void requireFreeItemName(Document doc, String name, boolean withGenerated) throws ToolException {
        java.util.Map<String, String> names = itemNames(doc);
        java.util.List<String> candidates = new java.util.ArrayList<>();
        candidates.add(name);
        if (withGenerated) {
            candidates.add(name + "РасширеннаяПодсказка");
            candidates.add(name + "КонтекстноеМеню");
        }
        for (String candidate : candidates) {
            String found = names.get(candidate.toLowerCase(java.util.Locale.ROOT));
            if (found != null) {
                throw new ToolException("item '" + name + "' already exists in the form"
                        + (candidate.equals(name) ? "" : " (generated name '" + candidate + "' is taken)")
                        + (found.equals(candidate) ? "" : " as '" + found + "'")
                        + ": item names are unique across the whole form, case-insensitively, including "
                        + "command bars and context menus. Nothing was written");
            }
        }
    }

    /** Главный реквизит единственный: второй отказ, либо {@code replaceMain} снимает признак с прежнего. */
    private static void resolveMainConflict(Element root, boolean replaceMain) throws ToolException {
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE || !"attributes".equals(k.getNodeName())) continue;
            Element a = (Element) k;
            Element main = firstChildElement(a, "main");
            if (main == null || !"true".equals(main.getTextContent().trim())) continue;
            if (!replaceMain) {
                throw new ToolException("form already has a main attribute '" + childText(a, "name")
                        + "': a form has exactly one. Pass replaceMain=true to take the main flag away from it, "
                        + "or add the attribute without main. Nothing was written");
            }
            a.removeChild(main);
            // savedData ставился вместе с main (add_form_attribute); у прежнего главного без main он теряет смысл.
            Element savedData = firstChildElement(a, "savedData");
            if (savedData != null) {
                a.removeChild(savedData);
            }
            ToolWarnings.add("main flag taken away from attribute '" + childText(a, "name") + "'"
                + (savedData != null ? " (savedData removed with it)" : ""));
            return;
        }
    }

    /** Добавить FormGroup типа Pages/Page/UsualGroup. */
    public void addGroup(IFile formFile, GroupSpec spec) throws ToolException {
        edit(formFile, () -> {
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();
            Element parentItem = resolveParent(root, spec.parentPath);

            requireFreeItemName(doc, spec.name, true);

            int id    = nextId(formFile, doc);
            int tipId = nextIdAfter(doc, id);

            Element item = doc.createElement("items");
            item.setAttributeNS(XSI_NS, "xsi:type", "form:FormGroup");
            appendText(doc, item, "name", spec.name);
            appendText(doc, item, "id",   Integer.toString(id));
            appendText(doc, item, "visible", "true");
            appendText(doc, item, "enabled", "true");
            Element uv = doc.createElement("userVisible");
            appendText(doc, uv, "common", "true");
            item.appendChild(uv);
            if (spec.titleRu != null && !spec.titleRu.isEmpty()) {
                Element title = doc.createElement("title");
                appendText(doc, title, "key", "ru");
                appendText(doc, title, "value", spec.titleRu);
                item.appendChild(title);
            }
            item.appendChild(buildExtendedTooltip(doc, spec.name, tipId));

            String typeTag;
            String extInfoType;
            Element extInfo = doc.createElement("extInfo");
            switch (spec.groupType) {
                case "Pages":
                    typeTag = "Pages";
                    extInfoType = "form:PagesGroupExtInfo";
                    extInfo.setAttributeNS(XSI_NS, "xsi:type", extInfoType);
                    appendText(doc, extInfo, "currentRowUse", "Auto");
                    appendText(doc, extInfo, "pagesRepresentation", "TabsOnTop");
                    break;
                case "Page":
                    typeTag = "Page";
                    extInfoType = "form:PageGroupExtInfo";
                    extInfo.setAttributeNS(XSI_NS, "xsi:type", extInfoType);
                    appendText(doc, extInfo, "group", "Vertical");
                    appendText(doc, extInfo, "showTitle", "true");
                    break;
                case "UsualGroup":
                    typeTag = "UsualGroup";
                    extInfoType = "form:UsualGroupExtInfo";
                    extInfo.setAttributeNS(XSI_NS, "xsi:type", extInfoType);
                    appendText(doc, extInfo, "group", "Vertical");
                    appendText(doc, extInfo, "showLeftMargin", "true");
                    appendText(doc, extInfo, "united", "true");
                    appendText(doc, extInfo, "throughAlign", "Auto");
                    appendText(doc, extInfo, "currentRowUse", "Auto");
                    break;
                default:
                    throw new ToolException("groupType must be one of {Pages, Page, UsualGroup}, got: '"
                            + spec.groupType + "'");
            }
            appendText(doc, item, "type", typeTag);
            item.appendChild(extInfo);

            insertItem(root, parentItem, item);
            save(formFile, doc);
            return null;
        });
    }

    /**
     * Добавить Button, привязанную к команде.
     *
     * <p>Ссылка на команду: короткое имя — команда формы ({@code Form.Command.X}; должна уже
     * существовать, иначе EDT покажет ошибку при открытии формы), полная ссылка
     * ({@code CommonCommand.X}, {@code Form.Command.X}, {@code Form.StandardCommand.X}) — как есть.
     *
     * <p>Тип — по месту, как у EDT: в командной панели ({@code autoCommandBar} формы или таблицы,
     * группа-командная панель, группа кнопок, подменю) — {@code CommandBarButton}, который EDT не
     * сериализует (значение по умолчанию); в обычной группе и в корне — {@code UsualButton}.
     * Командная панель адресуется в {@code parentPath} по имени, как группа:
     * {@code ФормаКоманднаяПанель}, {@code Группа/Список/СписокКоманднаяПанель}.
     */
    public ButtonResult addButton(IFile formFile, ButtonSpec spec) throws ToolException {
        return edit(formFile, () -> {
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();
            Element parentItem = resolveParent(root, spec.parentPath);

            requireFreeItemName(doc, spec.name, true);

            int id    = nextId(formFile, doc);
            int tipId = nextIdAfter(doc, id);

            Element item = doc.createElement("items");
            item.setAttributeNS(XSI_NS, "xsi:type", "form:Button");
            appendText(doc, item, "name", spec.name);
            appendText(doc, item, "id",   Integer.toString(id));
            if (spec.titleRu != null && !spec.titleRu.isEmpty()) {
                Element title = doc.createElement("title");
                appendText(doc, title, "key", "ru");
                appendText(doc, title, "value", spec.titleRu);
                item.appendChild(title);
            }
            appendText(doc, item, "visible", "true");
            appendText(doc, item, "enabled", "true");
            Element uv = doc.createElement("userVisible");
            appendText(doc, uv, "common", "true");
            item.appendChild(uv);
            item.appendChild(buildExtendedTooltip(doc, spec.name, tipId));
            boolean inCommandBar = isCommandBarContainer(parentItem);
            if (!inCommandBar) {
                appendText(doc, item, "type", "UsualButton");
            }
            String commandRef = commandReference(spec.commandName);
            requireCommandExists(doc, commandRef);
            appendText(doc, item, "commandName", commandRef);
            appendText(doc, item, "representation", "Auto");
            appendText(doc, item, "autoMaxWidth", "true");
            appendText(doc, item, "autoMaxHeight", "true");
            appendText(doc, item, "placementArea", "UserCmds");

            insertItem(root, parentItem, item);
            save(formFile, doc);
            return new ButtonResult(commandRef, inCommandBar ? "CommandBarButton" : "UsualButton");
        });
    }

    /** Префиксы полных ссылок на команду в {@code <commandName>} кнопки. */
    private static final String[] COMMAND_REFERENCE_PREFIXES = {
        "Form.Command.", "Form.StandardCommand.", "Form.Item.", "CommonCommand.", "StandardCommand."
    };

    private static boolean hasFormCommand(Document doc, String name) {
        NodeList cmds = doc.getDocumentElement().getChildNodes();
        for (int i = 0; i < cmds.getLength(); i++) {
            Node k = cmds.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && "formCommands".equals(k.getNodeName())
                    && name.equalsIgnoreCase(childText((Element) k, "name"))) {
                return true;
            }
        }
        return false;
    }

    /** Заимствованная форма: на корне {@code objectBelonging=Adopted} либо есть {@code baseForm} (допущение, зонд не снимался). */
    private static boolean isAdoptedForm(Element root) {
        return "Adopted".equals(childText(root, "objectBelonging")) || firstChildByName(root, "baseForm") != null;
    }

    /**
     * Ссылка не должна вести в пустоту: команда формы ({@code Form.Command.X}) есть в {@code formCommands},
     * штатная команда элемента ({@code Form.Item.<Элемент>.StandardCommand.<Команда>}) — у существующего
     * элемента. Битая ссылка проходит валидатор, но форма не открывается.
     */
    private static void requireCommandExists(Document doc, String ref) throws ToolException {
        if (ref.startsWith("Form.Command.")) {
            String name = ref.substring("Form.Command.".length());
            if (isAdoptedForm(doc.getDocumentElement())) {
                // Заимствованная форма хранит в файле только свои команды: команда основной формы здесь не видна.
                boolean found = hasFormCommand(doc, name);
                if (!found) {
                    ToolWarnings.add("form is adopted: command '" + name + "' is not in this file and cannot be "
                        + "checked here (it may come from the main configuration); verify the reference after export");
                }
                return;
            }
            if (hasFormCommand(doc, name)) {
                return;
            }
            throw new ToolException("form command '" + name + "' not found in this form: add it with "
                    + "add_form_command first, or pass a full reference (CommonCommand.X, "
                    + "Form.StandardCommand.X). Nothing was written");
        }
        if (ref.startsWith("Form.Item.")) {
            String rest = ref.substring("Form.Item.".length());
            int at = rest.indexOf(".StandardCommand.");
            if (at <= 0 || at + ".StandardCommand.".length() >= rest.length()) {
                throw new ToolException("reference '" + ref + "' must look like "
                        + "Form.Item.<Item>.StandardCommand.<Command>. Nothing was written");
            }
            String item = rest.substring(0, at);
            if (!itemNames(doc).containsKey(item.toLowerCase(java.util.Locale.ROOT))) {
                throw new ToolException("item '" + item + "' from reference '" + ref
                        + "' not found in this form. Nothing was written");
            }
        }
    }

    /** Полная ссылка на команду: короткое имя — команда формы, полная ссылка — как есть. */
    static String commandReference(String commandName) {
        for (String prefix : COMMAND_REFERENCE_PREFIXES) {
            if (commandName.startsWith(prefix)) return commandName;
        }
        return "Form.Command." + commandName;
    }

    /** Типы групп формы, кнопки которых — кнопки командной панели. */
    private static final java.util.Set<String> COMMAND_BAR_GROUP_TYPES =
        java.util.Set.of("CommandBar", "ButtonGroup", "Popup");

    /**
     * Контейнер — командная панель: {@code autoCommandBar} формы/таблицы или группа с типом
     * командной панели. У группы кнопок EDT тип не пишет (значение по умолчанию), такие группы
     * встречаются только внутри командных панелей.
     */
    private static boolean isCommandBarContainer(Element container) {
        if ("autoCommandBar".equals(container.getTagName())) return true;
        if (!"items".equals(container.getTagName())) return false;
        if (!"form:FormGroup".equals(container.getAttributeNS(XSI_NS, "type"))) return false;
        String type = childText(container, "type");
        return type == null || COMMAND_BAR_GROUP_TYPES.contains(type);
    }

    private record TableAddition(String tag, String suffix, String type) { }

    private static final List<TableAddition> TABLE_ADDITIONS = List.of(
            new TableAddition("searchStringAddition", "СтрокаПоиска", "SearchStringAddition"),
            new TableAddition("viewStatusAddition", "СостояниеПросмотра", "ViewStatusAddition"),
            new TableAddition("searchControlAddition", "УправлениеПоиском", "SearchControlAddition"));

    /**
     * Добавить Table (для табличной части или динамического списка).
     * dataPath — обычно имя реквизита формы типа DynamicList или TabularSection,
     * e.g. "Список" или "Товары".
     */
    public void addTable(IFile formFile, TableSpec spec) throws ToolException {
        edit(formFile, () -> {
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();
            Element parentItem = resolveParent(root, spec.parentPath);

            requireFreeItemName(doc, spec.name, false);

            int id = nextId(formFile, doc);

            Element item = doc.createElement("items");
            item.setAttributeNS(XSI_NS, "xsi:type", "form:Table");
            appendText(doc, item, "name", spec.name);
            appendText(doc, item, "id",   Integer.toString(id));
            if (spec.titleRu != null && !spec.titleRu.isEmpty()) {
                Element title = doc.createElement("title");
                appendText(doc, title, "key", "ru");
                appendText(doc, title, "value", spec.titleRu);
                item.appendChild(title);
            }
            appendText(doc, item, "visible", "true");
            appendText(doc, item, "enabled", "true");
            Element uv = doc.createElement("userVisible");
            appendText(doc, uv, "common", "true");
            item.appendChild(uv);
            Element dp = doc.createElement("dataPath");
            dp.setAttributeNS(XSI_NS, "xsi:type", "form:DataPath");
            appendText(doc, dp, "segments", spec.dataPath);
            item.appendChild(dp);
            appendText(doc, item, "titleLocation", "None");

            Element bar = doc.createElement("autoCommandBar");
            appendText(doc, bar, "name", spec.name + "КоманднаяПанель");
            appendText(doc, bar, "id", Integer.toString(++id));
            appendText(doc, bar, "horizontalAlign", "Left");
            item.appendChild(bar);
            for (TableAddition addition : TABLE_ADDITIONS) {
                String name = spec.name + addition.suffix();
                Element node = doc.createElement(addition.tag());
                appendText(doc, node, "name", name);
                appendText(doc, node, "id", Integer.toString(++id));
                node.appendChild(buildExtendedTooltip(doc, name, ++id));
                node.appendChild(buildContextMenu(doc, name, ++id));
                if (!"SearchStringAddition".equals(addition.type())) appendText(doc, node, "type", addition.type());
                appendText(doc, node, "source", spec.name);
                Element info = doc.createElement("extInfo");
                info.setAttributeNS(XSI_NS, "xsi:type", "form:" + addition.type() + "ExtInfo");
                appendText(doc, info, "autoMaxWidth", "true");
                if ("ViewStatusAddition".equals(addition.type())) appendText(doc, info, "horizontalLocation", "Left");
                node.appendChild(info);
                item.appendChild(node);
            }
            item.appendChild(buildExtendedTooltip(doc, spec.name, ++id));
            item.appendChild(buildContextMenu(doc, spec.name, ++id));
            appendText(doc, item, "autoMaxWidth", "true");
            appendText(doc, item, "autoMaxHeight", "true");
            appendText(doc, item, "header", "true");
            appendText(doc, item, "headerHeight", "1");
            appendText(doc, item, "footerHeight", "1");
            Element attribute = findAttribute(root, spec.dataPath);
            if (attribute != null && isDynamicList(attribute)) {
                Element info = doc.createElement("extInfo");
                info.setAttributeNS(XSI_NS, "xsi:type", "form:DynamicListTableExtInfo");
                appendText(doc, info, "autoRefreshPeriod", "60");
                appendText(doc, info, "showRoot", "true");
                item.appendChild(info);
            }
            var existing = itemNames(doc);
            var generated = new java.util.HashMap<String, String>();
            collectItemNames(item, generated);
            for (var entry : generated.entrySet()) {
                if (existing.containsKey(entry.getKey())) throw new ToolException("Имя элемента таблицы уже занято: " + entry.getValue());
            }
            insertItem(root, parentItem, item);
            save(formFile, doc);
            return null;
        });
    }

    /**
     * Добавить {@code <handlers>} на root формы или на конкретный item — в тот узел, где его
     * держит EDT: на сам элемент или внутрь его {@code <extInfo>} ({@link FormEventPlacement}).
     * Обработчик, записанный не в тот узел, EDT не показывает на форме и в клиенте не вызывает.
     *
     * <p>itemPath = null → root формы. Позиция внутри {@code extInfo} — как в корпусе UT-Demo:
     * {@code handlers} идут первыми, до остальных свойств, новый — после уже имеющихся.
     *
     * @return {@code "extInfo"} или {@code "item"} (на самом корне/элементе)
     */
    public String setHandler(IFile formFile, HandlerSpec spec) throws ToolException {
        return edit(formFile, () -> {
            Document doc = XmlFiles.read(formFile);
            Element root = doc.getDocumentElement();
            boolean isRoot = spec.itemPath == null || spec.itemPath.isEmpty();
            Element host = isRoot ? root : resolveParent(root, spec.itemPath);
            String hostType = isRoot ? FormEventPlacement.ROOT : localType(host);
            String where = isRoot ? "form root" : "item '" + spec.itemPath + "'";
            boolean inExt = FormEventPlacement.inExtInfo(hostType, spec.event);

            // Дубль ищем в обоих узлах: форма, испорченная прежней версией, держит событие не там.
            Element ext = firstChildElement(host, "extInfo");
            boolean onHost = hasHandler(host, spec.event);
            boolean inExtInfoNode = ext != null && hasHandler(ext, spec.event);
            if (inExt ? inExtInfoNode : onHost) {
                throw new ToolException("handler for event '" + spec.event + "' already exists on " + where);
            }
            if (inExt && onHost) {
                throw new ToolException("handler for event '" + spec.event + "' already exists on " + where
                        + ", but on the element, not in extInfo: EDT keeps this event in extInfo, the "
                        + "form was damaged by an earlier version; move <handlers> into extInfo manually");
            }
            if (!inExt && inExtInfoNode) {
                throw new ToolException("handler for event '" + spec.event + "' already exists on " + where
                        + ", but in extInfo, not on the element: EDT keeps this event on the element, the "
                        + "form was damaged by an earlier version; move <handlers> out of extInfo manually");
            }

            Element handler = doc.createElement("handlers");
            appendText(doc, handler, "event", spec.event);
            appendText(doc, handler, "name",  spec.handlerName);
            if (spec.callType != null) {
                if (formFile.getParent().findMember("BaseForm/Form.form") == null) {
                    throw new ToolException("callType применим к обработчику заимствованной формы");
                }
                handler.setAttributeNS(XSI_NS, "xsi:type", "form:EventHandlerExtension");
                appendText(doc, handler, "callType", spec.callType);
            }

            if (inExt) {
                if (ext == null) ext = createMissingExtInfo(doc, host, hostType, spec.event, where);
                String kind = localType(ext);
                if (!FormEventPlacement.extInfoAccepts(hostType, kind, spec.event)) {
                    throw new ToolException("event '" + spec.event + "' cannot be bound on " + where
                            + ": its extInfo is " + (kind == null ? "untyped" : kind) + ", which has no "
                            + "such event (" + acceptingKinds(hostType, spec.event) + ")");
                }
                insertIntoExtInfo(ext, handler);
                save(formFile, doc);
                return "extInfo";
            }

            host.insertBefore(handler, firstChildByName(host, "extInfo"));
            save(formFile, doc);
            return "item";
        });
    }

    /** {@code true}, если у узла есть прямой {@code <handlers>} с этим событием. */
    private static boolean hasHandler(Element node, String event) {
        NodeList kids = node.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node n = kids.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && "handlers".equals(n.getNodeName())
                    && event.equals(childText((Element) n, "event"))) {
                return true;
            }
        }
        return false;
    }

    /** Локальное имя {@code xsi:type} элемента ({@code form:FormField} → {@code FormField}). */
    private static String localType(Element e) {
        String t = e.getAttributeNS(XSI_NS, "type");
        if (t == null || t.isEmpty()) return null;
        int c = t.indexOf(':');
        return c >= 0 ? t.substring(c + 1) : t;
    }

    private static Element firstChildElement(Element parent, String tag) {
        Node n = firstChildByName(parent, tag);
        return n instanceof Element e ? e : null;
    }

    private static String acceptingKinds(String hostType, String event) {
        if ("Table".equals(hostType)) return "only DynamicListTableExtInfo has it";
        if (FormEventPlacement.extInfoAccepts(hostType, "ReportFormExtInfo", event)) {
            return "report events live in ReportFormExtInfo";
        }
        return "write events live in the extInfo of object forms";
    }

    /**
     * У элемента нет {@code <extInfo>}, а событие живёт в нём. Корень: extInfo формы появляется
     * вместе с главным реквизитом — отказ. Поле ввода и надпись создаём так же, как
     * {@code add_form_field} и EDT; остальные виды (таблица, группа, картинка...) — отказ: вид
     * {@code extInfo} и его обязательные свойства неизвестны.
     */
    private static Element createMissingExtInfo(Document doc, Element host, String hostType,
                                                String event, String where) throws ToolException {
        if (FormEventPlacement.ROOT.equals(hostType)) {
            throw new ToolException("event '" + event + "' lives in the extInfo of the form, but this "
                    + "form has none: extInfo of the form appears together with the main attribute "
                    + "(object, list, report). Add the main attribute first (add_form_attribute with "
                    + "main=true), then bind the handler");
        }
        String subType = childText(host, "type");
        Element ext = null;
        if ("FormField".equals(hostType) && "InputField".equals(subType)) {
            ext = doc.createElement("extInfo");
            ext.setAttributeNS(XSI_NS, "xsi:type", "form:InputFieldExtInfo");
            appendText(doc, ext, "autoMaxWidth", "true");
            appendText(doc, ext, "autoMaxHeight", "true");
            appendText(doc, ext, "chooseType", "true");
            appendText(doc, ext, "typeDomainEnabled", "true");
            appendText(doc, ext, "textEdit", "true");
        } else if ("Decoration".equals(hostType) && "Label".equals(subType)) {
            ext = doc.createElement("extInfo");
            ext.setAttributeNS(XSI_NS, "xsi:type", "form:LabelDecorationExtInfo");
            appendText(doc, ext, "horizontalAlign", "Left");
        }
        if ("Table".equals(hostType)) {
            throw new ToolException("event '" + event + "' lives in extInfo, but " + where
                    + " has none: only a dynamic list table (DynamicListTableExtInfo) has this event, "
                    + "an ordinary table does not");
        }
        if (ext == null) {
            throw new ToolException("event '" + event + "' lives in extInfo, but " + where
                    + " has none and its kind (" + hostType + (subType == null ? "" : "/" + subType)
                    + ") is not known to create one; open the form in EDT and set any property of "
                    + "the element so that EDT writes extInfo, then bind the handler");
        }
        host.appendChild(ext);
        return ext;
    }

    /** Вставить {@code handlers} в {@code extInfo}: после последнего имеющегося, иначе первым. */
    private static void insertIntoExtInfo(Element ext, Element handler) {
        Node lastHandlers = null;
        NodeList kids = ext.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node n = kids.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && "handlers".equals(n.getNodeName())) lastHandlers = n;
        }
        if (lastHandlers != null) {
            ext.insertBefore(handler, lastHandlers.getNextSibling());
        } else {
            ext.insertBefore(handler, ext.getFirstChild());
        }
    }

    // --- shared internals для 8c ---

    /** Build standard extendedTooltip block. */
    private static Element buildExtendedTooltip(Document doc, String parentName, int id) {
        Element tip = doc.createElement("extendedTooltip");
        appendText(doc, tip, "name", parentName + "РасширеннаяПодсказка");
        appendText(doc, tip, "id", Integer.toString(id));
        appendText(doc, tip, "type", "Label");
        appendText(doc, tip, "autoMaxWidth", "true");
        appendText(doc, tip, "autoMaxHeight", "true");
        Element ei = doc.createElement("extInfo");
        ei.setAttributeNS(XSI_NS, "xsi:type", "form:LabelDecorationExtInfo");
        appendText(doc, ei, "horizontalAlign", "Left");
        tip.appendChild(ei);
        return tip;
    }

    /** Build standard contextMenu block. */
    private static Element buildContextMenu(Document doc, String parentName, int id) {
        Element ctx = doc.createElement("contextMenu");
        appendText(doc, ctx, "name", parentName + "КонтекстноеМеню");
        appendText(doc, ctx, "id", Integer.toString(id));
        appendText(doc, ctx, "autoFill", "true");
        return ctx;
    }

    /**
     * Найти parent EObject для inserting item. {@code path == null} → root;
     * иначе walk "/" segments через дочерние {@code <items>} по {@code <name>}. Сегментом может
     * быть и командная панель ({@code <autoCommandBar>} формы или таблицы) — по её имени.
     */
    private static Element resolveParent(Element root, String path) throws ToolException {
        if (path == null || path.isEmpty()) return root;
        Element current = root;
        for (String segment : path.split("/")) {
            Element next = findItemChildByName(current, segment);
            if (next == null) next = findCommandBarByName(current, segment);
            if (next == null) {
                throw new ToolException("group path segment '" + segment + "' not found "
                        + "(walking path '" + path + "')");
            }
            current = next;
        }
        return current;
    }

    /** Найти прямой {@code <items>}-child по {@code <name>NAME</name>}. */
    private static Element findItemChildByName(Element parent, String name) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && "items".equals(k.getNodeName())) {
                String n = childText((Element) k, "name");
                if (name.equals(n)) return (Element) k;
            }
        }
        return null;
    }

    /** Прямой {@code <autoCommandBar>}-child с {@code <name>NAME</name>}. */
    private static Element findCommandBarByName(Element parent, String name) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && "autoCommandBar".equals(k.getNodeName())
                && name.equals(childText((Element) k, "name"))) {
                return (Element) k;
            }
        }
        return null;
    }

    /**
     * Вставить item в parent. Для root — same anchor logic как addAttribute
     * (before commandInterface/extInfo). Во вложенный контейнер (группа, командная панель) —
     * как у EDT: после последнего дочернего {@code <items>}, а без них — сразу после
     * {@code <id>}, до свойств контейнера ({@code visible}, {@code type}, {@code horizontalAlign}…).
     */
    private static void insertItem(Element root, Element parent, Element newItem) {
        if (parent == root) {
            Node anchor = firstChildByName(root, "commandBarLocation");
            if (anchor == null) anchor = firstChildByName(root, "autoCommandBar");
            if (anchor == null) anchor = firstChildByName(root, "windowOpeningMode");
            if (anchor == null) anchor = firstChildByName(root, "attributes");
            if (anchor == null) anchor = firstChildByName(root, "commandInterface");
            if (anchor == null) anchor = firstChildByName(root, "extInfo");
            if (anchor != null) root.insertBefore(newItem, anchor);
            else                root.appendChild(newItem);
            return;
        }
        Node after = null;
        for (Node k = parent.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (k.getNodeType() == Node.ELEMENT_NODE && "items".equals(k.getNodeName())) after = k;
        }
        if (after == null) after = firstChildByName(parent, "id");
        if (after == null) after = firstChildByName(parent, "name");
        if (after != null && after.getNextSibling() != null) {
            parent.insertBefore(newItem, after.getNextSibling());
        } else {
            parent.appendChild(newItem);
        }
    }

    /** Следующий ID > {@code prev} среди существующих + ещё неиспользованных. */
    private static int nextIdAfter(Document doc, int prev) {
        return prev + 1;
    }

    /** Найти max существующий {@code <id>} в скоупе документа + 1. */
    private static int nextId(IFile formFile, Document doc) {
        NodeList all = doc.getElementsByTagName("id");
        var folder = formFile.getParent();
        int max = folder != null && folder.findMember("BaseForm/Form.form") != null ? 1_000_000 : 0;
        for (int i = 0; i < all.getLength(); i++) {
            try {
                int v = Integer.parseInt(all.item(i).getTextContent().trim());
                if (v > max) max = v;
            } catch (NumberFormatException ignore) { /* skip */ }
        }
        return max + 1;
    }

    /** Построить {@code <valueType>} по type-выражению ("String(50)", "Number(10,2)", ...). */
    private static Element buildValueType(Document doc, String type) throws ToolException {
        Element vt = doc.createElement("valueType");
        if (type == null || type.isEmpty()) {
            throw new ToolException("attribute type is required");
        }
        type = type.trim();
        // Parse: BaseType[(args)] — args зависят от base
        int paren = type.indexOf('(');
        if ((paren >= 0 && !type.endsWith(")")) || (paren < 0 && type.indexOf(')') >= 0)) {
            throw new ToolException("Некорректные параметры типа: " + type);
        }
        String base = (paren < 0 ? type : type.substring(0, paren)).trim();
        String args = paren < 0 ? "" : type.substring(paren + 1, type.lastIndexOf(')')).trim();

        if (paren >= 0 && !List.of("String", "Number", "Date").contains(base)) {
            throw new ToolException("Тип не принимает параметры: " + type);
        }
        switch (base) {
            case "String": {
                appendText(doc, vt, "types", "String");
                Element q = doc.createElement("stringQualifiers");
                if (!args.isEmpty()) {
                    appendText(doc, q, "length", String.valueOf(unsignedQualifier(args)));
                }
                vt.appendChild(q);
                break;
            }
            case "Number": {
                appendText(doc, vt, "types", "Number");
                Element q = doc.createElement("numberQualifiers");
                if (!args.isEmpty()) {
                    String[] parts = args.split(",", -1);
                    if (parts.length > 2) throw new ToolException("У Number ожидаются точность и масштаб");
                    int precision = unsignedQualifier(parts[0]);
                    appendText(doc, q, "precision", String.valueOf(precision));
                    if (parts.length > 1) {
                        int scale = unsignedQualifier(parts[1]);
                        if (scale > precision) throw new ToolException("Масштаб превышает точность Number");
                        appendText(doc, q, "scale", String.valueOf(scale));
                    }
                }
                vt.appendChild(q);
                break;
            }
            case "Date": {
                appendText(doc, vt, "types", "Date");
                Element q = doc.createElement("dateQualifiers");
                if (!args.isEmpty()) {
                    if (!List.of("Date", "Time", "DateTime").contains(args)) {
                        throw new ToolException("Некорректная часть даты: " + args);
                    }
                    appendText(doc, q, "dateFractions", args);
                }
                vt.appendChild(q);
                break;
            }
            case "Boolean":
            case "UUID":
            case "ValueTable":
            case "ValueTree":
            case "ValueList":
            case "FormattedString":
            case "DynamicList":
                appendText(doc, vt, "types", base);
                break;
            default:
                // Reference type: CatalogRef.X, DocumentRef.X, EnumRef.X, etc.
                if (base.contains("Ref.") || base.contains("Object.") || base.startsWith("DefinedType.") && base.length() > "DefinedType.".length()) {
                    appendText(doc, vt, "types", base);
                } else {
                    throw new ToolException("unsupported attribute type '" + type + "': allowed are String, "
                            + "Number, Date, Boolean, UUID and reference types (CatalogRef.X, DocumentRef.X, "
                            + "EnumRef.X, CatalogObject.X, ...); collections such as Array or Structure are not "
                            + "valid form attribute types");
                }
        }
        return vt;
    }

    private static int unsignedQualifier(String value) throws ToolException {
        try {
            int number = Integer.parseInt(value.trim());
            if (number >= 0) return number;
        } catch (NumberFormatException ignored) {
            // Та же диагностика для переполнения и неверного формата.
        }
        throw new ToolException("Ожидается целое неотрицательное значение: " + value);
    }

    // --- DOM helpers ---

    private static void appendText(Document doc, Element parent, String tag, String text) {
        Element e = doc.createElement(tag);
        e.setTextContent(text);
        parent.appendChild(e);
    }

    private static String childText(Element parent, String tag) {
        NodeList n = parent.getElementsByTagName(tag);
        for (int i = 0; i < n.getLength(); i++) {
            Node node = n.item(i);
            if (node.getParentNode() == parent) {
                return node.getTextContent();
            }
        }
        return null;
    }

    private static Node firstChildByName(Element parent, String tag) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && tag.equals(k.getNodeName())) {
                return k;
            }
        }
        return null;
    }

    /**
     * Единственный вход в цикл «чтение, правка, запись». Сначала гейт редактируемости (A12): файл
     * существует, цель резолвится, отказ приходит до чтения и записи. Затем тело под замком файла, иначе
     * параллельные вызовы затирают правки друг друга (A13). Ожидание BM-синхронизации снаружи замка:
     * она не часть цикла, а на большой конфигурации упиралась бы в предел ожидания следующий вызов.
     */
    private <T> T edit(IFile file, Callable<T> body, IFile... companions) throws ToolException {
        if (gate != null) {
            gate.requireEditable(file.getProject(), file);
        }
        var files = new java.util.ArrayList<IFile>(List.of(file));
        files.addAll(List.of(companions));
        T result = FileEditLocks.withLocks(files, body);
        awaitModel(file);
        return result;
    }

    /** Подтверждаем запись по имени и типу объекта после уже выполненного ожидания BM. */
    public void reportModelState(IProject project, String fqn, String type, String name, Map<String, Object> result) {
        try {
            boolean present = FormReader.readModel(bmModelManager, project, fqn, form -> contains(form, type, name));
            result.put("modelSynced", present);
            if (!present) result.put("modelReloadRequired", true);
        } catch (ToolException | RuntimeException | LinkageError e) {
            result.put("modelSynced", false);
            result.put("modelCheckError", "Не удалось прочитать модель формы " + fqn);
        }
    }

    private static boolean contains(Form form, String type, String name) {
        if ("FormAttribute".equals(type)) {
            return form.getAttributes().stream().anyMatch(attribute -> name.equals(attribute.getName()));
        }
        if ("FormCommand".equals(type)) {
            return form.getFormCommands().stream().anyMatch(command -> name.equals(command.getName()));
        }
        var children = form.eAllContents();
        while (children.hasNext()) {
            if (children.next() instanceof FormItem item && type.equals(item.eClass().getName())
                    && name.equals(item.getName())) return true;
        }
        return false;
    }

    private void awaitModel(IFile file) {
        // Task #11: BM lazy-loads .form Resource. После write через IFile API
        // Eclipse fires resource-change, но BM-sync асинхронный. Без блокирующего
        // wait следующий get_form / get_form_item читает стейл item-tree
        // (Stage 8c smoke step 10 failure 2026-05-18 показал). Дешёвый sync
        // через waitModelSynchronization.
        BmSyncWaiter.awaitModelOrWarnNoRefresh(bmModelManager, file.getProject());
    }

    private void save(IFile file, Document doc) throws ToolException {
        requireSaved(file);
        XmlFiles.write(file, doc, false);
    }

    private long save(IFile file, Document doc, long stamp) throws ToolException {
        requireSaved(file);
        return writeIfUnchanged(file, true, stamp, XmlFiles.serialize(doc));
    }

    private void requireSaved(IFile file) throws ToolException {
        // Форма открыта в редакторе с несохранёнными правками: запись на диск стёрла бы их, а редактор
        // потом перезаписал бы наши. Проверка прямо перед записью, под замком файла.
        java.util.Optional<ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState> open = openEditors.find(file);
        if (open.isPresent() && open.get().dirty()) {
            throw new ToolException("form file '" + file.getFullPath() + "' is open in an EDT editor with unsaved "
                + "changes; refusing to overwrite them. Save or close the form editor and repeat the call. "
                + "Nothing was written");
        }
    }
}
