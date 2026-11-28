package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Снимок перед записью во время потока EDT. В архив попадают именно те байты, по которым посчитана подпись. */
public final class FlowBackup {
    private FlowBackup() { }

    public static Path save(Path root, Path storage, List<Map<String, byte[]>> baselines, String module, byte[] planned)
            throws IOException {
        Path project = root.toRealPath();
        Path src = project.resolve("src");
        Path target = project.resolve(module).normalize();
        if (!target.startsWith(src) || !module.equals(relative(project, target))) {
            throw new IOException("Некорректный путь модуля");
        }
        Path state = storage.toAbsolutePath().normalize();
        if (!state.equals(state.toRealPath()) || state.startsWith(project)) {
            throw new IOException("Каталог копий должен находиться вне исходников в служебной области EDT");
        }
        Path directory = childDirectory(childDirectory(state, ".mcp"), "backup");
        Path archive = Files.createTempFile(directory, "sync-", ".part");
        Path completed = archive.resolveSibling(archive.getFileName().toString().replace(".part", ".zip"));
        try {
            Path spool = Files.createTempFile(directory, "source-", ".tmp");
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                var digest = sha256();
                Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
                    @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                            throws IOException {
                        if (!dir.toRealPath().startsWith(src)) throw new IOException("Связанный каталог в src");
                        return FileVisitResult.CONTINUE;
                    }

                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        if (Thread.currentThread().isInterrupted()) throw new IOException("Сохранение прервано");
                        if (!attrs.isRegularFile() || !file.toRealPath().startsWith(src)) {
                            throw new IOException("Связанный или специальный файл в src: " + relative(project, file));
                        }
                        String key = relative(project, file);
                        if (baselines.isEmpty() || baselines.stream().anyMatch(map -> map.get(key) == null)) {
                            zip.putNextEntry(new ZipEntry(key));
                            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { input.transferTo(zip); }
                            zip.closeEntry();
                            return FileVisitResult.CONTINUE;
                        }
                        digest.reset();
                        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                             var output = new DigestOutputStream(Files.newOutputStream(spool), digest)) {
                            input.transferTo(output);
                        }
                        byte[] signature = digest.digest();
                        if (baselines.stream().anyMatch(map -> !MessageDigest.isEqual(map.get(key), signature))) {
                            zip.putNextEntry(new ZipEntry(key));
                            Files.copy(spool, zip);
                            zip.closeEntry();
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
                zip.putNextEntry(new ZipEntry("planned/" + module));
                zip.write(planned);
                zip.closeEntry();
            } finally {
                Files.deleteIfExists(spool);
            }
            return Files.move(archive, completed);
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private static Path childDirectory(Path parent, String name) throws IOException {
        Path dir = parent.resolve(name);
        Files.createDirectories(dir);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !dir.toRealPath().equals(dir)) {
            throw new IOException("Каталог резервной копии перенаправлен");
        }
        return dir;
    }

    private static String relative(Path root, Path file) { return root.relativize(file).toString().replace('\\', '/'); }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
