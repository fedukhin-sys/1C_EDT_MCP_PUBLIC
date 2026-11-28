package ru.fedukhin.edt.mcp.core.api;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.privacy.ContentPatterns;

/** Ограниченный срез локального диагностического журнала, путь берётся у EDT. */
public record DiagnosticLogTail(long since, int limit, String grep) {
    private static final int WINDOW = 1024 * 1024;
    private static final Pattern OPAQUE_VALUE = Pattern.compile("[A-Za-z0-9._%+@=-]{128,}");
    private static final Pattern CREDENTIAL = Pattern.compile(
        "(?iU)(?:^|[\\s\"'])/N|\\b(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key)\\s*:"
        + "|\\b(?:password|passwd|пароль|token|(?:access|refresh|id)[-_]?token|api[-_]?key|client[-_]?secret|"
        + "usr|susr|dbuid|username|пользователь|логин|ФИО)[\"']?\\s*[:=]");
    private static final Pattern USER_DIRECTORY = Pattern.compile(
        "(?i)([A-Z]:[\\\\/]Users[\\\\/]|/(?:home|Users)/)[^\\\\/\\r\\n\"]+");
    private static final Pattern DATABASE_DETAIL = Pattern.compile(
        "(?iU)\\b(?:(?:key|ключ)\\h+\"?\\(|(?:failing row contains|ошибочная строка содержит)\\h*\\()");
    private static final Pattern SESSION_LIST = Pattern.compile(
        "(?iU)(?:активн\\p{L}*\\s+сеанс\\p{L}*|сеанс\\p{L}*\\s+(?:активн|пользовател)\\p{L}*|active sessions)");

    public static DiagnosticLogTail from(Object sinceArg, Object limitArg, Object grepArg) throws ToolException {
        long since = integer(sinceArg, "sinceMs", 0, Long.MAX_VALUE);
        int limit = (int) integer(limitArg, "maxLines", 1, 200);
        if (!(grepArg instanceof String grep) || grep.length() > 256) {
            throw new ToolException("grep должен быть строкой длиной до 256 символов");
        }
        return new DiagnosticLogTail(since, limit, grep);
    }

    public Map<String, Object> read(Path path, Predicate<String> selected, Predicate<String> entryStart) throws IOException {
        String search = grep.toLowerCase(Locale.ROOT);
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            ByteBuffer prefix = ByteBuffer.allocate(3);
            while (prefix.hasRemaining() && channel.read(prefix) > 0) { }
            int bom = prefix.position() >= 2 ? Short.toUnsignedInt(prefix.getShort(0)) : 0;
            var encoding = switch (bom) {
                case 0xfffe -> StandardCharsets.UTF_16LE;
                case 0xfeff -> StandardCharsets.UTF_16BE;
                default -> StandardCharsets.UTF_8;
            };
            long offset = Math.max(0, size - WINDOW);
            boolean truncated = offset > 0;
            if (encoding != StandardCharsets.UTF_8) {
                offset = Math.max(2, offset + offset % 2);
            } else if (!truncated && bom == 0xefbb && prefix.position() == 3 && prefix.get(2) == (byte) 0xbf) {
                offset = 3;
            }
            channel.position(offset);
            ByteBuffer buffer = ByteBuffer.allocate((int) Math.max(0, size - offset));
            while (buffer.hasRemaining() && channel.read(buffer) > 0) { /* Файл может ротироваться. */ }
            String data = encoding.decode(buffer.flip()).toString();
            if (data.indexOf(0) >= 0) throw new IOException("Неизвестная кодировка журнала");
            int start = 0;
            if (truncated) {
                int newline = data.indexOf('\n');
                start = newline < 0 ? data.length() : newline + 1;
            }
            var tail = new ArrayDeque<String>();
            String hidden = truncated ? "[начало записи за границей окна]" : null;
            while (start < data.length()) {
                int newline = data.indexOf('\n', start);
                int end = newline < 0 ? data.length() : newline;
                String line = data.substring(start, end);
                start = end + 1;
                if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
                // Пустая строка встречается внутри списка пользователей. Только заголовок
                // записи Eclipse даёт известную границу; у свободного вывода агента её нет.
                if (entryStart.test(line)) hidden = null;
                if (!selected.test(line) || line.isBlank()) continue;
                // Маскируем до поиска и ограничения выдачи: совпадение не раскрывает часть секрета.
                String safe;
                if (hidden == null && SESSION_LIST.matcher(line).find()) hidden = "[сведения о сеансах скрыты]";
                if (hidden == null && DATABASE_DETAIL.matcher(line).find()) hidden = "[данные строки СУБД скрыты]";
                if (hidden != null) safe = hidden;
                else if (line.length() > 4096) safe = "[длинная строка пропущена]";
                else if (CREDENTIAL.matcher(line).find()) safe = "[учётные данные скрыты]";
                else safe = ContentPatterns.maskInline(EdtErrorChain.maskSecrets(
                    USER_DIRECTORY.matcher(OPAQUE_VALUE.matcher(line).replaceAll("[длинное значение скрыто]"))
                        .replaceAll("$1[скрыто]")));
                if (!safe.toLowerCase(Locale.ROOT).contains(search)) continue;
                if (tail.size() == limit) {
                    tail.removeFirst();
                    truncated = true;
                }
                tail.addLast(safe);
            }
            return Map.of("lines", List.copyOf(tail), "truncated", truncated);
        }
    }

    private static long integer(Object input, String key, long min, long max)
            throws ToolException {
        if (input instanceof Number number) {
            try {
                long value = new java.math.BigDecimal(number.toString()).longValueExact();
                if (value >= min && value <= max) return value;
            } catch (ArithmeticException | NumberFormatException ignored) { }
        }
        throw new ToolException("Некорректное целое значение " + key);
    }
}
