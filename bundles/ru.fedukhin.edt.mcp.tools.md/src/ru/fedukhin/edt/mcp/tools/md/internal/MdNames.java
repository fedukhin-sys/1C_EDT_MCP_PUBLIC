package ru.fedukhin.edt.mcp.tools.md.internal;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;

/**
 * Правила имён объектов метаданных (T97, A35): имя это идентификатор 1С, и в одной области имён
 * объекта оно не повторяется без учёта регистра. Класс статический, в Guice не биндится.
 *
 * <p><b>Идентификатор.</b> Первый символ буква или {@code _}, дальше буквы, цифры, {@code _}; кириллица
 * допустима, точка и пробел нет. Правило сверяется с {@code com._1c.g5.v8.dt.common.StringUtils.isValidName}
 * (рефлексией: на ветке без этого класса или метода действует собственная реализация, она повторяет
 * платформенную: {@code Character.isAlphabetic} / {@code isDigit} по кодовым точкам).
 *
 * <p><b>Область имён объекта.</b> Реквизиты, измерения, ресурсы, табличные части и стандартные реквизиты
 * ({@code Код}, {@code Наименование}, {@code Ссылка}, {@code Период}...) делят одну область. Формы, команды
 * и макеты живут в своих областях и сюда не входят.
 */
public final class MdNames {

    private static final String PLATFORM_CLASS = "com._1c.g5.v8.dt.common.StringUtils";

    /** Теги дочерних элементов {@code .mdo}, имена которых делят одну область. */
    private static final Set<String> NAMESPACE_TAGS =
        Set.of("attributes", "dimensions", "resources", "tabularSections");

    /** Почему платформенной проверки нет (диагностика, пустое при наличии). */
    private static volatile String platformUnavailable = "";

    /** Платформенная проверка имени; {@code null}, если на этой ветке её нет. */
    private static final Method PLATFORM = lookupPlatform();

    private MdNames() { }

    private static Method lookupPlatform() {
        try {
            Class<?> utils = Class.forName(PLATFORM_CLASS, true, MdNames.class.getClassLoader());
            return utils.getMethod("isValidName", String.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            platformUnavailable = e.getClass().getSimpleName();
            return null;
        }
    }

    /** Почему используется собственная реализация правила; пусто, если платформенная доступна. */
    public static String platformUnavailableReason() {
        return PLATFORM == null ? platformUnavailable : "";
    }

    /** Имя допустимо как идентификатор 1С. */
    public static boolean isValid(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (PLATFORM != null) {
            try {
                return Boolean.TRUE.equals(PLATFORM.invoke(null, name));
            } catch (InvocationTargetException | IllegalAccessException e) {
                platformUnavailable = e.getClass().getSimpleName();
            }
        }
        return ownIsValid(name);
    }

    static boolean ownIsValid(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        int first = name.codePointAt(0);
        if (!(Character.isAlphabetic(first) || first == '_')) {
            return false;
        }
        for (int i = Character.charCount(first); i < name.length(); ) {
            int cp = name.codePointAt(i);
            if (!(Character.isAlphabetic(cp) || Character.isDigit(cp) || cp == '_')) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Отказ, если имя не идентификатор 1С. */
    public static void requireValid(String name) throws ToolException {
        if (!isValid(name)) {
            throw new ToolException("'" + name + "' is not a valid 1C name: the first character must be a letter or "
                + "'_', the rest letters, digits or '_' (Cyrillic is allowed; no dots, spaces or punctuation). "
                + "Nothing was written");
        }
    }

    /**
     * Имя свободно в области имён объекта (корень {@code .mdo}): нет реквизита, измерения, ресурса, табличной
     * части и стандартного реквизита с таким именем без учёта регистра.
     */
    public static void requireUniqueIn(Document doc, String name) throws ToolException {
        requireUniqueIn(doc.getDocumentElement(), name, true);
    }

    /**
     * То же для произвольной области: корень объекта или табличная часть (колонки); стандартные реквизиты
     * проверяются только в корне ({@code withStandard}).
     */
    public static void requireUniqueIn(Element scope, String name, boolean withStandard) throws ToolException {
        String key = name.toLowerCase(Locale.ROOT);
        for (Node k = scope.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (!(k instanceof Element e) || !NAMESPACE_TAGS.contains(e.getNodeName())) {
                continue;
            }
            String existing = childText(e, "name");
            if (existing != null && existing.trim().toLowerCase(Locale.ROOT).equals(key)) {
                throw new ToolException("name '" + name + "' already exists in this object as " + describe(e.getNodeName())
                    + " '" + existing.trim() + "': attributes, dimensions, resources, tabular sections and standard "
                    + "attributes share one namespace, case-insensitively. Nothing was written");
            }
        }
        if (withStandard) {
            String kind = localName(scope);
            Set<String> always = STANDARD.get(kind);
            if (always != null) {
                for (String s : always) {
                    if (s.toLowerCase(Locale.ROOT).equals(key)) {
                        throw new ToolException("name '" + name + "' is a standard attribute of " + kind + " ('" + s
                            + "'): choose another name. Nothing was written");
                    }
                }
            }
            Set<String> sometimes = CONDITIONAL.get(kind);
            if (sometimes != null) {
                for (String s : sometimes) {
                    if (s.toLowerCase(Locale.ROOT).equals(key)) {
                        ToolWarnings.add("name '" + name + "' matches the standard attribute '" + s + "' of " + kind
                            + ", which exists only with some object settings (hierarchy, owners, periodicity, "
                            + "recorder...); if this object has it, the name clashes");
                    }
                }
            }
        }
    }

    /**
     * Предупреждение (не отказ) о ссылочном типе на объект, которого нет в проекте: объект может быть в основной
     * конфигурации или проекте-зависимости, тогда тип разрешится, но проверить это здесь нечем. Вид объекта
     * неизвестному реестру пропускается.
     */
    public static void warnUnresolvedRefs(org.eclipse.core.resources.IProject project, MdObjectRegistry registry,
                                          List<String> types) {
        if (project == null || registry == null || types == null) {
            return;
        }
        for (String type : types) {
            if (type == null) continue;
            int paren = type.indexOf('(');
            String base = (paren < 0 ? type : type.substring(0, paren)).trim();
            int at = base.indexOf("Ref.");
            if (at <= 0) continue;
            String kindName = base.substring(0, at);
            String objectName = base.substring(at + "Ref.".length());
            MdObjectKind kind = registry.get(kindName);
            if (kind == null || kind.folderName() == null || objectName.isEmpty()) continue;
            String path = "src/" + kind.folderName() + "/" + objectName + "/" + objectName + ".mdo";
            org.eclipse.core.resources.IFile file = project.getFile(path);
            if (file == null || !file.exists()) {
                ToolWarnings.add("type '" + base + "': object " + kindName + "." + objectName + " not found in project '"
                    + project.getName() + "' (" + path + "); the type resolves only if the object comes from the "
                    + "main configuration or a dependency project");
            }
        }
    }

    private static String describe(String tag) {
        return switch (tag) {
            case "attributes" -> "an attribute";
            case "dimensions" -> "a dimension";
            case "resources" -> "a resource";
            default -> "a tabular section";
        };
    }

    private static String localName(Element e) {
        String n = e.getLocalName() != null ? e.getLocalName() : e.getNodeName();
        int c = n.indexOf(':');
        return c >= 0 ? n.substring(c + 1) : n;
    }

    private static String childText(Element parent, String tag) {
        for (Node k = parent.getFirstChild(); k != null; k = k.getNextSibling()) {
            if (k instanceof Element e && tag.equals(e.getNodeName())) {
                return e.getTextContent();
            }
        }
        return null;
    }

    private static final List<String> OBJECT_REF = List.of("Ref", "Ссылка", "DeletionMark", "ПометкаУдаления");
    private static final List<String> RECORDER_BASE = List.of(
        "Period", "Период", "Recorder", "Регистратор", "LineNumber", "НомерСтроки", "Active", "Активность");
    private static final List<String> HIERARCHY = List.of("Parent", "Родитель", "IsFolder", "ЭтоГруппа",
        "Predefined", "Предопределенный");

    /**
     * Безусловные стандартные реквизиты по виду объекта (оба языка): есть всегда, совпадение имени отказ. Вид, которого
     * здесь нет, не проверяется: ложный отказ хуже пропущенного дубля, которого всё равно не пропустит платформа.
     */
    private static final Map<String, Set<String>> STANDARD = Map.of(
        "Catalog", union(OBJECT_REF, List.of("Code", "Код", "Description", "Наименование")),
        "Document", union(OBJECT_REF, List.of("Date", "Дата", "Number", "Номер")),
        "AccumulationRegister", union(RECORDER_BASE, List.of("RecordType", "ВидДвижения")),
        "ChartOfCharacteristicTypes", union(OBJECT_REF, List.of("Code", "Код", "Description", "Наименование",
            "ValueType", "ТипЗначения")),
        "ExchangePlan", union(OBJECT_REF, List.of("Code", "Код", "Description", "Наименование",
            "ThisNode", "ЭтотУзел", "SentNo", "НомерОтправленного", "ReceivedNo", "НомерПринятого")),
        "BusinessProcess", union(OBJECT_REF, List.of("Date", "Дата", "Number", "Номер", "Started", "Стартован",
            "Completed", "Завершен", "HeadTask", "ВедущаяЗадача")),
        "Task", union(OBJECT_REF, List.of("Date", "Дата", "Number", "Номер", "Description", "Наименование",
            "Executed", "Выполнена", "BusinessProcess", "БизнесПроцесс", "RoutePoint", "ТочкаМаршрута")));

    /**
     * Условные стандартные реквизиты: есть только при определённых настройках объекта (иерархия, владельцы, проведение,
     * периодичность и режим записи регистра). Совпадение имени только предупреждение.
     */
    private static final Map<String, Set<String>> CONDITIONAL = Map.of(
        "Catalog", union(HIERARCHY, List.of("Owner", "Владелец")),
        "Document", Set.of("Posted", "Проведен"),
        "InformationRegister", Set.copyOf(RECORDER_BASE),
        "ChartOfCharacteristicTypes", Set.copyOf(HIERARCHY));

    private static Set<String> union(List<String> a, List<String> b) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>(a);
        out.addAll(b);
        return Set.copyOf(out);
    }
}
