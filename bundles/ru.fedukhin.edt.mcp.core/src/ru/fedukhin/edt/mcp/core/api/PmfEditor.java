package ru.fedukhin.edt.mcp.core.api;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Runtime-Version находится в основной секции PMF. Latin1 сохраняет каждый исходный байт. */
public final class PmfEditor {
    private static final Pattern VERSION = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+");
    private final String manifest;
    private final int start;
    private final int end;

    private PmfEditor(String manifest, int start, int end) {
        this.manifest = manifest;
        this.start = start;
        this.end = end;
    }

    public static PmfEditor read(byte[] bytes) {
        String manifest = new String(bytes, StandardCharsets.ISO_8859_1);
        int start = -1;
        int end = -1;
        int pos = 0;
        boolean afterVersion = false;
        while (pos < manifest.length()) {
            int lineStart = pos;
            while (pos < manifest.length() && manifest.charAt(pos) != '\r' && manifest.charAt(pos) != '\n') pos++;
            String line = manifest.substring(lineStart, pos);
            if (line.isEmpty()) break;
            if (afterVersion && line.startsWith(" ")) throw new IllegalArgumentException("Runtime-Version занимает несколько строк");
            afterVersion = line.regionMatches(true, 0, "Runtime-Version:", 0, "Runtime-Version:".length());
            if (afterVersion) {
                if (start >= 0) throw new IllegalArgumentException("В манифесте два поля Runtime-Version");
                var matcher = VERSION.matcher(line);
                if (!matcher.find() || !line.substring("Runtime-Version:".length(), matcher.start()).isBlank()
                        || !line.substring(matcher.end()).isBlank()) {
                    throw new IllegalArgumentException("Некорректное поле Runtime-Version в манифесте");
                }
                start = lineStart + matcher.start();
                end = lineStart + matcher.end();
            }
            if (pos < manifest.length() && manifest.charAt(pos) == '\r') pos++;
            if (pos < manifest.length() && manifest.charAt(pos) == '\n') pos++;
        }
        if (start < 0) throw new IllegalArgumentException("В основной секции PROJECT.PMF отсутствует Runtime-Version");
        return new PmfEditor(manifest, start, end);
    }

    public String version() { return manifest.substring(start, end); }

    public byte[] replace(String version) {
        if (version == null || !VERSION.matcher(version).matches()) throw new IllegalArgumentException("Ожидалась версия вида 8.3.27");
        return (manifest.substring(0, start) + version + manifest.substring(end)).getBytes(StandardCharsets.ISO_8859_1);
    }
}
