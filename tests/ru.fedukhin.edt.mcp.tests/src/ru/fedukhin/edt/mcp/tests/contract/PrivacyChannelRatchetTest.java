package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tests.contract.ToolRegistryReader.ToolEntry;

/**
 * Ратчет канала ПДн, запрет по умолчанию: каждый инструмент {@code tools.debug} либо помечен
 * {@code returnsInfobaseData()} и берёт ключ базы у серверной сессии, либо стоит в явном списке без
 * данных. Вне {@code tools.debug} сверяется источник кадра или значения.
 */
public class PrivacyChannelRatchetTest {

    private static final String DEBUG_BUNDLE = "ru.fedukhin.edt.mcp.tools.debug";

    /** Инструменты без данных базы. Добавление сюда — осознанное решение. */
    private static final Set<String> NO_DATA = Set.of("list_debug_sessions", "list_breakpoints", "debug_client",
        "set_breakpoint", "remove_breakpoint", "stop_debug");

    /**
     * Откуда в ответ попадают location, frame, method, stoppedThread и значения. Только имя
     * состояния ({@code getState().state()}, как в {@code list_debug_sessions}) кадра не несёт.
     */
    private static final Pattern FRAME_SOURCE = Pattern.compile(
        "DebugJson\\.(stateToMap|frameToMap|variableToMap)\\(|getState\\(\\)(?!\\.state\\(\\))|\\bEvalOutcome\\b|\\.getStack\\(");

    private static final Pattern MARKED = Pattern.compile("returnsInfobaseData\\(\\)\\s*\\{\\s*return true;");
    private static final Pattern KEY_BODY = Pattern.compile(
        "String privacyInfobaseKey\\([^)]*\\)\\s*\\{(.*?)\\n\\s*\\}", Pattern.DOTALL);

    private static Path sourceOf(ToolEntry t) {
        return ToolRegistryReader.repoRoot().resolve("bundles").resolve(t.bundle)
            .resolve("src").resolve(t.className.replace('.', '/') + ".java");
    }

    private static String read(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    /** Нарушения debug-инструмента с данными: пустой список, если он помечен и ключ берётся у сессии. */
    static List<String> debugToolViolations(String name, String source) {
        List<String> out = new ArrayList<>();
        if (!MARKED.matcher(source).find()) {
            out.add(name + ": не помечен returnsInfobaseData()");
        }
        Matcher key = KEY_BODY.matcher(source);
        if (!key.find()) {
            out.add(name + ": нет privacyInfobaseKey, флаг ПДн для него не работает");
        } else {
            if (!key.group(1).contains("DebugArgs.sessionInfobaseKey(")) {
                out.add(name + ": ключ базы не взят через DebugArgs.sessionInfobaseKey");
            }
            if (key.group(1).contains("args.get(")) {
                out.add(name + ": ключ базы читается из аргументов клиента");
            }
        }
        return out;
    }

    @Test
    public void everyDebugToolReturningFrames_isMarked() throws Exception {
        List<String> violations = new ArrayList<>();
        TreeSet<String> listed = new TreeSet<>();
        int withData = 0;
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            Path src = sourceOf(t);
            assertTrue("Нет исходника инструмента " + t.name + ": " + src, Files.isRegularFile(src));
            String text = read(src);
            // Состояние OSGi-бандла (ACTIVE, RESOLVED и т. п.) не содержит кадров отладчика.
            boolean frames = FRAME_SOURCE.matcher(text.replace("bundleState(bundle.getState())", "")).find();
            if (!DEBUG_BUNDLE.equals(t.bundle)) {
                if (frames && !MARKED.matcher(text).find()) {
                    violations.add(t.name + ": отдаёт кадр или значение вне tools.debug и не помечен");
                }
            } else if (NO_DATA.contains(t.name)) {
                listed.add(t.name);
                if (frames) {
                    violations.add(t.name + ": в списке без данных, но отдаёт кадр или значение");
                }
            } else {
                withData++;
                violations.addAll(debugToolViolations(t.name, text));
            }
        }
        assertEquals("Список без данных устарел", new TreeSet<>(NO_DATA), listed);
        assertTrue("В tools.debug не нашлось инструментов с данными: разбор сломан", withData >= 8);
        assertTrue(String.join("\n", violations), violations.isEmpty());
    }

    /** Сам ратчет: подделка ключа и пропущенная метка роняют его. */
    @Test
    public void rule_rejectsForgedKeyAndMissingMark() {
        String marked = "@Override public boolean returnsInfobaseData() { return true; }\n";
        String good = marked + "@Override public String privacyInfobaseKey(Map<String, Object> args) {\n"
            + "    return DebugArgs.sessionInfobaseKey(registry, args);\n}\n";
        assertTrue(debugToolViolations("t", good).toString(), debugToolViolations("t", good).isEmpty());

        String forged = marked + "@Override public String privacyInfobaseKey(Map<String, Object> args) {\n"
            + "    return (String) args.get(\"name\");\n}\n";
        assertFalse(debugToolViolations("t", forged).isEmpty());

        String mixed = marked + "@Override public String privacyInfobaseKey(Map<String, Object> args) {\n"
            + "    String s = DebugArgs.sessionInfobaseKey(registry, args);\n"
            + "    return s != null ? s : (String) args.get(\"name\");\n}\n";
        assertFalse(debugToolViolations("t", mixed).isEmpty());

        String noKey = marked;
        assertFalse(debugToolViolations("t", noKey).isEmpty());

        String unmarked = "@Override public String privacyInfobaseKey(Map<String, Object> args) {\n"
            + "    return DebugArgs.sessionInfobaseKey(registry, args);\n}\n";
        assertFalse(debugToolViolations("t", unmarked).isEmpty());
    }

    /** Прогон тестов возвращает тексты базы: без ключа флаг не снять, и foreignSessionErrors скрыт навсегда. */
    @Test
    public void testRunTools_markedWithDeclaredKey() throws Exception {
        int seen = 0;
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            if (!t.name.equals("run_tests") && !t.name.equals("run_test_method")) continue;
            seen++;
            String text = read(sourceOf(t));
            assertTrue(t.name, MARKED.matcher(text).find());
            assertTrue(t.name, KEY_BODY.matcher(text).find());
        }
        assertEquals(2, seen);
    }

    /** Отказ деплоя несёт текст платформы и СУБД; ключ — только объявленный аргумент {@code infobase}. */
    @Test
    public void deployProject_markedWithDeclaredKey() throws Exception {
        int seen = 0;
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            if (!t.name.equals("deploy_project")) continue;
            seen++;
            String text = read(sourceOf(t));
            assertTrue(t.name, MARKED.matcher(text).find());
            Matcher key = KEY_BODY.matcher(text);
            assertTrue(t.name, key.find());
            assertTrue(key.group(1), key.group(1).contains("args.get(\"infobase\")"));
            assertFalse(key.group(1), key.group(1).contains("args.get(\"name\")"));
            assertTrue("ключ объявлен в схеме", text.contains("properties.put(\"infobase\""));
        }
        assertEquals(1, seen);
    }
}
