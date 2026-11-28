package ru.fedukhin.edt.mcp.tools.quality.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Снимок всего проекта. Хэш учитывает код, путь и сообщение без различий в пробелах. */
public final class MarkerBaselines {
    public static final int MAX_MARKERS = 100_000;
    private static final int MAX_BYTES = 12 * 1024 * 1024;
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Delta(List<CheckMarker> visible, int added, int fixed, long ageSeconds) { }
    private MarkerBaselines() { }

    private static Path snapshot(Path project, boolean create) throws IOException {
        var root = project.toRealPath();
        var directory = root.resolve(".mcp");
        if (create && !Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.createDirectory(directory); }
            catch (java.nio.file.FileAlreadyExistsException concurrent) { /* Другой вызов создал каталог. */ }
        }
        if (!directory.toRealPath().equals(directory)) throw new IOException("Каталог .mcp перенаправлен");
        var target = directory.resolve("marker-baseline.json");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !target.toRealPath().equals(target))
            throw new IOException("Файл базовой линии перенаправлен");
        return target;
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static void field(MessageDigest digest, String value) {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte)(bytes.length >>> shift));
        digest.update(bytes);
    }

    private static String key(MessageDigest digest, CheckMarker marker) {
        field(digest, marker.code() == null ? marker.checkId() : marker.code());
        field(digest, marker.path() == null ? "" : marker.path().replace('\\','/'));
        field(digest, marker.message() == null ? "" : SPACES.matcher(marker.message()).replaceAll(" ").strip());
        return HexFormat.of().formatHex(digest.digest());
    }

    public static void save(Path project, List<CheckMarker> markers) throws ToolException {
        if (markers.size() >= MAX_MARKERS) throw new ToolException("Предел базовой линии " + MAX_MARKERS + " маркеров достигнут");
        var counts = new java.util.TreeMap<String,Integer>();
        var digest = digest();
        for (var marker : markers) counts.merge(key(digest,marker),1,Integer::sum);
        try {
            var path = snapshot(project,true);
            var temp = Files.createTempFile(path.getParent(),"marker-baseline-", ".tmp");
            try {
                JSON.writeValue(temp.toFile(),Map.of("version",1,"createdAt",Instant.now().getEpochSecond(),"counts",counts));
                Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) { throw new ToolException("Не удалось сохранить базовую линию маркеров: " + e.getMessage(),e); }
    }

    public static Delta compare(Path project, List<CheckMarker> current) throws ToolException {
        JsonNode root;
        try {
            var path = snapshot(project,false);
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(MAX_BYTES+1);
                if (bytes.length > MAX_BYTES) throw new IOException("Снимок превышает предел размера");
                root = JSON.readTree(bytes);
            }
        } catch (IOException e) { throw new ToolException("Не удалось прочитать базовую линию. Сохраните её через saveBaseline",e); }
        if (root == null || !root.path("version").isInt() || root.path("version").intValue() != 1 ||
                !root.path("createdAt").isIntegralNumber() || !root.path("counts").isObject())
            throw new ToolException("Неизвестный формат базовой линии");
        var counts = new LinkedHashMap<String,Integer>();
        int left = 0;
        for (var it = root.get("counts").fields(); it.hasNext();) {
            var item = it.next();
            if (!HASH.matcher(item.getKey()).matches() || !item.getValue().isInt()) throw new ToolException("Повреждён ключ или счётчик базовой линии");
            int value = item.getValue().intValue();
            if (value <= 0 || value >= MAX_MARKERS - left) throw new ToolException("Повреждён счётчик базовой линии");
            left += value;
            counts.put(item.getKey(),value);
        }
        var visible = new ArrayList<CheckMarker>();
        int added = 0;
        var digest = digest();
        for (var marker : current) {
            var key = key(digest,marker);
            int n = counts.getOrDefault(key,0);
            if (n == 0) {
                added++;
                visible.add(marker);
            } else {
                counts.put(key,n-1);
                left--;
                if (MarkerClassifier.classify(marker).blocksCompile()) visible.add(marker);
            }
        }
        return new Delta(visible,added,left,Math.max(0,Instant.now().getEpochSecond()-root.get("createdAt").longValue()));
    }
}
