package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tests.contract.ToolRegistryReader.ToolEntry;

/**
 * Ратчеты исходного кода плагина: три класса ошибок, найденных разбором аналогов, которые
 * компилятор и обычные тесты не ловят.
 *
 * <ul>
 * <li>кириллица в регулярке без Unicode-флага: {@code (?i)}, {@code \b}, {@code \w} на кириллице
 * работают как на ASCII, а {@code \b} с JDK 19 перестал быть Unicode-aware;</li>
 * <li>{@code catch} вокруг рефлексии, проглотивший ошибку без следа: расхождение API EDT
 * превращается в тихое «ничего не сделано»;</li>
 * <li>параметр, объявленный в {@code inputSchema()}, но нигде не читаемый: клиент (LLM) передаёт
 * значение, а оно молча игнорируется.</li>
 * </ul>
 *
 * <p>Найденные нарушения зафиксированы исключениями с причиной (T69 снял все исключения по
 * регулярке BSL: список пуст, новая регулярка с кириллицей обязана нести U). Исключение называет файл и причину; исключение, которому больше ничего не
 * соответствует, роняет тест: ратчет движется только вниз.
 */
public class SourceRatchetTest {


    // ---------------------------------------------------------------- исключения

    /**
     * Регулярки с кириллицей без нужного Unicode-флага. Ключ: {@code Файл.java|фрагмент текста
     * шаблона}, значение: причина. Фрагмент ищется в тексте аргумента вызова как есть (с
     * экранированием исходника).
     */
    private static final Map<String, String> CYRILLIC_REGEX_EXCEPTIONS = new LinkedHashMap<>();

    /**
     * {@code catch} вокруг рефлексии без следа. Ключ: {@code Файл.java|имя метода или первый вызов
     * в try}, значение: причина.
     */
    private static final Map<String, String> SWALLOWED_REFLECTION_EXCEPTIONS = new LinkedHashMap<>();

    /**
     * Объявленные, но не читаемые параметры. Ключ: {@code инструмент.параметр}, значение: причина.
     */
    private static final Map<String, String> DEAD_ARGUMENT_EXCEPTIONS = new LinkedHashMap<>();

    /**
     * Общие читатели аргументов: ключ бандла, значение: файлы (относительно корня бандла), литералы
     * ключей в которых засчитываются инструментам этого бандла. Пусто, пока в репозитории нет
     * класса, читающего аргументы не по месту объявления в инструменте.
     */
    private static final Map<String, List<String>> SHARED_ARGUMENT_READERS = new LinkedHashMap<>();

    /** Точное ожидаемое число нарушений на исключение (ключ исключения -> число). По умолчанию 1. */
    private static final Map<String, Integer> EXPECTED_COUNTS = new LinkedHashMap<>();

    /**
     * Регистрирует исключение. Ключ вида {@code путь/от/корня/Файл.java|метод*2}: суффикс {@code *N}
     * задаёт точное число нарушений (по умолчанию 1); тест сравнивает на равенство, поэтому и новое
     * нарушение рядом, и исправление части из них роняют тест.
     */
    private static void allow(Map<String, String> target, String keyWithCount, String reason) {
        String key = keyWithCount;
        int count = 1;
        int star = keyWithCount.lastIndexOf('*');
        if (star > 0 && keyWithCount.substring(star + 1).chars().allMatch(Character::isDigit)
            && star < keyWithCount.length() - 1) {
            key = keyWithCount.substring(0, star);
            count = Integer.parseInt(keyWithCount.substring(star + 1));
        }
        target.put(key, reason);
        EXPECTED_COUNTS.put(key, count);
    }

    /** Фактическое число нарушений обязано равняться ожидаемому для каждого исключения. */
    private static void assertCounts(String name, Map<String, String> exceptions, Map<String, Integer> actual) {
        List<String> diffs = new ArrayList<>();
        for (String key : exceptions.keySet()) {
            int expected = EXPECTED_COUNTS.get(key);
            int got = actual.getOrDefault(key, 0);
            if (expected != got) {
                diffs.add(key + ": ожидалось " + expected + ", найдено " + got);
            }
        }
        assertTrue(name + ": число нарушений разошлось с исключениями (нарушение исправлено, добавилось новое или "
            + "код переехал); приведите исключения в соответствие:\n" + String.join("\n", diffs), diffs.isEmpty());
    }

    private static final String GETTER_ABSENT = "Рефлексивный геттер EMF: отсутствие метода у вида объекта штатно, "
        + "возвращается null/пусто/false, вызывающий код различает «нет признака». След в лог не нужен, но T69/T86 "
        + "решит, нужен ли счётчик пропусков в ответе.";

    static {
        // --- кириллица в регулярках (исключений нет, T69 снял все) ---

        // --- проглоченная рефлексия ---
        for (String key : new String[] {
            "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/CreateFormTool.java|invokeGetName", "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/GetFormItemTool.java|getAbstractForm", "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/GetFormItemTool.java|invoke",
            "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/GetFormItemTool.java|invokeItems", "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/internal/FormReader.java|invokeOrNull", "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/ListFormsTool.java|addCommonForms",
            "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/ListFormsTool.java|iterateKindContainer", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/GetMdObjectTool.java|extractSynonym",
            "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/GetMdObjectTool.java|extractComment", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/GetMdObjectTool.java|invokeFlag", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|readEnumValues",
            "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|readList", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|safeGetName", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|safeGetType",
            "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|safeGetSynonymDefault", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|safeGetComment",
            "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/McoreTypeReader.java|invoke", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/ListMdObjectsTool.java|call*2" }) {
            allow(SWALLOWED_REFLECTION_EXCEPTIONS, key, GETTER_ABSENT);
        }
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncSnapshot.java|isClosed",
            "поля нет в этой версии EDT: менеджер состояния не закрыт, остаётся ответ самой EDT");
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncSnapshot.java|compareRecorded",
            "null значит «не прочитать»: вызывающий отвечает unknown, а не «чисто»");
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/MdoFileEditor.java|hasMember",
            "проверка только добавляет предупреждение; коллекции нет у этого вида объекта: сказать нечего");
        for (String key : new String[] { "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/internal/FormReader.java|extractLocalizedString", "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/internal/FormReader.java|invokeEObjectList",
            "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/internal/FormReader.java|findMethod", "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/ListFormsTool.java|addForms", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeReader.java|readTabularSections",
            "bundles/ru.fedukhin.edt.mcp.tools.privacy/src/ru/fedukhin/edt/mcp/tools/privacy/internal/MetadataScanner.java|scanCollection", "bundles/ru.fedukhin.edt.mcp.tools.privacy/src/ru/fedukhin/edt/mcp/tools/privacy/internal/MetadataScanner.java|scanAttributes" }) {
            allow(SWALLOWED_REFLECTION_EXCEPTIONS, key, GETTER_ABSENT);
        }
        for (String key : new String[] { "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncSnapshot.java|declaredMethod", "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncSnapshot.java|declaredField",
            "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncStateRecheck.java|declaredMethod", "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncStateRecheck.java|declaredField",
            "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtApplicationState.java|infobaseApplicationClass" }) {
            allow(SWALLOWED_REFLECTION_EXCEPTIONS, key, "Поиск внутреннего члена/класса EDT между ветками: отсутствие "
                + "означает «этой ветки нет», вызывающий код берёт запасной путь или проверяет null. Фолбэк между "
                + "ветками EDT; в catch только комментарий, следа в ответе нет.");
        }
        for (String key : new String[] { "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/CreateFormTool.java|setDefaultFormIfUnset*2", "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/AttributeFactory.java|invokeSetIfAvailable" }) {
            allow(SWALLOWED_REFLECTION_EXCEPTIONS, key, "Рефлексивный сеттер свойства при создании объекта: сбой "
                + "(нет метода у вида, смена API) молча оставляет значение по умолчанию, в ответе следа нет, "
                + "комментарий не в счёт. Снимет T21/T97 (запись пропуска в ответ создающего инструмента).");
        }
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncSnapshot.java|isUndefined",
            "Проба константы UNDEFINED у состояния синхронизации: нет поля (другая ветка EDT) означает «не UNDEFINED», "
                + "false. Фолбэк между ветками EDT; T69/T86 решит, нужен ли след.");
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/EdtSyncStateRecheck.java|staticFieldOrNull",
            "Чтение статического поля состояния синхронизации: нет поля в этой ветке EDT даёт null, вызывающий код "
                + "проверяет null. Фолбэк между ветками EDT.");
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/InfobaseDeployer.java|invokeIsConnected",
            "Документированный фолбэк (javadoc метода): null означает «isConnected нет в старой ветке EDT», "
                + "ClassCastException/InvocationTargetException обрабатываются отдельными catch ниже.");
        allow(SWALLOWED_REFLECTION_EXCEPTIONS, "bundles/ru.fedukhin.edt.mcp.tools.infobase/src/ru/fedukhin/edt/mcp/tools/infobase/internal/SyncV2.java|matchesExpectedResolverShape",
            "Проба формы API v2 резолвера конфликтов: любое расхождение означает «форма не та», false, и выбирается "
                + "другая ветка кода. Фолбэк между ветками EDT.");
    }

    // ---------------------------------------------------------------- тесты

    @Test
    // Проверяются константные строковые аргументы Pattern.compile.
    public void cyrillicRegexHasUnicodeFlag() throws Exception {
        List<String> violations = new ArrayList<>();
        Map<String, Integer> hits = new LinkedHashMap<>();
        int scanned = 0;
        for (SourceFile src : mainSources()) {
            for (String arg : regexCallArguments(src.lexed)) {
                scanned++;
                String problem = cyrillicRegexProblem(arg);
                if (problem == null) {
                    continue;
                }
                String exceptionKey = matchException(CYRILLIC_REGEX_EXCEPTIONS, src.relative, arg);
                if (exceptionKey != null) {
                    hits.merge(exceptionKey, 1, Integer::sum);
                } else {
                    violations.add(src.relative + ": " + problem + "\n    " + oneLine(arg));
                }
            }
        }
        assertTrue("Сканер не нашёл ни одного вызова регулярки: разбор исходников сломан", scanned > 20);
        assertTrue("Регулярки с кириллицей без Unicode-флага (U для \\b/\\w, u или U для (?i)). Исправьте "
            + "флаг или добавьте исключение с причиной:\n" + String.join("\n", violations), violations.isEmpty());
        assertCounts("CYRILLIC_REGEX_EXCEPTIONS", CYRILLIC_REGEX_EXCEPTIONS, hits);
        assertReasons(CYRILLIC_REGEX_EXCEPTIONS);
    }

    @Test
    public void reflectionSettersAreNotSwallowed() throws Exception {
        List<String> violations = new ArrayList<>();
        Map<String, Integer> hits = new LinkedHashMap<>();
        int reflectiveTries = 0;
        for (SourceFile src : mainSources()) {
            for (CatchClause c : catchClauses(src.lexed)) {
                if (!c.reflective) {
                    continue;
                }
                reflectiveTries++;
                if (!c.swallowed(src.lexed)) {
                    continue;
                }
                String key = src.relative + "|" + c.where;
                if (SWALLOWED_REFLECTION_EXCEPTIONS.containsKey(key)) {
                    hits.merge(key, 1, Integer::sum);
                } else {
                    violations.add(src.relative + ":" + src.lexed.lineOf(c.catchStart) + " (" + key
                        + "): catch (" + c.type + " " + c.variable + ") проглатывает ошибку рефлексии");
                }
            }
        }
        assertTrue("Сканер не нашёл ни одного catch вокруг рефлексии: разбор исходников сломан",
            reflectiveTries > 5);
        assertTrue("catch вокруг Method.invoke без чтения исключения, throw, лога или записи в ответ (комментарий следом не считается). "
            + "Запишите ошибку в ответ/лог либо добавьте исключение с причиной:\n"
            + String.join("\n", violations), violations.isEmpty());
        assertCounts("SWALLOWED_REFLECTION_EXCEPTIONS", SWALLOWED_REFLECTION_EXCEPTIONS, hits);
        assertReasons(SWALLOWED_REFLECTION_EXCEPTIONS);
    }

    @Test
    public void declaredArgumentIsRead() throws Exception {
        Path root = ToolRegistryReader.repoRoot();
        List<String> violations = new ArrayList<>();
        TreeSet<String> usedExceptions = new TreeSet<>();
        int checkedTools = 0;
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            if (!t.live()) {
                continue;
            }
            Object props = t.instance.inputSchema().get("properties");
            if (!(props instanceof Map) || ((Map<?, ?>) props).isEmpty()) {
                continue;
            }
            checkedTools++;
            Path file = root.resolve("bundles").resolve(t.bundle).resolve("src")
                .resolve(t.className.replace('.', '/') + ".java");
            assertTrue(t.name + ": не найден исходник класса " + t.className + " (" + file + ")",
                Files.isRegularFile(file));
            Lexed own = Lexed.of(Files.readString(file, StandardCharsets.UTF_8));
            Class<?> schemaClass = t.instance.getClass().getMethod("inputSchema").getDeclaringClass();
            Path schemaFile = root.resolve("bundles").resolve(t.bundle).resolve("src")
                    .resolve(schemaClass.getName().replace('.', '/') + ".java");
            Cut cut = withoutMethod(schemaFile.equals(file) ? own : Lexed.of(Files.readString(schemaFile)), "inputSchema");
            assertTrue(t.name + ": метод inputSchema() не найден в " + t.className + ": вырезать схему нечем, "
                + "проверка чтения была бы холостой", cut != null);
            String readerCode = schemaFile.equals(file) ? cut.rest : cut.rest + "\n" + own.code;
            boolean schemaLiteralCut = false;
            for (Object key : ((Map<?, ?>) props).keySet()) {
                schemaLiteralCut |= cut.removed.contains("\"" + key + "\"");
            }
            assertTrue(t.name + ": ни один ключ схемы не объявлен литералом в inputSchema() " + t.className
                + ": вырезан не тот код или схема собирается вне класса", schemaLiteralCut);
            StringBuilder shared = new StringBuilder();
            List<String> readers = new ArrayList<>(SHARED_ARGUMENT_READERS.getOrDefault(t.bundle, List.of()));
            if (List.of("FindReferencesTool", "GetCallHierarchyTool").contains(schemaClass.getSimpleName())) {
                readers.add("src/ru/fedukhin/edt/mcp/tools/bslsem/NavigationJob.java");
            }
            if (schemaClass.getSimpleName().equals("ValidateQueryTool")) {
                readers.add("src/ru/fedukhin/edt/mcp/tools/bslsem/internal/QueryInputs.java");
            }
            if (schemaClass.getSimpleName().equals("ProjectChecksTool")) {
                readers.add("src/ru/fedukhin/edt/mcp/tools/quality/internal/ProjectCheckProfiles.java");
            }
            if (schemaClass.getSimpleName().equals("MdRefactoringTool")) {
                String base = "src/ru/fedukhin/edt/mcp/tools/md/internal/";
                readers.add(base + "MdRefactoringRequest.java");
                readers.add(base + "MdRefactoringWorkflow.java");
            }
            for (String rel : readers) {
                Path p = root.resolve("bundles").resolve(t.bundle).resolve(rel);
                assertTrue("Общий читатель не найден: " + p, Files.isRegularFile(p));
                shared.append(Lexed.of(Files.readString(p, StandardCharsets.UTF_8)).code).append('\n');
            }
            for (Object key : deadKeys(readerCode, shared.toString(), ((Map<?, ?>) props).keySet())) {
                String exceptionKey = t.name + "." + key;
                if (DEAD_ARGUMENT_EXCEPTIONS.containsKey(exceptionKey)) {
                    usedExceptions.add(exceptionKey);
                } else {
                    violations.add(exceptionKey + " (" + t.className + "): параметр объявлен в inputSchema(), "
                        + "но литерал \"" + key + "\" не встречается в коде класса вне inputSchema()");
                }
            }
        }
        assertTrue("Не проверено ни одного инструмента: реестр не поднялся", checkedTools > 50);
        assertTrue("Объявленные, но не читаемые параметры. Подключите чтение, уберите параметр из схемы или "
            + "добавьте исключение с причиной (или общего читателя в SHARED_ARGUMENT_READERS):\n"
            + String.join("\n", violations), violations.isEmpty());
        assertNoStale("DEAD_ARGUMENT_EXCEPTIONS", DEAD_ARGUMENT_EXCEPTIONS, usedExceptions);
        assertReasons(DEAD_ARGUMENT_EXCEPTIONS);
    }

    /** DOM-редакторы метаданных: запись только внутри {@code edit(...)}, вместе с чтением (A13). */
    private static final List<String> DOM_EDITORS = List.of(
        "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/MdoFileEditor.java",
        "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/internal/DcsFileEditor.java",
        "bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/internal/FormFileEditor.java");

    private static final Pattern EDIT_CALL = Pattern.compile("\\bedit\\(\\s*\\w+\\s*,\\s*\\(\\)\\s*->");
    private static final Pattern SAVE_CALL = Pattern.compile("(?<!void )\\bsave\\(\\s*\\w+\\s*,");

    @Test
    public void domEditorsReadAndWriteUnderLock() throws Exception {
        Path root = ToolRegistryReader.repoRoot();
        List<String> violations = new ArrayList<>();
        for (String relative : DOM_EDITORS) {
            Lexed lexed = Lexed.of(Files.readString(root.resolve(relative), StandardCharsets.UTF_8));
            assertTrue(relative + ": edit() обязан брать FileEditLocks", lexed.masked.contains("FileEditLocks.withLock("));
            List<int[]> ranges = new ArrayList<>();
            Matcher e = EDIT_CALL.matcher(lexed.masked);
            while (e.find()) {
                int open = lexed.masked.indexOf('(', e.start());
                ranges.add(new int[] {open, lexed.matchingParen(open)});
            }
            assertTrue(relative + ": сканер не нашёл вызовов edit(...)", ranges.size() >= 5);
            int saves = 0;
            Matcher s = SAVE_CALL.matcher(lexed.masked);
            while (s.find()) {
                saves++;
                int at = s.start();
                int[] range = ranges.stream().filter(r -> r[0] < at && at < r[1]).findFirst().orElse(null);
                if (range == null) {
                    violations.add(relative + ":" + lexed.lineOf(at) + ": запись вне edit(...)");
                } else if (!lexed.masked.substring(range[0], at).contains(
                        relative.endsWith("/FormFileEditor.java") ? "XmlFiles.read(" : "load(")) {
                    violations.add(relative + ":" + lexed.lineOf(at) + ": чтение файла вне того же edit(...)");
                }
            }
            // edit(...) без цикла чтения-правки (создание нового файла прав роли) записывает через create(...), не save(...)
            int creates = (int) Pattern.compile("\\.create\\(new ByteArrayInputStream").matcher(lexed.masked).results().count();
            assertTrue(relative + ": сканер не нашёл записей", saves + creates >= ranges.size());
        }
        assertTrue("Цикл чтение-правка-запись вне замка теряет параллельные правки:\n"
            + String.join("\n", violations), violations.isEmpty());
    }

    /**
     * Запись мимо гейта редактируемости. Ключ: файл, значение: почему гейт не нужен. Причина обязана
     * объяснять, что цель не на поддержке или уже прошла гейт: новая запись без гейта роняет тест.
     */
    private static final Map<String, String> UNGATED_WRITES = new LinkedHashMap<>();

    static {
        String md = "bundles/ru.fedukhin.edt.mcp.tools.md/src/ru/fedukhin/edt/mcp/tools/md/";
        String extensionOnly = "Пишет только в проект расширения, вид проверен инструментом: своей поставки на "
            + "поддержке у расширения нет.";
        UNGATED_WRITES.put(md + "internal/XmlFiles.java",
            "Низкоуровневая запись DOM. Каждый вызов XmlFiles.write отдельно проверяется как операция записи.");
        UNGATED_WRITES.put(md + "BorrowFormTool.java", extensionOnly);
        UNGATED_WRITES.put(md + "internal/MdObjectBorrower.java", extensionOnly);
        UNGATED_WRITES.put(md + "CreateExternalObjectTool.java",
            "Пустой модуль только что созданного внешнего объекта: проект внешней обработки без поддержки.");
        UNGATED_WRITES.put(md + "internal/ModuleFileBootstrap.java",
            "Пустой модуль объекта, созданного этим же вызовом: корень конфигурации прошёл гейт в MdObjectFactory.");
        UNGATED_WRITES.put("bundles/ru.fedukhin.edt.mcp.tools.form/src/ru/fedukhin/edt/mcp/tools/form/SetFormHandlerTool.java",
            "Заглушка в модуле формы пишется после editor.setHandler: та же форма уже прошла гейт в FormFileEditor.");
        UNGATED_WRITES.put("bundles/ru.fedukhin.edt.mcp.tools.edt/src/ru/fedukhin/edt/mcp/tools/edt/workspace/CreateProjectTool.java",
            "Заготовка файлов нового проекта: поддержки у него ещё нет.");
        UNGATED_WRITES.put("bundles/ru.fedukhin.edt.mcp.tools.tests/src/ru/fedukhin/edt/mcp/tools/tests/CreateTestModuleTool.java",
            "Флаги и текст модуля, созданного этим же вызовом: гейт прошёл MdObjectFactory.create.");
        String testrun = "bundles/ru.fedukhin.edt.mcp.tools.testrun/src/ru/fedukhin/edt/mcp/tools/testrun/";
        UNGATED_WRITES.put(testrun + "RunTestsTool.java", "Список тестов во временный файл вне проекта.");
        UNGATED_WRITES.put(testrun + "internal/IdeManagedAppModuleEditor.java",
            "Врезка раннера: пишет только после гейта на корень в TestRunnerInstaller.install, снимает её uninstall.");
    }

    private static final Pattern MUTATION_CALL = Pattern.compile("\\.setContents\\(|\\.create\\(\\s*(?:new\\s+(?:java\\.io\\.)?"
        + "ByteArrayInputStream|\\w+\\.getContents)|\\bXmlFiles\\s*\\.\\s*write\\(|\\bFiles\\s*\\.\\s*writeString\\(|\\bexecutor\\s*\\.\\s*execute\\(");
    private static final Pattern GATE_CALL = Pattern.compile("\\.require(?:Editable|Deletable)\\(");

    @Test
    public void everyMutationGoesThroughGate() throws Exception {
        List<String> violations = new ArrayList<>();
        TreeSet<String> used = new TreeSet<>();
        int scanned = 0;
        for (SourceFile src : mainSources()) {
            if (!src.relative.startsWith("bundles/ru.fedukhin.edt.mcp.tools.")) {
                continue;
            }
            if (!MUTATION_CALL.matcher(src.lexed.masked).find()) {
                continue;
            }
            scanned++;
            if (GATE_CALL.matcher(src.lexed.masked).find()) {
                continue;
            }
            if (UNGATED_WRITES.containsKey(src.relative)) {
                used.add(src.relative);
            } else {
                violations.add(src.relative);
            }
        }
        assertTrue("Сканер нашёл мало точек записи: разбор сломан (" + scanned + ")", scanned > 15);
        assertTrue("Запись мимо гейта редактируемости (A12). Вызовите EditGate.requireEditable до записи либо "
            + "добавьте исключение с причиной:\n" + String.join("\n", violations), violations.isEmpty());
        assertNoStale("UNGATED_WRITES", UNGATED_WRITES, used);
        assertReasons(UNGATED_WRITES);
        for (String relative : DOM_EDITORS) {
            String code = Lexed.of(Files.readString(ToolRegistryReader.repoRoot().resolve(relative),
                StandardCharsets.UTF_8)).masked;
            int edit = code.indexOf("T edit(");
            var lock = Pattern.compile("FileEditLocks\\.withLocks?\\(").matcher(code);
            assertTrue(relative + ": отсутствует замок записи", edit >= 0 && lock.find(edit));
            int close = lock.start();
            assertTrue(relative + ": гейт обязан стоять в edit() до замка",
                edit > 0 && code.substring(edit, close).contains("gate.requireEditable("));
        }
    }

    // ---------------------------------------------------------------- самопроверка сканеров

    @Test
    public void scannerSelfCheck_cyrillicRegex() {
        assertTrue(cyrillicRegexProblem("\"(?i)Процедура\"") != null);
        assertTrue(cyrillicRegexProblem("\"Процедура\\\\b\"") != null);
        assertTrue(cyrillicRegexProblem("\"(?iu)Процедура\\\\b\"") != null);
        assertTrue(cyrillicRegexProblem("\"Процедура\", Pattern.CASE_INSENSITIVE") != null);
        assertEquals(null, cyrillicRegexProblem("\"(?iu)Процедура\""));
        assertEquals(null, cyrillicRegexProblem("\"(?imU)Процедура\\\\b\""));
        assertEquals(null, cyrillicRegexProblem("\"Процедура\", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE"));
        assertEquals(null, cyrillicRegexProblem("\"Процедура\\\\s+\""));
        assertEquals(null, cyrillicRegexProblem("\"(?i)Procedure\\\\b\""));
        assertTrue(cyrillicRegexProblem("\"[\\\\u0410-\\\\u044f]\\\\w\"") != null);
    }

    @Test
    public void scannerSelfCheck_deadArgument() {
        String tool = "class T {\n"
            + "  public Map<String, Object> inputSchema() {\n"
            + "    props.put(\"project\", str);\n"
            + "    props.put(\"ghost\", str);\n"
            + "    return schema;\n"
            + "  }\n"
            + "  public Object call(Map<String, Object> args) {\n"
            + "    String p = (String) args.get(\"project\");\n"
            + "    result.put(\"ghost\", p);\n"
            + "    return result;\n"
            + "  }\n"
            + "}\n";
        Cut cut = withoutMethod(Lexed.of(tool), "inputSchema");
        assertTrue("метод inputSchema должен быть найден", cut != null);
        assertTrue(cut.removed.contains("\"ghost\"") && cut.removed.contains("inputSchema"));
        assertFalse("после вырезания схема не видна", cut.rest.contains("props.put"));
        assertTrue(cut.rest.contains("args.get"));
        // project читается, ghost только объявлен и попадает в ответ: тест обязан его поймать
        assertEquals(List.of("ghost"), deadKeys(cut.rest, "", List.of("project", "ghost")));
        // общий читатель засчитывает чтение
        assertEquals(List.of(), deadKeys(cut.rest, "x.get(\"ghost\")", List.of("project", "ghost")));
    }

    @Test
    public void scannerSelfCheck_withoutMethodNotFound() {
        assertEquals(null, withoutMethod(Lexed.of("class T { void call() { } }"), "inputSchema"));
        // вложенные скобки и строки с фигурными скобками внутри метода не сбивают вырезание
        Cut cut = withoutMethod(Lexed.of("class T { Map inputSchema() { if (a) { s = \"}\"; } return m; } int x; }"),
            "inputSchema");
        assertEquals("class T { Map  int x; }", cut.rest);
    }

    @Test
    public void scannerSelfCheck_isRead() {
        assertTrue(isRead("String p = requireString(args, \"project\");", "\"project\""));
        assertTrue(isRead("args.get(\"x\"); out.put(\"x\", 1);", "\"x\""));
        assertFalse(isRead("result.put(\"project\", p);", "\"project\""));
        assertFalse(isRead("return Map.entry(\"project\", p);", "\"project\""));
        assertFalse(isRead("no mention", "\"project\""));
    }

    @Test
    public void scannerSelfCheck_swallowedCatch() {
        String code = "class A {\n"
            + " void bad(Object o) { try { o.getClass().getMethod(\"x\").invoke(o); } catch (Exception e) { } }\n"
            // образец брифа (MdObjectFactory): catch только с комментарием обязан падать
            + " void commented(Object o) { try { m.invoke(o); } catch (Exception e) {\n // нет такого метода в старой ветке\n } }\n"
            + " void read(Object o) { try { m.invoke(o); } catch (Exception e) { log(e.getMessage()); } }\n"
            + " void other(Object o) { try { m.invoke(o); } catch (Exception ex) { e.toString(); } }\n"
            + " void plain(Object o) { try { foo(); } catch (Exception e) { } }\n"
            + " void thrown(Object o) { try { m.invoke(o); } catch (Exception e) { throw new IllegalStateException(); } }\n"
            + "}\n";
        Lexed lexed = Lexed.of(code);
        List<CatchClause> cs = catchClauses(lexed);
        assertEquals(6, cs.size());
        assertTrue(cs.get(0).reflective && cs.get(0).swallowed(lexed));
        assertTrue(cs.get(1).reflective && cs.get(1).swallowed(lexed));
        assertTrue(cs.get(2).reflective && !cs.get(2).swallowed(lexed));
        // чужая переменная e в catch (Exception ex) не считается чтением исключения
        assertTrue(cs.get(3).reflective && cs.get(3).swallowed(lexed));
        assertFalse(cs.get(4).reflective);
        assertTrue(cs.get(5).reflective && !cs.get(5).swallowed(lexed));
    }

    // ---------------------------------------------------------------- регулярки с кириллицей

    private static final Pattern CYRILLIC = Pattern.compile("[\\u0400-\\u04FF]|\\\\u04[0-9a-fA-F]{2}|\\\\x\\{04[0-9a-fA-F]{2}\\}");
    private static final Pattern INLINE_FLAGS = Pattern.compile("\\(\\?([a-zA-Z]*)(?:-[a-zA-Z]*)?[:)]");
    private static final Pattern WORD_CLASS = Pattern.compile("\\\\[bBwW]");
    private static final Pattern REGEX_CALL = Pattern.compile(
        "Pattern\\s*\\.\\s*compile\\s*\\(|\\.\\s*(?:replaceAll|replaceFirst|matches|split)\\s*\\(");

    /** Описание нарушения или {@code null}, если аргумент вызова допустим. */
    static String cyrillicRegexProblem(String argText) {
        if (!CYRILLIC.matcher(argText).find()) {
            return null;
        }
        boolean caseInsensitive = argText.contains("CASE_INSENSITIVE");
        boolean bigU = argText.contains("UNICODE_CHARACTER_CLASS");
        boolean smallU = argText.contains("UNICODE_CASE");
        Matcher m = INLINE_FLAGS.matcher(argText);
        while (m.find()) {
            String flags = m.group(1);
            caseInsensitive |= flags.indexOf('i') >= 0;
            bigU |= flags.indexOf('U') >= 0;
            smallU |= flags.indexOf('u') >= 0;
        }
        boolean wordClass = WORD_CLASS.matcher(argText).find();
        List<String> why = new ArrayList<>();
        if (wordClass && !bigU) {
            why.add("\\b/\\w на кириллице без U (UNICODE_CHARACTER_CLASS)");
        }
        if (caseInsensitive && !bigU && !smallU) {
            why.add("регистронезависимость на кириллице без u/U (UNICODE_CASE)");
        }
        return why.isEmpty() ? null : String.join("; ", why);
    }

    /** Тексты аргументов всех вызовов, принимающих регулярку (с литералами как в исходнике). */
    private static List<String> regexCallArguments(Lexed lexed) {
        List<String> result = new ArrayList<>();
        Matcher m = REGEX_CALL.matcher(lexed.masked);
        while (m.find()) {
            int open = m.end() - 1;
            int close = lexed.matchingParen(open);
            if (close < 0) {
                continue;
            }
            result.add(lexed.code.substring(open + 1, close));
        }
        return result;
    }

    private static String matchException(Map<String, String> exceptions, String relativePath, String text) {
        for (String key : exceptions.keySet()) {
            int bar = key.indexOf('|');
            if (key.substring(0, bar).equals(relativePath) && text.contains(key.substring(bar + 1))) {
                return key;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- catch вокруг рефлексии

    private static final Pattern TRY = Pattern.compile("\\btry\\b");
    private static final Pattern LOG_CALL = Pattern.compile(
        "(?i)\\b(?:log\\w*|logger\\w*|warn\\w*|error\\w*|info|debug|trace|report\\w*|record\\w*)\\s*\\("
            // запись в накапливаемый ответ: errors.add(...), warnings.add(...), diagnostics.put(...)
            + "|\\b\\w*(?:error|warn|problem|issue|diag|fail|skipped)\\w*\\s*\\.\\s*(?:add|put|append)\\s*\\(");
    private static final Pattern REFLECTIVE_TYPE = Pattern.compile(
        "ReflectiveOperationException|NoSuchMethodException|NoSuchFieldException|InvocationTargetException"
            + "|IllegalAccessException|ClassNotFoundException|InstantiationException");

    /** Один {@code catch}, у которого {@code try} вызывает {@code .invoke(} либо ловит рефлексивное исключение. */
    static final class CatchClause {
        final int catchStart;
        final int bodyStart;
        final int bodyEnd;
        final String type;
        final String variable;
        final boolean reflective;
        /** Ориентир для ключа исключения: имя метода класса, содержащего catch. */
        final String where;

        CatchClause(int catchStart, int bodyStart, int bodyEnd, String type, String variable,
            boolean reflective, String where) {
            this.catchStart = catchStart;
            this.bodyStart = bodyStart;
            this.bodyEnd = bodyEnd;
            this.type = type;
            this.variable = variable;
            this.reflective = reflective;
            this.where = where;
        }

        /** Тело catch не читает исключение, не бросает, не пишет в лог и в ответ (комментарий следом не считается). */
        boolean swallowed(Lexed lexed) {
            String body = lexed.masked.substring(bodyStart, bodyEnd);
            if (Pattern.compile("\\bthrow\\b").matcher(body).find()) {
                return false;
            }
            if (!variable.equals("_") && Pattern.compile("(?<![\\w.])" + Pattern.quote(variable) + "\\b")
                .matcher(body).find()) {
                return false;
            }
            if (LOG_CALL.matcher(body).find()) {
                return false;
            }
            // комментарий следом не считается: он не попадает ни в ответ, ни в лог
            return true;
        }
    }

    private static List<CatchClause> catchClauses(Lexed lexed) {
        List<CatchClause> result = new ArrayList<>();
        Matcher t = TRY.matcher(lexed.masked);
        while (t.find()) {
            int pos = skipSpaces(lexed.masked, t.end());
            if (pos < lexed.masked.length() && lexed.masked.charAt(pos) == '(') {
                int close = lexed.matchingParen(pos);
                if (close < 0) {
                    continue;
                }
                pos = skipSpaces(lexed.masked, close + 1);
            }
            if (pos >= lexed.masked.length() || lexed.masked.charAt(pos) != '{') {
                continue;
            }
            int tryEnd = lexed.matchingBrace(pos);
            if (tryEnd < 0) {
                continue;
            }
            boolean invokes = lexed.masked.substring(pos, tryEnd).contains(".invoke(");
            int next = skipSpaces(lexed.masked, tryEnd + 1);
            while (lexed.masked.startsWith("catch", next)) {
                int open = skipSpaces(lexed.masked, next + 5);
                if (lexed.masked.charAt(open) != '(') {
                    break;
                }
                int close = lexed.matchingParen(open);
                String decl = lexed.masked.substring(open + 1, close).strip();
                int lastSpace = decl.lastIndexOf(' ');
                String type = decl.substring(0, Math.max(lastSpace, 0)).replace("final ", "").strip();
                String variable = decl.substring(lastSpace + 1);
                int bodyOpen = skipSpaces(lexed.masked, close + 1);
                if (lexed.masked.charAt(bodyOpen) != '{') {
                    break;
                }
                int bodyClose = lexed.matchingBrace(bodyOpen);
                boolean reflective = invokes || REFLECTIVE_TYPE.matcher(type).find();
                result.add(new CatchClause(next, bodyOpen + 1, bodyClose, type, variable, reflective,
                    lexed.enclosingMethod(next)));
                next = skipSpaces(lexed.masked, bodyClose + 1);
            }
        }
        return result;
    }

    private static int skipSpaces(String s, int pos) {
        while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
            pos++;
        }
        return pos;
    }

    // ---------------------------------------------------------------- чтение инструментов

    private static final Pattern WRITE_CONTEXT = Pattern.compile("(?:\\bput|\\bputIfAbsent|\\bentry|\\bof)\\s*\\(\\s*$");

    /**
     * Литерал ключа встречается в коде как чтение, а не как ключ собираемого ответа:
     * {@code result.put("key", ...)}, {@code Map.entry("key", ...)}, {@code Map.of("key", ...)} не в счёт.
     */
    static boolean isRead(String code, String literal) {
        int from = 0;
        while (true) {
            int at = code.indexOf(literal, from);
            if (at < 0) {
                return false;
            }
            String before = code.substring(Math.max(0, at - 40), at);
            if (!WRITE_CONTEXT.matcher(before).find()) {
                return true;
            }
            from = at + literal.length();
        }
    }

    /** Результат вырезания метода: код без него и вырезанный фрагмент. */
    static final class Cut {
        final String rest;
        final String removed;

        Cut(String rest, String removed) {
            this.rest = rest;
            this.removed = removed;
        }
    }

    /**
     * Код класса без тела метода {@code name()}: объявление схемы не считается чтением параметра.
     * {@code null}, если метод не найден: вызывающий обязан упасть, иначе всё объявление считалось бы
     * чтением и ратчет проходил бы вхолостую.
     */
    static Cut withoutMethod(Lexed lexed, String methodName) {
        Matcher m = Pattern.compile("\\b" + methodName + "\\s*\\(\\s*\\)\\s*\\{").matcher(lexed.masked);
        if (!m.find()) {
            return null;
        }
        int open = m.end() - 1;
        int close = lexed.matchingBrace(open);
        if (close < 0) {
            return null;
        }
        return new Cut(lexed.code.substring(0, m.start()) + lexed.code.substring(close + 1),
            lexed.code.substring(m.start(), close + 1));
    }

    /** Ключи схемы, литерал которых не читается ни в коде класса (уже без схемы), ни в общих читателях. */
    static List<Object> deadKeys(String readerCode, String sharedCode, java.util.Collection<?> keys) {
        List<Object> dead = new ArrayList<>();
        for (Object key : keys) {
            String literal = "\"" + key + "\"";
            if (!isRead(readerCode, literal) && !isRead(sharedCode, literal)) {
                dead.add(key);
            }
        }
        return dead;
    }

    // ---------------------------------------------------------------- исходники

    private static final class SourceFile {
        final String relative;
        final Lexed lexed;

        SourceFile(String relative, Lexed lexed) {
            this.relative = relative;
            this.lexed = lexed;
        }

        String fileName() {
            return relative.substring(relative.lastIndexOf('/') + 1);
        }
    }

    /** Исходники всех бандлов плагина ({@code bundles/*}{@code /src}); тесты и сгенерированное не сканируются. */
    private static List<SourceFile> mainSources() throws IOException {
        Path root = ToolRegistryReader.repoRoot();
        List<SourceFile> result = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root.resolve("bundles"))) {
            List<Path> files = walk.filter(p -> p.toString().endsWith(".java"))
                .filter(p -> root.relativize(p).toString().replace('\\', '/').contains("/src/"))
                .sorted().collect(Collectors.toList());
            for (Path p : files) {
                result.add(new SourceFile(root.relativize(p).toString().replace('\\', '/'),
                    Lexed.of(Files.readString(p, StandardCharsets.UTF_8))));
            }
        }
        assertFalse("Не найдено ни одного исходника в bundles/*/src", result.isEmpty());
        return result;
    }

    private static String oneLine(String s) {
        return s.replaceAll("\\s+", " ").strip();
    }

    private static void assertNoStale(String name, Map<String, String> exceptions, TreeSet<String> used) {
        List<String> stale = new ArrayList<>(exceptions.keySet());
        stale.removeAll(used);
        assertTrue(name + ": исключения больше ничему не соответствуют (нарушение исправлено или код "
            + "переехал), удалите их: " + stale, stale.isEmpty());
    }

    private static void assertReasons(Map<String, String> exceptions) {
        for (Map.Entry<String, String> e : exceptions.entrySet()) {
            String reason = e.getValue();
            assertTrue("Исключение " + e.getKey() + " без внятной причины (TODO недостаточно)",
                reason != null && reason.strip().length() >= 20 && !reason.toUpperCase().contains("TODO"));
        }
    }

    /**
     * Лексер Java-исходника: три выровненных по индексам представления. {@code code}: без
     * комментариев, строки как есть. {@code masked}: то же, но содержимое строк и символов заменено
     * на {@code x} (для сопоставления скобок и поиска конструкций). {@code comments}: только
     * комментарии.
     */
    static final class Lexed {
        final String code;
        final String masked;
        final String comments;
        private final int[] lineStarts;

        private Lexed(String code, String masked, String comments, int[] lineStarts) {
            this.code = code;
            this.masked = masked;
            this.comments = comments;
            this.lineStarts = lineStarts;
        }

        static Lexed of(String src) {
            int n = src.length();
            char[] code = new char[n];
            char[] masked = new char[n];
            char[] comments = new char[n];
            Arrays.fill(comments, ' ');
            List<Integer> lines = new ArrayList<>();
            lines.add(0);
            int i = 0;
            while (i < n) {
                char c = src.charAt(i);
                if (c == '\n') {
                    lines.add(i + 1);
                }
                if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                    while (i < n && src.charAt(i) != '\n') {
                        comments[i] = src.charAt(i);
                        code[i] = ' ';
                        masked[i] = ' ';
                        i++;
                    }
                    continue;
                }
                if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                    int end = src.indexOf("*/", i + 2);
                    end = end < 0 ? n : end + 2;
                    for (; i < end; i++) {
                        char d = src.charAt(i);
                        if (d == '\n') {
                            lines.add(i + 1);
                            comments[i] = '\n';
                            code[i] = '\n';
                            masked[i] = '\n';
                        } else {
                            comments[i] = d;
                            code[i] = ' ';
                            masked[i] = ' ';
                        }
                    }
                    continue;
                }
                if (c == '"' && src.startsWith("\"\"\"", i)) {
                    int end = src.indexOf("\"\"\"", i + 3);
                    end = end < 0 ? n : end + 3;
                    for (; i < end; i++) {
                        char d = src.charAt(i);
                        code[i] = d;
                        masked[i] = d == '\n' ? '\n' : 'x';
                        if (d == '\n') {
                            lines.add(i + 1);
                        }
                    }
                    continue;
                }
                if (c == '"' || c == '\'') {
                    code[i] = c;
                    masked[i] = c;
                    i++;
                    while (i < n && src.charAt(i) != c && src.charAt(i) != '\n') {
                        if (src.charAt(i) == '\\' && i + 1 < n) {
                            code[i] = src.charAt(i);
                            masked[i] = 'x';
                            i++;
                        }
                        code[i] = src.charAt(i);
                        masked[i] = 'x';
                        i++;
                    }
                    if (i < n && src.charAt(i) == c) {
                        code[i] = c;
                        masked[i] = c;
                        i++;
                    }
                    continue;
                }
                code[i] = c;
                masked[i] = c;
                i++;
            }
            int[] starts = lines.stream().mapToInt(Integer::intValue).toArray();
            return new Lexed(new String(code), new String(masked), new String(comments), starts);
        }

        int lineOf(int index) {
            int line = Arrays.binarySearch(lineStarts, index);
            return (line >= 0 ? line : -line - 2) + 1;
        }

        int matchingBrace(int open) {
            return matching(open, '{', '}');
        }

        int matchingParen(int open) {
            return matching(open, '(', ')');
        }

        private int matching(int open, char up, char down) {
            int depth = 0;
            for (int i = open; i < masked.length(); i++) {
                char c = masked.charAt(i);
                if (c == up) {
                    depth++;
                } else if (c == down && --depth == 0) {
                    return i;
                }
            }
            return -1;
        }

        private static final java.util.Set<String> NOT_METHODS =
            java.util.Set.of("if", "for", "while", "switch", "catch", "synchronized", "try");

        /** Имя ближайшего метода выше позиции (по строке вида {@code имя(...) {} на уровне класса). */
        String enclosingMethod(int index) {
            if (methodStarts == null) {
                methodStarts = new ArrayList<>();
                methodNames = new ArrayList<>();
                Matcher m = METHOD_DECL.matcher(masked);
                while (m.find()) {
                    if (!NOT_METHODS.contains(m.group(1))) {
                        methodStarts.add(m.start());
                        methodNames.add(m.group(1));
                    }
                }
            }
            String last = "<init>";
            for (int i = 0; i < methodStarts.size() && methodStarts.get(i) < index; i++) {
                last = methodNames.get(i);
            }
            return last;
        }

        private static final Pattern METHOD_DECL = Pattern.compile(
            "(?m)^[ \\t]{0,8}(?:(?:public|protected|private|static|final|synchronized|abstract)\\s+)*"
                + "(?:<[^>]+>\\s+)?[\\w<>\\[\\],.? ]+\\s+(\\w+)\\s*\\([^;{}]*\\)\\s*(?:throws [\\w., ]+)?\\{");
        private List<Integer> methodStarts;
        private List<String> methodNames;
    }
}
