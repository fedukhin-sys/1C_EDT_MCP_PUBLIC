package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Set;
import javax.xml.XMLConstants;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Убирает ссылки формы на данные, команды и обработчики, остающиеся в основной конфигурации. */
public final class FormAdoptionStripper {
    private static final Set<String> ROOT_PROPERTIES = Set.of("attributes", "formCommands", "parameters");
    private static final Set<String> REFERENCES = Set.of("dataPath", "handlers", "commandName",
            "cmiFragmentRecord", "footerDataPath", "rowPictureDataPath", "functionalOptions");
    private static final Set<String> REPORT_REFERENCES = Set.of("reportResult", "detailsInformation",
            "currentVariantPresentationField", "userSettingsGroup");

    private FormAdoptionStripper() {}

    public static void strip(Document form) {
        strip(form.getDocumentElement(), true);
    }

    private static void strip(Element parent, boolean root) {
        String type = parent.getAttributeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type");
        boolean report = "ReportFormExtInfo".equals(type.substring(type.lastIndexOf(':') + 1));
        if (report) REPORT_REFERENCES.forEach(parent::removeAttribute);
        parent.removeAttribute("functionalOptions");
        for (Node child = parent.getLastChild(); child != null;) {
            Node previous = child.getPreviousSibling();
            if (child instanceof Element element) {
                String name = element.getLocalName() != null ? element.getLocalName() : element.getTagName();
                if (REFERENCES.contains(name) || root && ROOT_PROPERTIES.contains(name)
                        || report && REPORT_REFERENCES.contains(name)) {
                    parent.removeChild(child);
                } else {
                    strip(element, false);
                }
            }
            child = previous;
        }
    }
}
