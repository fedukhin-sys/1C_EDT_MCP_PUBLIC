package ru.fedukhin.edt.mcp.core.privacy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;

/**
 * Общая для рабочих областей одного пользователя настройка. Пишет только страница настроек EDT.
 * Читаем заново при каждом обращении, в том числе в давно открытых сессиях другой IDE.
 */
public final class AlwaysHidePersonalData {
    private AlwaysHidePersonalData() { }

    private static Path file() {
        return McpHome.privacy().resolve("always-hide-personal-data");
    }

    /** Только явное снятие галки открывает прежний режим. Утрата файла не должна открывать доступ. */
    public static boolean isEnabled() {
        try {
            return !"false".equals(Files.readString(file()).strip());
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    /** Другие серверы увидят старое или новое значение целиком. При ошибке сохраняем старый файл. */
    public static void setEnabled(boolean enabled) throws IOException {
        Path target = file();
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), "privacy-", ".tmp");
        try {
            Files.writeString(tmp, Boolean.toString(enabled));
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
