package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Файл прав роли {@code Rights.rights}: разбор запроса, XML и подсчёт применённого (T79, закрывает A14).
 *
 * <p>Роль без файла прав, по заявлению аналогов, ломает инкрементальную загрузку конфигурации (на 8.3.27 это не
 * воспроизвелось), поэтому {@code create_md_object}
 * kind=Role кладёт файл рядом с {@code .mdo}. Минимум: корень {@code Rights} с тремя флагами
 * {@code false}. Права, которые попросил клиент, разрешаются <b>целиком до первой записи</b>
 * ({@link #parse}): иначе запись по частям оставила бы право выданным без RLS, то есть молча расширила
 * бы доступ (T55). Неизвестный вид объекта, неизвестное для него право, условие у права без RLS, пустое
 * условие, объект, которого нет в проекте, — отказ без записи.
 *
 * <p>Плагин не подставляет правил RLS и не меняет параметры безопасности сам: условие попадает в файл
 * только то, что передал клиент. Виды объектов вне таблицы {@link #RIGHTS} отклоняются: набор прав вида не
 * подтверждён образцом, угадывать нечего (право классу без прав заявлено как причина зависания обновления).
 *
 * <p>Utility-класс, в Guice не биндится.
 */
public final class RoleRights {

    /** Пространство имён файла прав. */
    public static final String NAMESPACE = "http://v8.1c.ru/8.2/roles";

    /** Имя файла рядом с {@code .mdo} роли. */
    public static final String FILE_NAME = "Rights.rights";

    /** Права с интерактивными действиями над ссылочным объектом (справочник, план обмена). */
    private static final List<String> REF_COMMON = List.of("Read", "Insert", "Update", "Delete", "View",
        "InteractiveInsert", "Edit", "InteractiveSetDeletionMark", "InteractiveClearDeletionMark",
        "InteractiveDelete", "InteractiveDeleteMarked", "InputByString");

    private static final List<String> CATALOG = concat(REF_COMMON, "InteractiveDeletePredefinedData",
        "InteractiveSetDeletionMarkPredefinedData", "InteractiveClearDeletionMarkPredefinedData",
        "InteractiveDeleteMarkedPredefinedData");

    private static final List<String> DOCUMENT = concat(REF_COMMON, "Posting", "UndoPosting", "InteractivePosting",
        "InteractivePostingRegular", "InteractiveUndoPosting", "InteractiveChangeOfPosted");

    private static final List<String> REGISTER = List.of("Read", "Update", "View", "Edit", "TotalsControl");

    /** Права по виду объекта; порядок записей не значим. */
    private static final Map<String, List<String>> RIGHTS = new LinkedHashMap<>();

    /** Права, к которым можно привязать условие RLS ({@code restrictionByCondition}), по виду объекта. */
    private static final Map<String, Set<String>> RLS = new LinkedHashMap<>();

    static {
        RIGHTS.put("Catalog", CATALOG);
        RIGHTS.put("Document", DOCUMENT);
        RIGHTS.put("ExchangePlan", REF_COMMON);
        RIGHTS.put("InformationRegister", REGISTER);
        RIGHTS.put("AccumulationRegister", REGISTER);
        RIGHTS.put("Constant", List.of("Read", "Update", "View", "Edit"));
        RIGHTS.put("DataProcessor", List.of("Use", "View"));
        RIGHTS.put("Report", List.of("Use", "View"));
        RIGHTS.put("Subsystem", List.of("View"));
        Set<String> refRls = Set.of("Read", "Insert", "Update", "Delete");
        RLS.put("Catalog", refRls);
        RLS.put("Document", refRls);
        RLS.put("ExchangePlan", refRls);
        RLS.put("InformationRegister", Set.of("Read", "Update"));
        RLS.put("AccumulationRegister", Set.of("Read", "Update"));
    }

    private RoleRights() { }

    private static List<String> concat(List<String> base, String... more) {
        List<String> all = new ArrayList<>(base);
        all.addAll(List.of(more));
        return List.copyOf(all);
    }

    /**
     * Права на один объект.
     *
     * @param object FQN верхнего объекта {@code Вид.Имя}
     * @param rights выданные права, порядок запроса
     * @param conditions условия RLS по имени права; только то, что передал клиент
     */
    public record Grant(String object, List<String> rights, Map<String, String> conditions) { }

    /**
     * Что оказалось в файле прав на диске.
     *
     * @param objects число объектов {@code <object>}
     * @param rights число выданных прав {@code <right>}
     * @param conditions число условий RLS
     */
    public record Counts(int objects, int rights, int conditions) {
        /** Для ответа инструмента. */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("objects", objects);
            m.put("rights", rights);
            m.put("conditions", conditions);
            return m;
        }
    }

    /** Относительный путь файла прав роли от корня проекта. */
    public static String relativePath(String folder, String roleName) {
        return "src/" + folder + "/" + roleName + "/" + FILE_NAME;
    }

    /**
     * Разбирает и полностью проверяет набор прав. Ничего не пишет: вызывать до первой записи.
     *
     * @param arg значение аргумента {@code rights}: список {@code {object, rights[], conditions{}}}
     * @param objectExists есть ли объект {@code Вид.Имя} в проекте
     * @throws ToolException первое же нарушение: неизвестное право, условие, вид или объект
     */
    public static List<Grant> parse(Object arg, Predicate<String> objectExists) throws ToolException {
        if (!(arg instanceof List<?> items) || items.isEmpty()) {
            throw new ToolException("'rights' должен быть непустым списком {object, rights[], conditions{}}");
        }
        List<Grant> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object item : items) {
            Grant grant = parseOne(item, objectExists);
            if (!seen.add(grant.object())) {
                throw new ToolException("в 'rights' объект '" + grant.object() + "' указан дважды: объедините права в одну запись");
            }
            out.add(grant);
        }
        return out;
    }

    private static Grant parseOne(Object item, Predicate<String> objectExists) throws ToolException {
        if (!(item instanceof Map<?, ?> map)) {
            throw new ToolException("элемент 'rights' должен быть объектом {object, rights[], conditions{}}");
        }
        for (Object key : map.keySet()) {
            if (!"object".equals(key) && !"rights".equals(key) && !"conditions".equals(key)) {
                throw new ToolException("в элементе 'rights' неизвестное поле '" + key
                    + "' (допустимы object, rights, conditions)");
            }
        }
        if (!(map.get("object") instanceof String object) || object.isBlank()) {
            throw new ToolException("в элементе 'rights' нужен 'object' вида Вид.Имя, например Catalog.Товары");
        }
        int dot = object.indexOf('.');
        if (dot <= 0 || dot == object.length() - 1 || object.indexOf('.', dot + 1) >= 0) {
            throw new ToolException("'" + object + "': ожидается Вид.Имя верхнего объекта, например Catalog.Товары");
        }
        String kind = object.substring(0, dot);
        List<String> known = RIGHTS.get(kind);
        if (known == null) {
            String why = "Enum".equals(kind)
                ? "набор прав перечисления не подтверждён образцом EDT (View и InputByString заявлены без проверки), "
                    + "добавьте такие права в Rights.rights вручную"
                : "вид не поддержан инструментом";
            throw new ToolException("'" + object + "': права для вида " + kind + " через create_md_object не выдаются ("
                + why + "; поддержаны " + RIGHTS.keySet() + "). Роль не создана");
        }
        if (!(map.get("rights") instanceof List<?> names) || names.isEmpty()) {
            throw new ToolException("'" + object + "': 'rights' должен быть непустым списком имён прав");
        }
        List<String> rights = new ArrayList<>();
        for (Object n : names) {
            if (!(n instanceof String right) || right.isBlank()) {
                throw new ToolException("'" + object + "': имя права должно быть непустой строкой");
            }
            if (!known.contains(right)) {
                throw new ToolException("'" + object + "': право '" + right + "' неизвестно для вида " + kind
                    + ". Допустимы " + known + ". Роль не создана, ни одно право не выдано");
            }
            if (rights.contains(right)) {
                throw new ToolException("'" + object + "': право '" + right + "' указано дважды");
            }
            rights.add(right);
        }
        Map<String, String> conditions = parseConditions(object, kind, rights, map.get("conditions"));
        if (!objectExists.test(object)) {
            throw new ToolException("объекта '" + object + "' нет в проекте: право на несуществующий объект "
                + "ломает загрузку (в расширении объект сначала заимствуется). Роль не создана");
        }
        return new Grant(object, List.copyOf(rights), conditions);
    }

    static Map<String, String> parseConditions(String object, String kind, List<String> rights, Object arg)
            throws ToolException {
        return parseConditions(object, RLS.getOrDefault(kind, Set.of()), rights, arg);
    }

    static Map<String, String> parseConditions(String object, Set<String> rlsRights, List<String> rights, Object arg)
            throws ToolException {
        Map<String, String> out = new LinkedHashMap<>();
        if (arg == null) {
            return out;
        }
        if (!(arg instanceof Map<?, ?> map)) {
            throw new ToolException("'" + object + "': 'conditions' должен быть объектом {право: текст условия}");
        }
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String right = String.valueOf(e.getKey());
            if (!rights.contains(right)) {
                throw new ToolException("'" + object + "': условие задано для права '" + right
                    + "', которое не выдаётся в этой записи. Роль не создана");
            }
            if (!rlsRights.contains(right)) {
                throw new ToolException("'" + object + "': у права '" + right + "' нет ограничения по условию (RLS); "
                    + "условие допустимо для " + rlsRights + ". Роль не создана");
            }
            if (!(e.getValue() instanceof String text) || text.isBlank()) {
                throw new ToolException("'" + object + "': условие права '" + right + "' должно быть непустым текстом; "
                    + "RLS молча не подставляется. Роль не создана");
            }
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if ((c < 0x20 && c != '\t' && c != '\n' && c != '\r') || c == 0xFFFE || c == 0xFFFF) {
                    throw new ToolException("'" + object + "': в условии права '" + right + "' недопустимый символ (код "
                        + (int) c + ", позиция " + i + "): такой символ нельзя записать в XML. Роль не создана");
                }
            }
            out.put(right, text);
        }
        return out;
    }

    /** Файл прав без выданных прав: три флага {@code false}. */
    public static String minimalXml() {
        return toXml(List.of());
    }

    /** XML файла прав: три флага {@code false} и выданные права; текст экранируется. */
    public static String toXml(List<Grant> grants) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<Rights xmlns=\"").append(NAMESPACE)
            .append("\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:type=\"Rights\">\n");
        sb.append("  <setForNewObjects>false</setForNewObjects>\n");
        sb.append("  <setForAttributesByDefault>false</setForAttributesByDefault>\n");
        sb.append("  <independentRightsOfChildObjects>false</independentRightsOfChildObjects>\n");
        for (Grant grant : grants) {
            sb.append("  <object>\n");
            sb.append("    <name>").append(escape(grant.object())).append("</name>\n");
            for (String right : grant.rights()) {
                sb.append("    <right>\n");
                sb.append("      <name>").append(escape(right)).append("</name>\n");
                sb.append("      <value>true</value>\n");
                String condition = grant.conditions().get(right);
                if (condition != null) {
                    sb.append("      <restrictionByCondition>\n");
                    sb.append("        <condition>").append(escape(condition)).append("</condition>\n");
                    sb.append("      </restrictionByCondition>\n");
                }
                sb.append("    </right>\n");
            }
            sb.append("  </object>\n");
        }
        sb.append("</Rights>\n");
        return sb.toString();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Считает то, что реально лежит в файле прав; нечитаемый XML — {@link ToolException}. */
    public static Counts count(byte[] xml) throws ToolException {
        try {
            Document doc = XmlFiles.read(new ByteArrayInputStream(xml));
            Element root = doc.getDocumentElement();
            if (root == null || !"Rights".equals(root.getLocalName())) {
                throw new ToolException("файл прав не содержит корня Rights");
            }
            NodeList objects = doc.getElementsByTagNameNS(NAMESPACE, "object");
            NodeList rights = doc.getElementsByTagNameNS(NAMESPACE, "right");
            NodeList conditions = doc.getElementsByTagNameNS(NAMESPACE, "restrictionByCondition");
            return new Counts(objects.getLength(), rights.getLength(), conditions.getLength());
        } catch (ToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolException("файл прав не разобрать: " + e.getMessage());
        }
    }

    /** Ожидаемое число применённого для набора (для сверки с файлом). */
    public static Counts expected(List<Grant> grants) {
        int rights = 0;
        int conditions = 0;
        for (Grant g : grants) {
            rights += g.rights().size();
            conditions += g.conditions().size();
        }
        return new Counts(grants.size(), rights, conditions);
    }

    /** Байты UTF-8 без BOM. */
    public static byte[] bytes(String xml) {
        return xml.getBytes(StandardCharsets.UTF_8);
    }
}
