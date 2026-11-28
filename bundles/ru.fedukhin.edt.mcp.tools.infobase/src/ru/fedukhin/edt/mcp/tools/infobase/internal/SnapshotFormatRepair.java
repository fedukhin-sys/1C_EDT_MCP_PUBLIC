package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Предпросмотр и изменение формата снимка выбранного проекта. Вызов с записью выполняется под замками EDT. */
public final class SnapshotFormatRepair {
    private SnapshotFormatRepair() { }

    static Path snapshotFile(Path root, String extension) throws IOException {
        Path folder = root;
        if (extension != null) {
            Path name = Path.of(extension);
            if (extension.isBlank() || name.isAbsolute() || name.getRoot() != null || name.getNameCount() != 1
                    || ".".equals(extension) || "..".equals(extension)) throw new IOException("Недопустимое имя проекта расширения");
            folder = root.resolve("ext").resolve(name);
        }
        Path file = folder.resolve("ConfigDumpInfo.xml");
        if (!file.toAbsolutePath().normalize().equals(file.toRealPath()) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("ConfigDumpInfo.xml отсутствует или перенаправлен");
        }
        return file;
    }

    public static Map<String, Object> run(Path root, String extension, String runtime, boolean dryRun) throws IOException {
        Path file = snapshotFile(root, extension);
        SnapshotFormat header = SnapshotFormat.inspect(file);
        boolean change = header.requiresDowngrade(runtime);
        var out = new LinkedHashMap<String, Object>();
        out.put("formatBefore", header.version());
        out.put("formatAfter", change ? "2.20" : header.version());
        out.put("wouldChange", change);
        out.put("changed", false);
        if (change && !dryRun) {
            Path backup = SnapshotBackup.run(root, saved -> {
                header.downgrade(file, runtime);
                if (!"2.20".equals(SnapshotFormat.inspect(file).version())) throw new IOException("Запись версии не подтверждена");
            });
            out.put("changed", true);
            out.put("backupPath", backup.toString());
        }
        return out;
    }
}
