package ru.fedukhin.edt.mcp.tests.contract;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.xml.parsers.DocumentBuilderFactory;
import org.eclipse.core.runtime.Platform;
import org.mockito.Mockito;
import org.osgi.framework.Bundle;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;

/**
 * Поднимает реестр инструментов для ратчетов контракта: разбирает {@code plugin.xml} всех бандлов
 * репозитория (без extension registry OSGi), а схему и описание берёт у живого {@link IMcpTool},
 * если его конструктор доступен тесту.
 *
 * <p>Корень репозитория передаёт surefire через системное свойство {@value #ROOT_PROPERTY}.
 * Если оно не задано или указывает не на репозиторий, чтение падает: тест, молча ничего не
 * проверивший, хуже красного.
 */
final class ToolRegistryReader {

    static final String ROOT_PROPERTY = "mcp.repo.root";
    private static final String TOOL_POINT = "ru.fedukhin.edt.mcp.core.tool";

    /** Запись реестра. */
    static final class ToolEntry {
        final String name;
        final String bundle;
        final String className;
        final String xmlDescription;
        /** Экземпляр инструмента или {@code null}, если конструктор тесту недоступен. */
        final IMcpTool instance;
        /** Причина, по которой экземпляр не поднят ({@code null} для живых). */
        final String unavailableReason;

        ToolEntry(String name, String bundle, String className, String xmlDescription, IMcpTool instance,
            String unavailableReason) {
            this.name = name;
            this.bundle = bundle;
            this.className = className;
            this.xmlDescription = xmlDescription;
            this.instance = instance;
            this.unavailableReason = unavailableReason;
        }

        boolean live() {
            return instance != null;
        }

        String description() {
            return live() ? instance.description() : xmlDescription;
        }

        /** Каноническая JSON-строка inputSchema (ключи отсортированы) или {@code null} без экземпляра. */
        String canonicalSchema() {
            return live() ? CanonicalJson.write(instance.inputSchema()) : null;
        }
    }

    private ToolRegistryReader() {
    }

    static Path repoRoot() {
        String value = System.getProperty(ROOT_PROPERTY);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Не задано системное свойство " + ROOT_PROPERTY
                + ": тесту контракта негде искать plugin.xml и docs/tools.md (см. tests/.../pom.xml)");
        }
        Path root = new File(value).toPath().toAbsolutePath().normalize();
        if (!Files.isDirectory(root.resolve("bundles")) || !Files.isRegularFile(root.resolve("docs/tools.md"))) {
            throw new IllegalStateException(ROOT_PROPERTY + "=" + root
                + " не похож на корень репозитория (нет bundles/ или docs/tools.md)");
        }
        return root;
    }

    /** Все инструменты из {@code plugin.xml} бандлов, отсортированные по имени. */
    static List<ToolEntry> readAll() throws Exception {
        Path bundles = repoRoot().resolve("bundles");
        List<ToolEntry> result = new ArrayList<>();
        File[] dirs = bundles.toFile().listFiles(File::isDirectory);
        Arrays.sort(dirs, Comparator.comparing(File::getName));
        for (File dir : dirs) {
            File pluginXml = new File(dir, "plugin.xml");
            if (!pluginXml.isFile()) {
                continue;
            }
            Document doc = parse(pluginXml);
            NodeList extensions = doc.getElementsByTagName("extension");
            for (int i = 0; i < extensions.getLength(); i++) {
                Element ext = (Element) extensions.item(i);
                if (!TOOL_POINT.equals(ext.getAttribute("point"))) {
                    continue;
                }
                NodeList tools = ext.getElementsByTagName("tool");
                for (int j = 0; j < tools.getLength(); j++) {
                    result.add(entry(dir.getName(), (Element) tools.item(j)));
                }
            }
        }
        result.sort(Comparator.comparing(e -> e.name));
        return result;
    }

    private static Document parse(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static ToolEntry entry(String bundleName, Element tool) {
        String name = tool.getAttribute("name");
        String description = tool.getAttribute("description");
        String classAttr = tool.getAttribute("class");
        // «Фабрика:Класс» — настоящий класс после двоеточия.
        String className = classAttr.contains(":") ? classAttr.substring(classAttr.indexOf(':') + 1) : classAttr;
        IMcpTool instance = null;
        String reason = null;
        try {
            instance = instantiate(bundleName, className);
            if (!name.equals(instance.name())) {
                throw new IllegalStateException(
                    "name() = '" + instance.name() + "' не совпал с plugin.xml '" + name + "'");
            }
        } catch (Throwable t) {
            instance = null;
            reason = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        return new ToolEntry(name, bundleName, className, description, instance, reason);
    }

    /**
     * Создаёт инструмент публичным конструктором, подставляя mock для зависимостей и {@code null}
     * там, где mock невозможен (final/массивы/enum). Схема инструмента от зависимостей не
     * зависит, поэтому заглушек достаточно.
     */
    private static IMcpTool instantiate(String bundleName, String className) throws Exception {
        Bundle bundle = Platform.getBundle(bundleName);
        if (bundle == null) {
            throw new IllegalStateException("бандл " + bundleName + " не загружен в OSGi");
        }
        Class<?> cls = bundle.loadClass(className);
        Constructor<?>[] ctors = cls.getConstructors();
        Arrays.sort(ctors, Comparator.comparingInt(Constructor::getParameterCount));
        Throwable last = null;
        for (Constructor<?> ctor : ctors) {
            try {
                Class<?>[] types = ctor.getParameterTypes();
                Object[] args = new Object[types.length];
                for (int i = 0; i < args.length; i++) {
                    args[i] = stub(types[i]);
                }
                return (IMcpTool) ctor.newInstance(args);
            } catch (Throwable t) {
                last = t;
            }
        }
        throw new IllegalStateException("нет пригодного публичного конструктора"
            + (last == null ? "" : " (" + last + ")"));
    }

    private static Object stub(Class<?> type) {
        if (type.isPrimitive()) {
            return primitiveZero(type);
        }
        if (Modifier.isFinal(type.getModifiers()) || type.isArray() || type.isEnum()) {
            return null;
        }
        try {
            return Mockito.mock(type);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object primitiveZero(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == char.class) {
            return Character.valueOf((char) 0);
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        return 0;
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Минимальный канонический JSON: ключи Map отсортированы, без пробелов. Своя реализация, без Jackson. */
    static final class CanonicalJson {
        private CanonicalJson() {
        }

        static String write(Object value) {
            StringBuilder sb = new StringBuilder();
            append(sb, value);
            return sb.toString();
        }

        @SuppressWarnings("unchecked")
        private static void append(StringBuilder sb, Object v) {
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Map) {
                sb.append('{');
                boolean first = true;
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                    sorted.put(String.valueOf(e.getKey()), e.getValue());
                }
                for (Map.Entry<String, Object> e : sorted.entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    quote(sb, e.getKey());
                    sb.append(':');
                    append(sb, e.getValue());
                }
                sb.append('}');
            } else if (v instanceof Iterable) {
                sb.append('[');
                boolean first = true;
                for (Object o : (Iterable<Object>) v) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    append(sb, o);
                }
                sb.append(']');
            } else if (v instanceof Object[]) {
                append(sb, Arrays.asList((Object[]) v));
            } else if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else {
                quote(sb, String.valueOf(v));
            }
        }

        private static void quote(StringBuilder sb, String s) {
            sb.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"':
                        sb.append("\\\"");
                        break;
                    case '\\':
                        sb.append("\\\\");
                        break;
                    case '\n':
                        sb.append("\\n");
                        break;
                    case '\r':
                        sb.append("\\r");
                        break;
                    case '\t':
                        sb.append("\\t");
                        break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                }
            }
            sb.append('"');
        }
    }
}
