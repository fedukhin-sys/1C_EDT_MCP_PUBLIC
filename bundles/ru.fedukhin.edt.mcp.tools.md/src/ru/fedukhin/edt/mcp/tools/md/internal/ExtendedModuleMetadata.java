package ru.fedukhin.edt.mcp.tools.md.internal;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Признак расширения модуля хранится в .mdo его заимствованного владельца. */
public record ExtendedModuleMetadata(IFile file, String property) {
    public static ExtendedModuleMetadata forPath(IProject project, String modulePath) {
        String[] parts = modulePath.replace('\\', '/').split("/", -1);
        if (parts.length != 4 || !"src".equals(parts[0]) || !MdNames.isValid(parts[2])) return null;
        String property = switch (parts[3]) {
            case "Module.bsl" -> "CommonForms".equals(parts[1]) ? null : "module";
            case "ObjectModule.bsl" -> "objectModule";
            case "ManagerModule.bsl" -> "managerModule";
            case "RecordSetModule.bsl" -> "recordSetModule";
            case "ValueManagerModule.bsl" -> "valueManagerModule";
            default -> null;
        };
        if (property == null) return null;
        IFile owner = project.getFile(String.join("/", parts[0], parts[1], parts[2], parts[2] + ".mdo"));
        return owner != null && owner.exists() ? new ExtendedModuleMetadata(owner, property) : null;
    }

    public static boolean mark(Document doc, String property) throws ToolException {
        Element root = doc.getDocumentElement();
        Element belonging = direct(root, "objectBelonging");
        if (belonging == null || !"Adopted".equals(belonging.getTextContent())) return false;
        Element ext = direct(root, "extension");
        if (ext == null) throw new ToolException("В заимствованном .mdo отсутствует описание расширения");
        String modelType = ext.getAttributeNS(javax.xml.XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type");
        String local = modelType.substring(modelType.indexOf(':') + 1);
        var schema = org.eclipse.emf.ecore.EPackage.Registry.INSTANCE.getEPackage("http://g5.1c.ru/v8/dt/metadata/mdclass/extension");
        if (schema == null || !(schema.getEClassifier(local) instanceof org.eclipse.emf.ecore.EClass type)
                || type.getEStructuralFeature(property) == null) {
            throw new ToolException("Модуль " + property + " не поддерживается типом расширения " + local);
        }
        Element flag = direct(ext, property);
        if (flag == null) {
            flag = doc.createElement(property);
            Element base = direct(ext, "extendedConfigurationObject");
            ext.insertBefore(flag, base == null ? null : base.getNextSibling());
        } else if ("Extended".equals(flag.getTextContent())) {
            return false;
        }
        flag.setTextContent("Extended");
        return true;
    }

    private static Element direct(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && tag.equals(e.getTagName())) return e;
        }
        return null;
    }
}
