package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Состав одного внешнего объекта до экспорта и после распаковки платформой. */
public record ExternalObjectComposition(Map<String, Form> forms, Map<String, Set<String>> templates, boolean objectModule) {
    public record Form(boolean ordinary, boolean module) {
        Map<String, Object> describe(String name) {
            return ordinary ? Map.of("name", name, "type", "ordinary", "moduleStorage", "embedded")
                            : Map.of("name", name, "type", "managed", "hasModule", module);
        }
    }

    public static ExternalObjectComposition source(IProject project, String dir, IFile mdo, boolean verify) throws ToolException {
        Element owner = XmlFiles.read(mdo).getDocumentElement();
        var declared = names(owner, "forms", true);
        var forms = new TreeMap<String, Form>();
        IFolder directory = project.getFolder(dir + "/Forms");
        try {
            if (directory.exists()) {
                for (var member : directory.members()) {
                    if (!(member instanceof IFolder form)) continue;
                    boolean managed = form.getFile("Form.form").exists();
                    boolean ordinary = form.getFile("Form.oform").exists();
                    if (!managed && !ordinary) continue;
                    if (managed && ordinary) throw new ToolException("Два ресурса одной формы: " + form.getName());
                    forms.put(form.getName(), new Form(ordinary, verify && managed && hasCode(form.getFile("Module.bsl"))));
                }
            }
            requireSame("формы .mdo и каталога Forms", declared, forms.keySet());
            var templates = new TreeMap<String, Set<String>>();
            if (verify) {
                for (String name : names(owner, "templates", true)) {
                    var folder = project.getFolder(dir + "/Templates/" + name);
                    templates.put(name, expectedPayload(folder));
                }
            }
            return new ExternalObjectComposition(forms, templates, verify && hasCode(project.getFile(dir + "/ObjectModule.bsl")));
        } catch (CoreException | IOException e) {
            throw new ToolException("Ошибка чтения исходников " + dir + ": " + e.getMessage(), e);
        }
    }

    static ExternalObjectComposition unpacked(Path rootXml, String kind) throws ToolException {
        Element document = XmlFiles.read(rootXml).getDocumentElement();
        Element owner = child(document, kind);
        if (owner == null) throw new ToolException("Нет описания " + kind + " в распакованном файле");
        Element children = child(owner, "ChildObjects");
        String name = rootXml.getFileName().toString();
        Path dir = rootXml.resolveSibling(name.substring(0, name.length() - ".xml".length()));
        var forms = new TreeMap<String, Form>();
        for (String form : names(children, "Form", false)) {
            Path ext = dir.resolve("Forms").resolve(form).resolve("Ext");
            boolean managed = nonempty(ext.resolve("Form.xml"));
            boolean ordinary = nonempty(ext.resolve("Form.bin"));
            if (!Files.isRegularFile(dir.resolve("Forms").resolve(form + ".xml")) || managed == ordinary) {
                throw new ToolException("Не определён ресурс выгруженной формы " + form);
            }
            forms.put(form, new Form(ordinary, managed && hasCode(ext.resolve("Form/Module.bsl"))));
        }
        var templates = new TreeMap<String, Set<String>>();
        for (String template : names(children, "Template", false)) {
            Path base = dir.resolve("Templates");
            if (!Files.isRegularFile(base.resolve(template + ".xml"))) {
                throw new ToolException("В выгрузке нет описания макета " + template);
            }
            Path ext = base.resolve(template).resolve("Ext");
            var files = new TreeSet<String>();
            if (Files.isDirectory(ext)) {
                try (var walk = Files.walk(ext)) {
                    for (Path path : walk.filter(Files::isRegularFile).toList()) {
                        if (nonempty(path)) files.add(MdFqnResolver.portable(ext.relativize(path)));
                    }
                } catch (IOException e) { throw new ToolException("Не удалось прочитать макет " + template, e); }
            }
            templates.put(template, files);
        }
        return new ExternalObjectComposition(forms, templates, hasCode(dir.resolve("Ext/ObjectModule.bsl")));
    }

    private static Set<String> expectedPayload(IFolder folder) throws CoreException, IOException, ToolException {
        var expected = new TreeSet<String>();
        if (folder.exists()) {
            for (var resource : folder.members()) {
                if (resource instanceof IFile file && file.getName().startsWith("Template.")) {
                    try (var in = file.getContents()) { if (in.read() == -1) continue; }
                    if ("Template.htmldoc".equals(file.getName())) {
                        var pages = XmlFiles.read(file).getElementsByTagNameNS("*", "pages");
                        for (int i = 0; i < pages.getLength(); i++) {
                            String lang = ((Element) pages.item(i)).getAttribute("lang");
                            if (!lang.isBlank()) expected.add("Template/" + lang + ".html");
                        }
                    }
                    expected.add(switch (file.getName()) {
                        case "Template.dcs", "Template.mxlx", "Template.htmldoc", "Template.scheme" -> "Template.xml";
                        case "Template.bin", "Template.addin" -> "Template.bin";
                        case "Template.txt" -> "Template.txt";
                        default -> "*";
                    });
                }
            }
        }
        return expected;
    }

    public Map<String, Object> verify(ExternalObjectComposition actual) throws ToolException {
        requireSame("формы в исходниках и выгрузке", forms.keySet(), actual.forms.keySet());
        requireSame("макеты в исходниках и выгрузке", templates.keySet(), actual.templates.keySet());
        for (var entry : forms.entrySet()) {
            var form = actual.forms.get(entry.getKey());
            if (entry.getValue().ordinary() != form.ordinary()) {
                throw new ToolException("В выгрузке изменился вид формы " + entry.getKey());
            }
            if (entry.getValue().module() != form.module()) {
                throw new ToolException("Наличие кода в Module.bsl формы " + entry.getKey() + " отличается от исходника");
            }
        }
        for (var entry : templates.entrySet()) {
            var actualFiles = actual.templates.get(entry.getKey());
            for (String required : entry.getValue()) {
                if (actualFiles.isEmpty() || (!"*".equals(required) && !actualFiles.contains(required))) {
                    throw new ToolException("В выгрузке нет содержимого макета " + entry.getKey() + " (" + required + ")");
                }
            }
        }
        if (objectModule != actual.objectModule) throw new ToolException("Содержимое ObjectModule.bsl отличается по наличию кода");
        var entries = actual.forms.entrySet().stream().map(f -> f.getValue().describe(f.getKey())).toList();
        return Map.of("forms", entries, "templates", List.copyOf(actual.templates.keySet()), "hasObjectModule", actual.objectModule);
    }

    private static void requireSame(String description, Set<String> expected, Set<String> found) throws ToolException {
        if (!expected.equals(found)) {
            throw new ToolException("Не совпадают " + description + ": ожидаются " + expected + ", обнаружены " + found);
        }
    }

    private static boolean hasCode(IFile file) throws IOException, CoreException {
        if (!file.exists()) return false;
        try (var reader = new BufferedReader(new InputStreamReader(file.getContents(), StandardCharsets.UTF_8))) {
            return hasCode(reader);
        }
    }

    private static boolean hasCode(Path file) throws ToolException {
        if (!Files.isRegularFile(file)) return false;
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return hasCode(reader);
        } catch (IOException e) { throw new ToolException("Не удалось прочитать модуль " + file.getFileName(), e); }
    }

    private static boolean hasCode(BufferedReader reader) throws IOException {
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.replace("\uFEFF", "").isBlank()) return true;
        }
        return false;
    }

    private static boolean nonempty(Path file) throws ToolException {
        try { return Files.isRegularFile(file) && Files.size(file) > 0; }
        catch (IOException e) { throw new ToolException("Не удалось прочитать " + file.getFileName(), e); }
    }

    private static Set<String> names(Element parent, String tag, boolean nestedName) throws ToolException {
        var result = new TreeSet<String>();
        if (parent == null) return result;
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element element) || !tag.equals(element.getLocalName())) continue;
            Element value = nestedName ? child(element, "name") : element;
            String name = value == null ? "" : value.getTextContent().trim();
            MdNames.requireValid(name);
            result.add(name);
        }
        return result;
    }

    private static Element child(Element parent, String tag) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && tag.equals(element.getLocalName())) return element;
        }
        return null;
    }
}
