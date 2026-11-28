package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Чтение и запись файлов EDT с исходным переводом строк. */
public final class XmlFiles {
    private static final String EOL = XmlFiles.class.getName() + ".eol";
    private XmlFiles() { }

    public static Document read(IFile file) throws ToolException {
        try (var in = file.getContents()) {
            byte[] bytes = in.readAllBytes();
            var doc = parse(bytes);
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] == '\n') {
                    doc.setUserData(EOL, i > 0 && bytes[i - 1] == '\r' ? "\r\n" : "\n", null);
                    break;
                }
            }
            return doc;
        } catch (IOException | CoreException | ParserConfigurationException | SAXException e) {
            throw new ToolException("ошибка чтения " + file.getFullPath() + ": " + e.getMessage(), e);
        }
    }

    static Document read(java.nio.file.Path file) throws ToolException {
        try {
            return parse(java.nio.file.Files.readAllBytes(file));
        } catch (IOException | ParserConfigurationException | SAXException e) {
            throw new ToolException("Ошибка чтения " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    /** Читает переданный поток с теми же ограничениями XML, что и файлы проекта. */
    public static Document read(java.io.InputStream input) throws IOException {
        try {
            return parse(input.readAllBytes());
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Некорректный XML формы: " + e.getMessage(), e);
        }
    }

    /** Чтение уже декодированного текста EDT с сохранением кодировки буфера редактора. */
    public static Document read(java.io.Reader source) throws IOException {
        try {
            return parser().parse(new org.xml.sax.InputSource(source));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Некорректный XML проекта: " + e.getMessage(), e);
        }
    }

    private static Document parse(byte[] bytes) throws IOException, ParserConfigurationException, SAXException {
        return parser().parse(new ByteArrayInputStream(bytes));
    }

    private static javax.xml.parsers.DocumentBuilder parser() throws ParserConfigurationException {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder();
    }

    static void copyEol(Document source, Document target) {
        target.setUserData(EOL, source.getUserData(EOL), null);
    }

    public static byte[] serialize(Document doc) throws ToolException {
        stripWhitespace(doc.getDocumentElement());
        doc.setXmlStandalone(true);
        try {
            var transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
            var out = new StringWriter();
            transformer.transform(new DOMSource(doc), new StreamResult(out));
            String eol = doc.getUserData(EOL) instanceof String value ? value : "\r\n";
            String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + "\n" + out;
            return xml.replace("\r\n", "\n").replace("\n", eol).getBytes(StandardCharsets.UTF_8);
        } catch (TransformerException e) {
            throw new ToolException("ошибка сериализации XML: " + e.getMessage(), e);
        }
    }

    public static void write(IFile file, Document doc, boolean create) throws ToolException {
        var data = new ByteArrayInputStream(serialize(doc));
        try {
            if (create) file.create(data, false, new NullProgressMonitor());
            else file.setContents(data, true, true, new NullProgressMonitor());
        } catch (CoreException e) {
            throw new ToolException("ошибка записи " + file.getFullPath() + ": " + e.getMessage(), e);
        }
    }

    /** Сравнивает два разобранных документа, исключая отступы и декларацию XML. */
    public static boolean sameContent(Document left, Document right) {
        stripWhitespace(left.getDocumentElement());
        stripWhitespace(right.getDocumentElement());
        return left.getDocumentElement().isEqualNode(right.getDocumentElement());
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
}
