package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import javax.xml.XMLConstants;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Ссылки, которые остаются в канонической копии заимствованной формы. */
public final class FormReferenceCollector {
    private FormReferenceCollector() {}

    public record FormRefs(List<String> pictures, List<String> styles, List<String> enumValues) {
        public List<String> dependencies(Predicate<String> baseHasStyle) {
            Set<String> objects = new LinkedHashSet<>();
            for (String picture : pictures) objects.add("CommonPicture." + picture);
            for (String style : styles) {
                if (baseHasStyle.test(style)) objects.add("StyleItem." + style);
            }
            objects.addAll(enumValues);
            return List.copyOf(objects);
        }
    }

    public static FormRefs collect(Document form) {
        Set<String> pictures = new LinkedHashSet<>();
        Set<String> styles = new LinkedHashSet<>();
        Set<String> enumValues = new LinkedHashSet<>();
        var elements = form.getElementsByTagName("*");
        for (int i = 0; i < elements.getLength(); i++) {
            Element e = (Element) elements.item(i);
            Node text = e.getFirstChild();
            if (text == null || text.getNextSibling() != null || !(text instanceof org.w3c.dom.Text)) continue;
            String value = text.getNodeValue().trim();
            String tag = e.getLocalName() == null ? e.getTagName() : e.getLocalName();
            switch (tag) {
                case "picture" -> addName(value, "CommonPicture.", pictures);
                case "color", "font" -> addName(value, "Style.", styles);
                case "value" -> {
                    if (!value.startsWith("Enum.") || !(e.getParentNode() instanceof Element parent)) continue;
                    String type = parent.getAttributeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type");
                    if (!"ReferenceValue".equals(type.substring(type.lastIndexOf(':') + 1))) continue;
                    String[] parts = value.split("\\.", -1);
                    if (parts.length == 3 && "EmptyRef".equals(parts[2]) && MdNames.isValid(parts[1])) {
                        enumValues.add("Enum." + parts[1]);
                    }
                    if (parts.length == 4 && "EnumValue".equals(parts[2])
                            && MdNames.isValid(parts[1]) && MdNames.isValid(parts[3])) enumValues.add(value);
                }
                default -> { }
            }
        }
        return new FormRefs(List.copyOf(pictures), List.copyOf(styles), List.copyOf(enumValues));
    }

    private static void addName(String value, String prefix, Set<String> names) {
        if (value.startsWith(prefix)) {
            String name = value.substring(prefix.length());
            if (MdNames.isValid(name)) names.add(name);
        }
    }
}
