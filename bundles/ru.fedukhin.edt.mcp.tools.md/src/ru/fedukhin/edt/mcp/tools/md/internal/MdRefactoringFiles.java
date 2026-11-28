package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.nio.charset.StandardCharsets;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Снимок всего каталога объекта, в том числе макетов, пустых каталогов и файлов без имени объекта в тексте. */
public final class MdRefactoringFiles {
    private MdRefactoringFiles() {}

    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String fingerprint(Map<String, String> sorted) {
        var digest = sha256();
        sorted.forEach((path, value) -> {
            digest.update(path.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(value.getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
        });
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Проверяем поля ссылок по структуре XML. Совпадения в синонимах, комментариях и BSL сюда не входят. */
    public static List<String> staleReferences(MdRefactoringTextAudit.Result result, Map<String, Path> roots, String oldFqn)
            throws ToolException {
        var stale = new java.util.TreeSet<String>();
        var inspected = new java.util.HashSet<Path>();
        int dot = oldFqn.indexOf('.');
        String kind = oldFqn.substring(0, dot);
        String suffix = oldFqn.substring(dot);
        var names = List.of(oldFqn, kind + "Object" + suffix, kind + "Ref" + suffix, kind + "List" + suffix,
                kind + "Manager" + suffix, kind + "Selection" + suffix, kind + "RecordSet" + suffix,
                kind + "RecordManager" + suffix);
        var tags = Set.of("defaultForm", "defaultObjectForm", "defaultListForm", "defaultChoiceForm", "types",
                "content", "object", "methodName", "mainForm", "type");
        for (var hit : result.matches()) {
            String path = hit.path();
            if (!path.endsWith(".form") && !path.endsWith(".mdo") && !path.endsWith(".rights")) continue;
            Path file = roots.get(hit.project()).resolve(path);
            if (!inspected.add(file)) continue;
            var elements = XmlFiles.read(file).getElementsByTagName("*");
            for (int i = 0; i < elements.getLength(); i++) {
                var node = elements.item(i);
                if (!tags.contains(node.getLocalName()) || node.getChildNodes().getLength() != 1) continue;
                String value = node.getTextContent().trim();
                if (names.stream().anyMatch(name -> value.equalsIgnoreCase(name)
                        || value.regionMatches(true, 0, name + ".", 0, name.length() + 1))) {
                    stale.add(hit.project() + "/" + path);
                    break;
                }
            }
        }
        return List.copyOf(stale);
    }

    static boolean nameOccupied(Path container, String name) throws ToolException {
        try (var siblings = Files.list(container)) {
            return siblings.anyMatch(path -> path.getFileName().toString().equalsIgnoreCase(name));
        } catch (IOException e) {
            throw new ToolException("Не удалось проверить занятость имени на диске", e);
        }
    }

    public record Snapshot(String fingerprint, java.util.List<String> files) {}

    public static Snapshot snapshot(Path directory) throws ToolException {
        var entries = new TreeMap<String, String>();
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                private long bytes;
                private final byte[] buffer = new byte[64 * 1024];

                private String key(Path entry) throws IOException {
                    if (entries.size() >= 20_000) throw new IOException("в каталоге объекта более 20 000 элементов");
                    return MdFqnResolver.portable(directory.relativize(entry));
                }
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    entries.put(key(dir), "directory");
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    String key = key(file);
                    if (!attrs.isRegularFile()) throw new IOException("специальный файл или ссылка: " + key);
                    var digest = sha256();
                    try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        for (int size; (size = in.read(buffer)) != -1;) {
                            bytes += size;
                            if (bytes > 512L * 1024 * 1024) throw new IOException("данные объекта превышают 512 МиБ");
                            digest.update(buffer, 0, size);
                        }
                    }
                    entries.put(key, HexFormat.of().formatHex(digest.digest()));
                    return FileVisitResult.CONTINUE;
                }
            });
            var files = entries.entrySet().stream().filter(e -> !"directory".equals(e.getValue())).map(Map.Entry::getKey).toList();
            return new Snapshot(fingerprint(entries), files);
        } catch (IOException e) {
            throw new ToolException("Не удалось зафиксировать содержимое каталога объекта: " + e.getMessage(), e);
        }
    }
}
