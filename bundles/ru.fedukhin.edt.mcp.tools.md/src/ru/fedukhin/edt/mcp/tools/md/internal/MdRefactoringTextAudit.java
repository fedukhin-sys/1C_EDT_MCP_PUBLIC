package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.TreeMap;
import java.util.HexFormat;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.tools.quality.internal.BslMasker;

/** Точный поиск идентификатора в сохранённых исходниках основного и зависимых проектов. */
public final class MdRefactoringTextAudit {
    private static final Set<String> EXTENSIONS = Set.of("bsl", "mdo", "form", "dcs", "rights", "xml",
            "commandinterface", "role", "style", "xr", "xsd", "html", "txt");
    private static final int FILE_BYTES = 8 * 1024 * 1024;
    private static final long TOTAL_BYTES = 256L * 1024 * 1024;
    private static final int MAX_ENTRIES = 200_000;
    private static final int MAX_MATCHES = 500;

    /** Номера строк начинаются с единицы. Строка приводится один раз независимо от числа вхождений. */
    public record Match(String project, String path, int line) {}
    public record Result(List<Match> matches, List<Match> qualifiedCalls, List<Match> globalCalls, List<String> scheduledJobs, boolean complete, List<String> limitations, String fingerprint) {}

    private final List<Match> matches = new ArrayList<>();
    private final Set<String> limitations = new TreeSet<>();
    private final List<Match> globalCalls = new ArrayList<>();
    private final List<String> scheduledJobs = new ArrayList<>();
    private final Set<String> exports;
    private final String name;
    private final List<Match> calls = new ArrayList<>();
    private final Map<String, String> matchedFiles = new TreeMap<>();
    private final Pattern identifier;
    private final Pattern qualifiedCall;
    private long bytes;
    private int entries;
    private boolean exhausted;

    private MdRefactoringTextAudit(String name, Set<String> exports) {
        this.name = name;
        this.exports = exports;
        String part = "[\\p{L}\\p{M}\\p{N}_]";
        identifier = Pattern.compile("(?<!" + part + ")" + Pattern.quote(name) + "(?!" + part + ")",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        qualifiedCall = Pattern.compile(identifier.pattern() + "\\s*\\.\\s*[\\p{L}_][\\p{L}\\p{M}\\p{N}_]*\\s*\\(", identifier.flags());
    }

    /** Корни проектов разрешает EDT. Клиент задаёт только имя объекта. */
    public static Result scan(Map<String, Path> projects, String name) {
        return scan(projects, name, Set.of());
    }

    public static Result scan(Map<String, Path> projects, String name, Set<String> exports) {
        var audit = new MdRefactoringTextAudit(name, exports);
        for (var project : new TreeMap<>(projects).entrySet()) {
            audit.scanProject(project.getKey(), project.getValue());
            if (audit.exhausted) break;
        }
        var order = Comparator.comparing(Match::project).thenComparing(Match::path).thenComparingInt(Match::line);
        audit.matches.sort(order);
        audit.calls.sort(order);
        audit.globalCalls.sort(order);
        audit.scheduledJobs.sort(String::compareTo);
        return new Result(List.copyOf(audit.matches), List.copyOf(audit.calls), List.copyOf(audit.globalCalls), List.copyOf(audit.scheduledJobs), audit.limitations.isEmpty(), List.copyOf(audit.limitations), MdRefactoringFiles.fingerprint(audit.matchedFiles));
    }

    private FileVisitResult limit(String reason) {
        limitations.add(reason);
        exhausted = true;
        return FileVisitResult.TERMINATE;
    }

    private void scanProject(String project, Path root) {
        Path src = root.resolve("src");
        if (!Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) {
            limitations.add(project + ": каталог src недоступен");
            return;
        }
        try {
            Files.walkFileTree(src, new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return ++entries > MAX_ENTRIES ? limit("Превышен предел числа файлов и каталогов") : FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (++entries > MAX_ENTRIES) return limit("Превышен предел числа файлов и каталогов");
                    if (attrs.isSymbolicLink() || attrs.isOther()) {
                        limitations.add(project + ": пропущена файловая ссылка или специальный файл");
                        return FileVisitResult.CONTINUE;
                    }
                    String filename = file.getFileName().toString();
                    int dot = filename.lastIndexOf('.');
                    if (dot < 0 || !EXTENSIONS.contains(filename.substring(dot + 1).toLowerCase(Locale.ROOT))) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.size() > FILE_BYTES) {
                        limitations.add(project + ": пропущен файл размером более 8 МиБ");
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.size() > TOTAL_BYTES - bytes) return limit("Превышен общий объём исходников 256 МиБ");
                    String path = root.relativize(file).toString().replace('\\', '/');
                    try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        int allowance = (int) Math.min(FILE_BYTES, TOTAL_BYTES - bytes);
                        byte[] content = in.readNBytes((int) Math.min(attrs.size(), allowance) + 1);
                        bytes += content.length;
                        if (content.length != attrs.size()) {
                            limitations.add(project + ": размер файла изменился во время чтения");
                            return FileVisitResult.CONTINUE;
                        }
                        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
                        return inspect(project, path, file, text, content);
                    } catch (IOException e) {
                        limitations.add(project + ": ошибка чтения или кодировки UTF-8 в src");
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFileFailed(Path file, IOException error) {
                    limitations.add(project + ": часть дерева src недоступна");
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            limitations.add(project + ": не удалось обойти дерево src");
        }
    }
    private static final Pattern INVOCATION = Pattern.compile("(?<![\\p{L}\\p{M}\\p{N}_])([\\p{L}_][\\p{L}\\p{M}\\p{N}_]*)\\s*\\(");

    private FileVisitResult inspect(String project, String path, Path file, String text, byte[] content) {
        boolean mentionsName = identifier.matcher(text).find();
        boolean bsl = path.toLowerCase(Locale.ROOT).endsWith(".bsl");
        if (!mentionsName && (!bsl || exports.isEmpty())) return FileVisitResult.CONTINUE;
        String masked = bsl ? BslMasker.mask(text) : "";
        var global = INVOCATION.matcher(masked);
        boolean hasGlobal = !exports.isEmpty() && nextGlobal(global, masked);
        if (!mentionsName && !hasGlobal) return FileVisitResult.CONTINUE;
        matchedFiles.put(project + "/" + path, HexFormat.of().formatHex(MdRefactoringFiles.sha256().digest(content)));
        if (path.startsWith("src/ScheduledJobs/") && path.endsWith(".mdo")) {
            try {
                var names = XmlFiles.read(file).getElementsByTagNameNS("*", "methodName");
                String prefix = "CommonModule." + name + ".";
                for (int i = 0; i < names.getLength(); i++) {
                    if (names.item(i).getTextContent().trim().regionMatches(true, 0, prefix, 0, prefix.length())) {
                        scheduledJobs.add(project + "/" + path);
                        break;
                    }
                }
            } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
                limitations.add(project + ": не удалось проверить methodName регламентного задания");
            }
        }
        var call = qualifiedCall.matcher(masked);
        boolean hasCall = call.find();
        int offset = 0;
        var lines = text.lines().iterator();
        for (int line = 1; lines.hasNext(); line++) {
            String value = lines.next();
            int end = offset + value.length();
            Match hit = new Match(project, path, line);
            if (identifier.matcher(value).find()) {
                if (matches.size() >= MAX_MATCHES) return limit("Найдено более 500 строк");
                matches.add(hit);
            }
            if (hasCall && call.start() < end) {
                calls.add(hit);
                do { hasCall = call.find(); } while (hasCall && call.start() < end);
            }
            if (hasGlobal && global.start() < end) {
                if (globalCalls.size() >= MAX_MATCHES) return limit("Найдено более 500 строк с глобальными вызовами");
                globalCalls.add(hit);
                do { hasGlobal = nextGlobal(global, masked); } while (hasGlobal && global.start() < end);
            }
            offset = end;
            if (offset < text.length() && text.charAt(offset) == '\r') offset++;
            if (offset < text.length() && text.charAt(offset) == '\n') offset++;
        }
        return FileVisitResult.CONTINUE;
    }

    private boolean nextGlobal(java.util.regex.Matcher matcher, String masked) {
        while (matcher.find()) {
            if (!exports.contains(matcher.group(1).toLowerCase(Locale.ROOT))) continue;
            int i = matcher.start() - 1;
            while (i >= 0 && Character.isWhitespace(masked.charAt(i))) i--;
            if (i < 0 || masked.charAt(i) != '.') return true;
        }
        return false;
    }
}
