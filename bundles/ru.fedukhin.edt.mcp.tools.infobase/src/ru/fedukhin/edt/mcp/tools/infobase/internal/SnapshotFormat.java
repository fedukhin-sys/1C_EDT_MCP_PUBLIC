package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

/** Версия платформенного ConfigDumpInfo. Содержимое после открывающего тега не перекодируется. */
public final class SnapshotFormat {
    private static final String NAMESPACE = "http://v8.1c.ru/8.3/xcf/dumpinfo";
    private static final int HEADER_LIMIT = 64 * 1024;
    private static final Pattern ATTRIBUTE = Pattern.compile(
        "\\s+([^\\s=/<>]+)\\s*=\\s*(['\"])(.*?)\\2", Pattern.DOTALL);

    private final String version;
    private final int offset;

    private SnapshotFormat(String version, int offset) { this.version = version; this.offset = offset; }

    public String version() { return version; }

    public static SnapshotFormat inspect(Path file) throws IOException {
        try (var input = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return inspect(input);
        }
    }

    private static SnapshotFormat inspect(FileChannel channel) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate((int)Math.min(channel.size(), HEADER_LIMIT));
        while (bytes.hasRemaining() && channel.read(bytes) != -1) { /* читаем заголовок целиком */ }
        byte[] raw = bytes.array();
        String version = rootVersion(raw, bytes.position());
        // В этой проекции один символ занимает ровно один байт исходного файла.
        String prefix = new String(raw, 0, bytes.position(), StandardCharsets.ISO_8859_1);
        int pos = prefix.indexOf('<');
        while (pos >= 0 && (prefix.startsWith("<?", pos) || prefix.startsWith("<!--", pos))) {
            String end = prefix.startsWith("<?", pos) ? "?>" : "-->";
            int close = prefix.indexOf(end, pos + 2);
            if (close < 0) throw new IOException("Незавершённая декларация XML");
            pos = prefix.indexOf('<', close + end.length());
        }
        if (pos < 0 || prefix.startsWith("<!", pos)) throw new IOException("Не найден заголовок ConfigDumpInfo");
        int attr = pos + 1;
        while (attr < prefix.length() && !Character.isWhitespace(prefix.charAt(attr))) attr++;
        var matcher = ATTRIBUTE.matcher(prefix);
        while (attr < prefix.length() && matcher.region(attr, prefix.length()).lookingAt()) {
            if ("version".equals(matcher.group(1))) {
                if (!version.equals(matcher.group(3))) throw new IOException("Версия должна быть числом в формате XML");
                return new SnapshotFormat(version, matcher.start(3));
            }
            attr = matcher.end();
        }
        throw new IOException("Не удалось определить позицию версии ConfigDumpInfo");
    }

    private static String rootVersion(byte[] raw, int length) throws IOException {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            var xml = factory.createXMLStreamReader(new ByteArrayInputStream(raw, 0, length), "UTF-8");
            try {
                if (xml.nextTag() != XMLStreamConstants.START_ELEMENT || !"ConfigDumpInfo".equals(xml.getLocalName())
                        || !NAMESPACE.equals(xml.getNamespaceURI())) throw new IOException("Ожидался ConfigDumpInfo платформы 1С");
                String version = xml.getAttributeValue(null, "version");
                if (version == null) throw new IOException("В ConfigDumpInfo отсутствует version");
                return version;
            } finally {
                xml.close();
            }
        } catch (XMLStreamException e) {
            throw new IOException("Не удалось прочитать заголовок ConfigDumpInfo", e);
        }
    }

    public boolean requiresDowngrade(String runtime) throws IOException {
        if (!"2.21".equals(version) && !"2.20".equals(version)) throw new IOException("Неизвестный формат снимка " + version);
        if (runtime != null && runtime.matches("8\\.5\\.1(?:\\.\\d+)?")) return false;
        if (runtime != null && runtime.matches("8\\.3\\.27(?:\\.\\d+)?")) return "2.21".equals(version);
        throw new IOException("Не определён формат снимка для версии платформы " + runtime);
    }

    /** Вызывающий держит замки состояния EDT и сохраняет резервную копию до вызова. */
    public void downgrade(Path file, String runtime) throws IOException {
        if (!requiresDowngrade(runtime)) return;
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            SnapshotFormat current = inspect(channel);
            if (!current.version.equals(version) || current.offset != offset) throw new IOException("Заголовок снимка изменился");
            channel.position(offset + version.length() - 1);
            var digit = ByteBuffer.wrap(new byte[]{'0'});
            while (digit.hasRemaining()) channel.write(digit);
            channel.force(true);
        }
    }
}
