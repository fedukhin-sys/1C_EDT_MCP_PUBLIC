package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Нулевые модули, добавленные относительно снимка базы. Общий модуль может быть пустым по замыслу. */
public final class UnreferencedZeroModules {
    private static final java.util.regex.Pattern ESCAPED_BYTES = java.util.regex.Pattern.compile("(?:%[a-fA-F0-9]{2})+");
    private record Candidate(ModuleMarks.Mark mark, String type) { }
    private UnreferencedZeroModules() { }

    public static List<String> find(Path project, Collection<String> added) throws ToolException, IOException {
        Path root = project.toRealPath();
        var marks = new LinkedHashMap<String, Candidate>();
        for (String key : added) {
            var mark = ModuleMarks.forModulePath(key).orElse(null);
            if (mark == null || !mark.known() || mark.commonModule()) continue;
            Path file = root.resolve(key).normalize();
            if (!file.startsWith(root.resolve("src")) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !file.equals(file.toRealPath())
                    || Files.size(file) != 0) continue;
            Path owner = root.resolve(mark.mdoPath());
            if (Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS) && owner.equals(owner.toRealPath())) {
                String type = XmlFiles.read(owner).getDocumentElement().getLocalName();
                if (type != null) marks.put(key, new Candidate(mark, type.toLowerCase(Locale.ROOT)));
            }
        }
        if (marks.isEmpty()) return List.of();
        try (var paths = Files.walk(root.resolve("src"))) {
            var it = paths.iterator();
            while (it.hasNext() && !marks.isEmpty()) {
                Path md = it.next();
                if (Files.isSymbolicLink(md) || !md.equals(md.toRealPath())) {
                    throw new IOException("Невозможно проверить ссылки в перенаправленном ресурсе проекта");
                }
                if (!md.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mdo")) continue;
                String path = root.relativize(md).toString().replace('\\', '/');
                Document doc = XmlFiles.read(md);
                rejectReferences(doc.getDocumentElement(), path, marks);
            }
        }
        return marks.keySet().stream().sorted().toList();
    }

    private static void rejectReferences(Node node, String path, Map<String, Candidate> marks) {
        String name = node.getLocalName();
        if (name != null) marks.entrySet().removeIf(e -> e.getValue().mark().mdoPath().equals(path)
            && name.equalsIgnoreCase(e.getValue().mark().element()));
        String value = node.getNodeValue();
        if (value != null && !value.isBlank()) {
            String lower = value.toLowerCase(Locale.ROOT);
            // В атрибутах href и узлах могут быть относительные URI, в том числе с фрагментом.
            if (lower.contains("%")) {
                lower = ESCAPED_BYTES.matcher(lower).replaceAll(part -> java.util.regex.Matcher.quoteReplacement(
                    java.net.URLDecoder.decode(part.group(), java.nio.charset.StandardCharsets.UTF_8).toLowerCase(Locale.ROOT)));
            }
            String reference = lower;
            marks.entrySet().removeIf(entry -> references(path, reference, entry.getKey(), entry.getValue()));
        }
        var attrs = node.getAttributes();
        if (attrs != null) for (int i = 0; i < attrs.getLength(); i++) rejectReferences(attrs.item(i), path, marks);
        for (Node child = node.getFirstChild(); child != null && !marks.isEmpty(); child = child.getNextSibling()) {
            rejectReferences(child, path, marks);
        }
    }
    private static boolean references(String descriptor, String value, String key, Candidate candidate) {
        var mark = candidate.mark();
        String element = mark.element().toLowerCase(Locale.ROOT);
        if (!value.contains(element)) return false;
        String target = key.toLowerCase(Locale.ROOT);
        String owner = mark.mdoPath().toLowerCase(Locale.ROOT);
        String parent = Path.of(key).getParent().getFileName().toString().toLowerCase(Locale.ROOT);
        for (String token : value.strip().replace('\\', '/').split("\\s+")) {
            if (token.equals(candidate.type() + "." + parent + "." + element)
                    || (candidate.type().equals("configuration") && token.equals("configuration." + element))
                    || (descriptor.equals(mark.mdoPath()) && token.equals(element))) return true;
            int fragment = token.indexOf('#');
            String path = fragment < 0 ? token : token.substring(0, fragment);
            if (path.startsWith("platform:/resource/")) {
                int slash = path.indexOf('/', "platform:/resource/".length());
                if (slash < 0) continue;
                path = path.substring(slash + 1);
            } else if (!path.startsWith("src/")) {
                try { path = Path.of(descriptor).getParent().resolve(path).normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT); }
                catch (java.nio.file.InvalidPathException e) { continue; }
            }
            if (target.equals(path) || (owner.equals(path) && fragment >= 0 && token.substring(fragment).contains(element))) return true;
        }
        return false;
    }

}
