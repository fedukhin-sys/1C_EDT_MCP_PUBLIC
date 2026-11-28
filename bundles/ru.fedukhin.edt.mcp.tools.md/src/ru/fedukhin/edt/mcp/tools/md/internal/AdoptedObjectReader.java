package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Сверяет сохранённые метаданные по ссылкам на UUID, включая вложенные формы и реквизиты. */
public final class AdoptedObjectReader {
    public static final String NOTE = "Проверена модель проекта. Окончательную применимость определяет платформа.";
    public static final int LIMIT = 500;
    private record Entry(String uuid, String name, String kind, Path file, List<String> names, TypeInfo type) { }
    private final List<Entry> copies = new ArrayList<>();
    private final Map<String,Entry> originals = new HashMap<>();

    private AdoptedObjectReader() { }

    public static Path source(Object name,boolean extension) throws ToolException {
        var workspace = org.eclipse.core.resources.ResourcesPlugin.getWorkspace();
        if (!(name instanceof String value) || value.isBlank()
                || !workspace.validateName(value,org.eclipse.core.resources.IResource.PROJECT).isOK()) {
            throw new ToolException("Требуется имя проекта EDT");
        }
        var project = workspace.getRoot().getProject(value);
        var location = project.getFolder("src").getLocation();
        if (!project.isAccessible() || location == null) throw new ToolException("Проект недоступен: " + value);
        try {
            String nature = extension ? "com._1c.g5.v8.dt.core.V8ExtensionNature"
                    : "com._1c.g5.v8.dt.core.V8ConfigurationNature";
            if (!project.hasNature(nature)) {
                throw new ToolException(extension ? "Требуется проект расширения" : "Требуется проект основной конфигурации");
            }
        } catch (org.eclipse.core.runtime.CoreException e) {
            throw new ToolException("Не удалось прочитать тип проекта EDT: " + value,e);
        }
        return location.toFile().toPath();
    }

    public static Map<String,Object> compare(Path extension, Path base) throws ToolException {
        var reader = read(extension,base);
        var counts = new TreeMap<String,Integer>();
        var problems = new ArrayList<Map<String,Object>>();
        var unchanged = new ArrayList<Map<String,Object>>();
        for (Entry copy : reader.copies) {
            Entry original = reader.originals.get(copy.uuid());
            String status = status(copy,original);
            counts.merge(status,1,Integer::sum);
            var rows = "inSync".equals(status) ? unchanged : problems;
            if (rows.size() >= LIMIT) continue;
            var row = new LinkedHashMap<String,Object>();
            row.put("object",String.join(".",copy.names()));
            row.put("path",portable(copy.file()));
            row.put("sourceUuid",copy.uuid());
            row.put("status",status);
            if (original != null) row.put("baseObject",String.join(".",original.names()));
            rows.add(row);
        }
        problems.addAll(unchanged.subList(0,Math.min(unchanged.size(),LIMIT - problems.size())));
        return Map.of("validated",true,"counts",counts,"objects",problems,"total",reader.copies.size(),
                "truncated",reader.copies.size() > LIMIT,"note",NOTE);
    }

    static AdoptedObjectReader read(Path ext, Path base) throws ToolException {
        var result = new AdoptedObjectReader();
        Set<String> ids = new HashSet<>();
        Set<Path> folders = new HashSet<>();
        for (Path file : files(ext,".mdo")) {
            Path rel = ext.relativize(file);
            walk(XmlFiles.read(file).getDocumentElement(),List.of(),(e, names) -> {
                if (!"Adopted".equals(text(e,"objectBelonging"))) return;
                String id = e.getAttribute("extendedConfigurationObject");
                if (id.isEmpty() && "Configuration".equals(e.getLocalName())) return;
                folders.add(rel.getName(0));
                ids.add(id);
                Element flags = child(e,"extension");
                result.copies.add(new Entry(id,text(e,"name"),e.getTagName(),rel,names,typeInfo(child(flags,"typeExtension"),true)));
            });
        }
        ids.remove("");
        for (Path folder : folders.stream().sorted().toList()) {
            if (ids.isEmpty()) break;
            Path group = base.resolve(folder);
            if (!Files.isDirectory(group)) continue;
            for (Path file : files(group,".mdo")) {
                Path rel = base.relativize(file);
                walk(XmlFiles.read(file).getDocumentElement(),List.of(),(e,names) -> {
                    String id = e.getAttribute("uuid");
                    if (ids.remove(id)) result.originals.put(id,
                            new Entry(id,text(e,"name"),e.getTagName(),rel,names,typeInfo(child(e,"type"),false)));
                });
                if (ids.isEmpty()) break;
            }
        }
        return result;
    }

    /** При переименовании объекта или формы путь модуля основы восстанавливается по UUID. */
    Path baseModule(Path module) {
        if (module.getNameCount() < 3) return module;
        Path folder = module.subpath(0,2);
        Path baseFolder = null;
        String form = null;
        boolean adoptedOwner = false;
        boolean adoptedForm = false;
        for (Entry copy : copies) {
            if (!folder.equals(copy.file().getParent())) continue;
            Entry original = originals.get(copy.uuid());
            if (copy.names().size() == 1) adoptedOwner = true;
            boolean matchesForm = module.getNameCount() >= 5 && "Forms".equals(module.getName(2).toString())
                    && "forms".equals(copy.kind()) && copy.name().equals(module.getName(3).toString());
            if (matchesForm) adoptedForm = true;
            if (original == null) continue;
            if (copy.names().size() == 1) baseFolder = original.file().getParent();
            if (matchesForm) form = original.name();
        }
        if (adoptedOwner && baseFolder == null || adoptedForm && form == null) return null;
        if (baseFolder == null) return module;
        if (form != null && "Forms".equals(module.getName(2).toString()))
            return baseFolder.resolve("Forms").resolve(form).resolve(module.subpath(4,module.getNameCount()));
        return baseFolder.resolve(module.subpath(2,module.getNameCount()));
    }

    private static String status(Entry copy, Entry original) {
        if (copy.uuid().isEmpty()) return "unresolved";
        if (original == null) return "sourceGone";
        if (!typesMatch(copy.type(),original.type())) return "typeConflict";
        if (!copy.name().equalsIgnoreCase(original.name())) return "renamedInBase";
        return "inSync";
    }

    private record TypeInfo(Set<String> types, Map<String,String> qualifiers, boolean empty) { }

    private static TypeInfo typeInfo(Element type, boolean extension) {
        if (type == null) return null;
        var types = new HashSet<String>();
        var qualifiers = new HashMap<String,String>();
        var parts = children(type);
        for (Element part : parts) {
            if (!"types".equals(part.getTagName())) {
                for (Element field : children(part)) {
                    qualifiers.put(part.getTagName() + "/" + field.getTagName(),field.getTextContent().strip());
                }
            } else if (!extension) {
                types.add(part.getTextContent().strip());
            } else if ("Checked".equals(text(part,"state"))) {
                types.add(text(part,"type"));
            }
        }
        return new TypeInfo(types,qualifiers,parts.isEmpty());
    }

    private static boolean typesMatch(TypeInfo expected, TypeInfo actual) {
        if (expected == null) return true;
        if (actual == null) return false;
        // Пустой typeExtension выгружается платформой как пустой Type.
        if (expected.empty()) return actual.types().isEmpty();
        return actual.types().containsAll(expected.types())
                && actual.qualifiers().entrySet().containsAll(expected.qualifiers().entrySet());
    }

    static List<Path> files(Path folder,String suffix) throws ToolException {
        try (Stream<Path> paths = Files.walk(folder)) {
            return paths.filter(p -> p.getFileName().toString().endsWith(suffix) && Files.isRegularFile(p,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .sorted().toList();
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new ToolException("Не удалось прочитать каталог " + folder.getFileName(),e);
        }
    }

    @FunctionalInterface private interface Visitor { void accept(Element element,List<String> names); }
    private static void walk(Element e,List<String> parent,Visitor visitor) {
        String name = text(e,"name");
        if (name.isEmpty()) return;
        List<String> names = new ArrayList<>(parent);
        names.add(name);
        visitor.accept(e,names);
        for (Element nested : children(e)) {
            if (nested.hasAttribute("uuid") || nested.hasAttribute("extendedConfigurationObject")) walk(nested,names,visitor);
        }
    }
    private static List<Element> children(Element e) {
        var result = new ArrayList<Element>();
        if (e != null) for (Node n=e.getFirstChild(); n!=null; n=n.getNextSibling()) {
            if (n instanceof Element element) result.add(element);
        }
        return result;
    }
    private static Element child(Element e,String name) {
        if (e != null) for (Node n=e.getFirstChild(); n!=null; n=n.getNextSibling()) {
            if (n instanceof Element element && name.equals(element.getTagName())) return element;
        }
        return null;
    }
    private static String text(Element e,String name) {
        Element field = child(e,name);
        return field == null ? "" : field.getTextContent().strip();
    }
    static String portable(Path path) { return path.toString().replace('\\','/'); }
}
