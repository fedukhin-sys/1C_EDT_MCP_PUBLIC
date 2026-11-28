package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Сравнивает байты экспортируемых модулей с текущими подписями ресурса EDT. */
public final class ModelLagCheck {
    private ModelLagCheck() { }

    public record Result(int count, List<String> paths, String warning) {
        public void addTo(Map<String, Object> out) {
            out.put("modelLagCount", count);
            out.put("modelLagFiles", paths);
            if (warning != null) out.put("modelLagWarning", warning);
        }

        static Result unavailable(String reason) { return new Result(0, List.of(), reason); }
    }

    public static Result inspect(org.eclipse.core.resources.IProject project, SyncStateProbe.Current current, int limit) {
        if (current.failure() != null) return Result.unavailable(current.failure());
        var location = project.getLocation();
        return compare(location == null ? null : location.toFile().toPath(), current.files(), limit,
                key -> project.getFile(key).isLinked(org.eclipse.core.resources.IResource.CHECK_ANCESTORS));
    }

    private static final Set<String> MODULE_NAMES = Set.of("Module.bsl", "ObjectModule.bsl", "ManagerModule.bsl",
            "RecordSetModule.bsl", "ValueManagerModule.bsl", "CommandModule.bsl", "SessionModule.bsl",
            "ManagedApplicationModule.bsl", "OrdinaryApplicationModule.bsl", "ExternalConnectionModule.bsl");

    public static Result compare(Path root, Map<String, byte[]> signatures, int limit) {
        return compare(root, signatures, limit, path -> false);
    }

    static Result compare(Path root, Map<String, byte[]> signatures, int limit, Predicate<String> linked) {
        if (root == null || signatures == null) return Result.unavailable("Недоступны каталог проекта или подписи EDT");
        Set<String> pending = new HashSet<>();
        for (String path : signatures.keySet()) {
            if (path.startsWith("src/") && path.endsWith(".bsl")) pending.add(path);
        }
        var differences = new TreeSet<String>();
        var reasons = new TreeSet<String>();
        var source = root.resolve("src");
        try {
            Path realRoot = root.toRealPath();
            if (!source.toRealPath().startsWith(realRoot)) return Result.unavailable("Каталог src вынесен за пределы проекта");
            var sha = MessageDigest.getInstance("SHA-256");
            var buffer = new byte[65536];
            Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("проверка прервана");
                    if (!dir.toRealPath().startsWith(realRoot)) {
                        reasons.add("связанный каталог");
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    String name = file.getFileName().toString();
                    if (!name.endsWith(".bsl")) return FileVisitResult.CONTINUE;
                    String path = root.relativize(file).toString().replace('\\', '/');
                    boolean recorded = pending.remove(path);
                    if (!recorded && !MODULE_NAMES.contains(name)) return FileVisitResult.CONTINUE;
                    if (!attrs.isRegularFile() || !file.toRealPath().startsWith(realRoot)) {
                        reasons.add("связанный или специальный файл");
                        return FileVisitResult.CONTINUE;
                    }
                    if (!recorded) {
                        differences.add(path);
                        return FileVisitResult.CONTINUE;
                    }
                    byte[] expected = signatures.get(path);
                    if (expected == null || expected.length != sha.getDigestLength()) {
                        reasons.add("неизвестный формат подписи EDT");
                        return FileVisitResult.CONTINUE;
                    }
                    sha.reset();
                    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        int n;
                        while ((n = input.read(buffer)) != -1) sha.update(buffer, 0, n);
                    }
                    if (!MessageDigest.isEqual(expected, sha.digest())) differences.add(path);
                    return FileVisitResult.CONTINUE;
                }
            });
            for (String path : pending) {
                var file = root.resolve(path).normalize();
                if (file.startsWith(source) && !linked.test(path) && Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) differences.add(path);
                else reasons.add("часть ресурсов EDT находится за пределами просмотренных файлов");
            }
        } catch (IOException | SecurityException e) {
            reasons.add("обход src прерван (" + e.getClass().getSimpleName() + ")");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return new Result(differences.size(), differences.stream().limit(Math.max(0, limit)).toList(),
                reasons.isEmpty() ? null : String.join(", ", reasons));
    }
}
