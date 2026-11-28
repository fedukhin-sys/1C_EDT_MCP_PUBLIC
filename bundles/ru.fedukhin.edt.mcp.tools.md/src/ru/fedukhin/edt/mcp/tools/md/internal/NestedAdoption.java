package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.xml.XMLConstants;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Вложенные объекты метаданных находятся внутри .mdo владельца. */
public final class NestedAdoption {
    private NestedAdoption() {}

    public static List<Element> sources(Element root, String[] path) throws ToolException {
        boolean simple = path.length == 4 && ("Attribute".equals(path[2]) || "TabularSection".equals(path[2])
                || "Enum".equals(path[0]) && "EnumValue".equals(path[2]));
        boolean column = path.length == 6 && "TabularSection".equals(path[2]) && "Attribute".equals(path[4]);
        if (!simple && !column) throw new ToolException("Неизвестный селектор: " + String.join(".", path));
        var chain = new ArrayList<Element>();
        for (int i = 2; i < path.length; i += 2) {
            String tag = switch (path[i]) {
                case "EnumValue" -> "enumValues";
                case "TabularSection" -> "tabularSections";
                default -> "attributes";
            };
            root = named(root, tag, path[i + 1]);
            if (root == null || root.getAttribute("uuid").isBlank()) {
                throw new ToolException("В основе отсутствует " + String.join(".", path));
            }
            chain.add(root);
        }
        return chain;
    }

    public record Result(String uuid, boolean changed) {}

    public static Result apply(Element target, List<Element> sources) throws ToolException {
        boolean changed = false;
        Document doc = target.getOwnerDocument();
        for (Element source : sources) {
            String name = child(source, "name").getTextContent();
            String tag = source.getTagName();
            Element next = named(target, tag, name);
            if (next == null) {
                if (!"enumValues".equals(tag)) {
                    MdNames.requireUniqueIn(target, name, target == doc.getDocumentElement());
                }
                next = append(target, tag);
                next.setAttribute("uuid", UUID.randomUUID().toString());
                next.setAttribute("extendedConfigurationObject", source.getAttribute("uuid"));
                Element produced = child(source, "producedTypes");
                if (produced != null) {
                    Element types = (Element) doc.importNode(produced, true);
                    for (Node n = types.getFirstChild(); n != null; n = n.getNextSibling()) {
                        if (n instanceof Element type) {
                            for (String id : List.of("typeId", "valueTypeId")) {
                                if (type.hasAttribute(id)) type.setAttribute(id, UUID.randomUUID().toString());
                            }
                        }
                    }
                    next.appendChild(types);
                }
                append(next, "name").setTextContent(name);
                append(next, "objectBelonging").setTextContent("Adopted");
                Element ext = append(next, "extension");
                String mdType = "attributes".equals(tag) ? "BasicFeatureExtension" : "MdObjectExtension";
                ext.setAttributeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "xsi:type", "mdclassExtension:" + mdType);
                append(ext, "extendedConfigurationObject").setTextContent("Checked");
                if ("attributes".equals(tag)) copyType(source, ext);
                changed = true;
            } else {
                requireSameSource(next, source);
            }
            target = next;
        }
        return new Result(target.getAttribute("uuid"), changed);
    }

    public static void requireSameSource(Element target, Element source) throws ToolException {
        if (!sameSource(target, source)) {
            throw new ToolException("Одноимённый объект расширения не соответствует объекту основы: " + child(source, "name").getTextContent());
        }
    }

    public static boolean sameSource(Element target, Element source) {
        if (target == null || source == null || source.getAttribute("uuid").isBlank()) return false;
        Element belonging = child(target, "objectBelonging");
        return belonging != null && "Adopted".equals(belonging.getTextContent())
                && source.getAttribute("uuid").equals(target.getAttribute("extendedConfigurationObject"));
    }

    private static void copyType(Element source, Element ext) throws ToolException {
        Element type = child(source, "type");
        if (type == null) throw new ToolException("У реквизита основы отсутствует описание типа");
        Element checked = append(ext, "typeExtension");
        for (Node n = type.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element part)) continue;
            if ("types".equals(part.getTagName())) {
                Element entry = append(checked, "types");
                append(entry, "state").setTextContent("Checked");
                append(entry, "type").setTextContent(part.getTextContent());
            } else {
                checked.appendChild(ext.getOwnerDocument().importNode(part, true));
            }
        }
    }

    private static Element named(Element parent, String tag, String name) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && tag.equals(e.getTagName())) {
                Element key = child(e, "name");
                if (key != null && name.equalsIgnoreCase(key.getTextContent())) return e;
            }
        }
        return null;
    }

    private static Element child(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && tag.equals(e.getTagName())) return e;
        }
        return null;
    }

    private static Element append(Element parent, String tag) {
        Element e = parent.getOwnerDocument().createElement(tag);
        parent.appendChild(e);
        return e;
    }
}
