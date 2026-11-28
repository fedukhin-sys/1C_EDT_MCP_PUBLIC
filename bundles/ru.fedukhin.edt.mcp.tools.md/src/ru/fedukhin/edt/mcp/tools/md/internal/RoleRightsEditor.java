package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Обновляет только запрошенные права объекта, сохраняя ограничения и остальные записи роли. */
public final class RoleRightsEditor {
    public record Change(boolean changed, int rights, int conditions) { }

    private RoleRightsEditor() { }

    public static Change apply(Document doc, String object, Set<String> allowed, Map<?, ?> rights,
                               Object conditions, Boolean setForNewObjects) throws ToolException {
        int dot = object.indexOf('.');
        if (dot <= 0 || dot == object.length() - 1) throw new ToolException("Требуется FQN объекта");
        if (rights.isEmpty()) throw new ToolException("Укажите хотя бы одно право");
        var values = new LinkedHashMap<String, Boolean>();
        var grants = new ArrayList<String>();
        for (var entry : rights.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !allowed.contains(key)) {
                throw new ToolException("Право " + entry.getKey() + " недоступно для " + object);
            }
            if (!(entry.getValue() instanceof Boolean value)) throw new ToolException("Право " + key + " требует true или false");
            values.put(key, value);
            if (value) grants.add(key);
        }
        var restrictions = RoleRights.parseConditions(object, Set.of("Read", "Insert", "Update", "Delete"), grants, conditions);
        Element root = doc.getDocumentElement();
        if (!"Rights".equals(root.getLocalName()) || !RoleRights.NAMESPACE.equals(root.getNamespaceURI())) {
            throw new ToolException("Ожидается корень Rights файла роли");
        }
        Element flag = single(root, "setForNewObjects");
        if (setForNewObjects != null && flag == null) throw new ToolException("В файле прав отсутствует setForNewObjects");
        Element old = named(root, "object", object);
        Element target = old == null ? element(root, "object") : (Element) old.cloneNode(true);
        if (old == null) put(target, "name", object);
        for (var entry : values.entrySet()) {
            String key = entry.getKey();
            Element right = named(target, "right", key);
            if (right == null) {
                right = element(target, "right");
                put(right, "name", key);
                target.appendChild(right);
            }
            put(right, "value", entry.getValue().toString());
            if (restrictions.containsKey(key)) {
                Element restriction = single(right, "restrictionByCondition");
                if (restriction == null) {
                    restriction = element(right, "restrictionByCondition");
                    right.appendChild(restriction);
                }
                put(restriction, "condition", restrictions.get(key));
            }
        }

        // Запрошенные изменения готовы в отдельном узле. До этой точки исходный документ цел.
        boolean objectChanged = old == null || !old.isEqualNode(target);
        if (old == null) root.appendChild(target);
        else if (objectChanged) root.replaceChild(target, old);
        boolean flagChanged = setForNewObjects != null && !setForNewObjects.toString().equals(flag.getTextContent());
        if (flagChanged) flag.setTextContent(setForNewObjects.toString());
        return new Change(objectChanged || flagChanged, values.size(), restrictions.size());
    }

    private static List<Element> children(Element parent, String tag) {
        var result = new ArrayList<Element>();
        for (var n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && tag.equals(e.getLocalName()) && RoleRights.NAMESPACE.equals(e.getNamespaceURI())) {
                result.add(e);
            }
        }
        return result;
    }

    private static Element single(Element parent, String tag) throws ToolException {
        var nodes = children(parent, tag);
        if (nodes.size() > 1) throw new ToolException("Неоднозначная запись " + tag + " в файле прав");
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    private static Element named(Element parent, String tag, String name) throws ToolException {
        Element match = null;
        for (var child : children(parent, tag)) {
            var id = single(child, "name");
            if (id == null) throw new ToolException("В файле прав отсутствует имя элемента " + tag);
            if (name.equalsIgnoreCase(id.getTextContent())) {
                if (match != null) throw new ToolException("Повторяющееся имя в файле прав: " + name);
                match = child;
            }
        }
        return match;
    }

    private static Element element(Element parent, String tag) {
        String prefix = parent.getPrefix();
        return parent.getOwnerDocument().createElementNS(RoleRights.NAMESPACE, prefix == null ? tag : prefix + ":" + tag);
    }

    private static void put(Element parent, String tag, String text) throws ToolException {
        Element value = single(parent, tag);
        if (value == null) {
            value = element(parent, tag);
            parent.appendChild(value);
        }
        if (!text.equals(value.getTextContent())) value.setTextContent(text);
    }
}
