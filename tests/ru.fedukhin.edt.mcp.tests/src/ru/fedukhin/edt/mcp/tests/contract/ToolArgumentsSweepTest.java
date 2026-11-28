package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tests.contract.ToolRegistryReader.ToolEntry;

/**
 * Перепись T68: каждый аргумент, который инструмент читает из {@code args}, объявлен в его
 * {@code inputSchema}. После включения {@code ArgumentGuard} недекларированное имя перестаёт
 * доходить до инструмента, поэтому расхождение тут — это функция, которую отказ сделал бы
 * невызываемой.
 *
 * <p>Источник истины — схема; перепись по исходникам лишь находит расхождения (ai-edt#3).
 * Ищутся имена-литералы в файле класса инструмента: {@code args.get("x")},
 * {@code args.containsKey("x")} и помощники вида {@code requireString(args, "x")}.
 * Чтение по константе или в другом классе перепись не видит: его страхует сам вызов
 * через {@code ArgumentGuard}, отказывающий с перечнем допустимых имён.
 */
public class ToolArgumentsSweepTest {

    private static final Pattern DIRECT = Pattern.compile(
        "\\b(?:args|arguments|params)\\.(?:get|containsKey|getOrDefault|remove)\\(\\s*\"([^\"]+)\"");
    private static final Pattern HELPER = Pattern.compile(
        "\\b[A-Za-z_][A-Za-z0-9_.]*\\(\\s*(?:args|arguments|params)\\s*,\\s*\"([^\"]+)\"");

    /**
     * Чтение, которое нарочно не объявлено в схеме: {@code ArgumentGuard} отказывает на такое имя
     * раньше, чем инструмент его увидит, а код чтения остаётся страховкой при прямом вызове.
     * add_attribute: synonym/comment убраны из схемы, потому что никогда не записывались.
     */
    private static final Map<String, Set<String>> DELIBERATELY_UNDECLARED =
        Map.of("add_attribute", Set.of("synonym", "comment"));

    @Test
    public void everyToolReadsOnlyDeclaredArguments() throws Exception {
        Path root = ToolRegistryReader.repoRoot();
        List<String> problems = new ArrayList<>();
        int scanned = 0;
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            assertTrue(t.name + ": экземпляр недоступен: " + t.unavailableReason, t.live());
            Path src = root.resolve("bundles").resolve(t.bundle).resolve("src")
                .resolve(t.className.replace('.', '/') + ".java");
            assertTrue("нет исходника " + src, Files.isRegularFile(src));
            scanned++;
            Set<String> declared = declaredProperties(t.instance.inputSchema());
            if (declared == null) {
                continue; // схема без properties или additionalProperties:true не проверяется
            }
            for (String used : usedKeys(Files.readString(src, StandardCharsets.UTF_8))) {
                if (!declared.contains(used)
                    && !DELIBERATELY_UNDECLARED.getOrDefault(t.name, Set.of()).contains(used)) {
                    problems.add(t.name + ": читает '" + used + "', в схеме не объявлено");
                }
            }
        }
        assertTrue("слишком мало просмотренных инструментов: " + scanned, scanned >= 100);
        assertTrue("Недекларированные аргументы (" + problems.size() + "):\n" + String.join("\n", problems),
            problems.isEmpty());
    }

    @Test
    public void sweepPatternsRecognizeKnownForms() {
        Set<String> keys = usedKeys("args.get(\"a\"); x = requireString(args, \"b\"); "
            + "ToolArgs.optional(args, \"c\"); // args.get(\"zz\")\n /* args.get(\"yy\") */");
        assertTrue(keys.toString(), keys.equals(Set.of("a", "b", "c")));
        assertFalse(usedKeys("foo(other, \"q\")").contains("q"));
    }

    @SuppressWarnings("unchecked")
    private static Set<String> declaredProperties(Map<String, Object> schema) {
        if (schema == null || Boolean.TRUE.equals(schema.get("additionalProperties"))) return null;
        Object props = schema.get("properties");
        return props instanceof Map ? ((Map<String, Object>) props).keySet() : null;
    }

    private static Set<String> usedKeys(String source) {
        String code = source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//[^\\n]*", " ");
        Set<String> keys = new LinkedHashSet<>();
        for (Pattern p : new Pattern[] {DIRECT, HELPER}) {
            Matcher m = p.matcher(code);
            while (m.find()) {
                keys.add(m.group(1));
            }
        }
        return keys;
    }
}
