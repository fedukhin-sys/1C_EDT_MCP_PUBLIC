package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/** Копия всего ss/UUID для ремонта под блокировками EDT. Каждая попытка получает отдельный каталог. */
public final class SnapshotBackup {
    private SnapshotBackup() { }

    @FunctionalInterface public interface Change {
        void apply(Path saved) throws IOException;
    }

    public static Path run(Path directory, Change change) throws IOException {
        Path saved = checkpoint(directory);
        Path source = directory.toAbsolutePath().normalize();
        Path attempt = saved.getParent();
        try {
            change.apply(saved);
        } catch (IOException | RuntimeException | LinkageError e) {
            try {
                restore(source, saved, attempt);
            } catch (IOException | RuntimeException rollback) {
                var error = new IOException("Сбой ремонта. Восстановление не завершено. Копия: " + saved, e);
                error.addSuppressed(rollback);
                throw error;
            }
            throw new IOException("Снимок восстановлен из " + saved + ". Причина ремонта: " + e.getMessage(), e);
        }
        return saved;
    }

    static Path checkpoint(Path directory) throws IOException {
        Path source = directory.toAbsolutePath().normalize();
        if (!"ss".equals(source.getParent().getFileName().toString())
                || !source.getFileName().toString().matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw new IOException("Ожидался каталог снимка ss/UUID");
        }
        localDirectory(source);
        Path backups = childDirectory(source.getParent().getParent(), "mcp-repair-backups");
        Path base = childDirectory(backups, source.getFileName().toString());
        Path attempt = Files.createDirectory(base.resolve("repair-" + java.util.UUID.randomUUID()));
        Path saved = attempt.resolve("original");
        Path pending = attempt.resolve("copying");
        copy(source, pending);
        Files.move(pending, saved);
        return saved;
    }

    /** Native writeState сериализует всю базу. Только один index.idx выбран целью ремонта. */
    public static void verifyOtherFiles(Path source, Path saved, Path intended) throws IOException {
        var expected = new java.util.HashSet<Path>();
        try (var stream = Files.walk(saved)) {
            for (var it = stream.iterator(); it.hasNext();) {
                Path file = it.next();
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                Path key = saved.relativize(file);
                if (key.equals(intended)) continue;
                expected.add(key);
                Path actual = source.resolve(key);
                if (!Files.isRegularFile(actual, LinkOption.NOFOLLOW_LINKS) || Files.mismatch(file, actual) != -1) {
                    throw new IOException("Запись EDT изменила соседний файл снимка: " + key);
                }
            }
        }
        try (var stream = Files.walk(source)) {
            for (var it = stream.iterator(); it.hasNext();) {
                Path actual = it.next();
                if (Files.isDirectory(actual, LinkOption.NOFOLLOW_LINKS)) continue;
                Path key = source.relativize(actual);
                if (!key.equals(intended) && !expected.contains(key)) {
                    throw new IOException("Запись EDT создала посторонний файл снимка: " + key);
                }
            }
        }
    }

    private static void restore(Path source, Path saved, Path attempt) throws IOException {
        Path replacement = attempt.resolve("restoring");
        copy(saved, replacement);
        Path failed = attempt.resolve("after-failure");
        boolean originalExists = Files.exists(source, LinkOption.NOFOLLOW_LINKS);
        if (originalExists) Files.move(source, failed);
        try {
            Files.move(replacement, source);
        } catch (IOException e) {
            if (originalExists && Files.notExists(source, LinkOption.NOFOLLOW_LINKS)) {
                try { Files.move(failed, source); } catch (IOException restore) { e.addSuppressed(restore); }
            }
            throw e;
        }
    }

    private static Path childDirectory(Path parent, String name) throws IOException {
        Path child = parent.resolve(name);
        Files.createDirectories(child);
        localDirectory(child);
        return child;
    }

    private static void localDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Каталог снимка отсутствует или перенаправлен: " + path);
        }
    }

    private static void copy(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                localDirectory(dir);
                Files.createDirectory(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile() || !file.equals(file.toRealPath())) {
                    throw new IOException("В снимке найден перенаправленный или специальный файл: " + file);
                }
                Path dest = target.resolve(source.relativize(file));
                Files.copy(file, dest, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
                if (Files.mismatch(file, dest) != -1) throw new IOException("Копия снимка расходится с " + file);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
