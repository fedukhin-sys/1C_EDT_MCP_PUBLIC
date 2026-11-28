package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.tests.contract.ToolRegistryReader.CanonicalJson;
import ru.fedukhin.edt.mcp.tests.contract.ToolRegistryReader.ToolEntry;

/**
 * Ратчеты контракта инструментов. Смена схемы или описания инструмента без обновления
 * {@code tools-list.golden.tsv} роняет сборку: изменение контракта должно быть намеренным.
 *
 * <p>Обновить golden: {@code scripts/gen-tools-golden.ps1} (запускает этот класс с переменной
 * окружения {@value #UPDATE_ENV}=1, тогда {@link #goldenMatchesRegistry()} переписывает файл
 * вместо сверки).
 */
public class ToolContractRatchetTest {

    static final String UPDATE_ENV = "MCP_GOLDEN_UPDATE";
    private static final String GOLDEN_RELATIVE =
        "tests/ru.fedukhin.edt.mcp.tests/src/ru/fedukhin/edt/mcp/tests/contract/tools-list.golden.tsv";

    /**
     * Бюджет суммарного размера {@code tools/list} в байтах UTF-8 (каноническая запись name+description+inputSchema): замер T63 = 61141 байт плюс 10%.
     * Растёт только осознанно, одновременно с обновлением golden.
     * T17/T18: 67255 -> 68100 (замер 68009): описания {@code rename_md_object} (честно перечисляет, чего не делает),
     * {@code uninstall_test_runner} ({@code leftovers}) и {@code create_test_module} (поле {@code kind}); предупреждения не сокращались.
     * T74/T75: 68100 -> 69000 (замер 68892): {@code write_module} получил режимы {@code mode}, {@code method}, {@code search},
     * {@code regex}, {@code allowMassDelete}, {@code dryRun} и описание защит (массовое удаление, несохранённый редактор),
     * {@code read_module} - описание про {@code dirtyBuffer}; предупреждения не сокращались.
     * Раунд 1 ревью: 69000 -> 69200 (замер 69094): пометка «читает диск» у {@code get_method}, {@code list_module_methods},
     * {@code get_module_info}, пояснение про {@code $1} в {@code search}.
     * T79: 69200 -> 69800 (замер 69756): {@code create_md_object} получил аргумент {@code rights} (набор прав роли) и
     * описание про файл прав, разбор до первой записи и условия RLS только как заданы; предупреждения не сокращались.
     * T80: 69800 -> 70000 (замер 69930): описание {@code associate_infobase} называет контекст git-ветки, отказ при
     * неизвестной ветке и идемпотентность; предупреждения не сокращались.
     * T96: 70000 -> 70400 (замер 70374): {@code add_form_field} получил {@code fieldType} и описание проверок имени,
     * вида поля и колонки динамического списка, {@code add_form_attribute} - {@code replaceMain}
     * и описание единственности главного реквизита; предупреждения не сокращались.
     * T98: 70400 -> 70600 (замер 70579): {@code set_breakpoint} называет обновление точки на той же строке
     * ({@code created}/{@code updated}), {@code remove_breakpoint} честный ответ на неизвестный id,
     * {@code evaluate} предел длины значения и пометку {@code truncated}; предупреждения не сокращались.
     * Раунд 1 ревью T96-T98: 70600 -> 70700 (замер 70654): {@code set_breakpoint} называет сброс условия при вызове без
     * {@code condition}; предупреждения не сокращались.
     * T62: 70700 -> 71400 (замер 71304): {@code add_dcs_setting_filter} получил {@code right} и {@code rightType},
     * {@code set_dcs_setting_parameter_value} - {@code valueType}, описания {@code add_dcs_parameter} (Date/DateTime,
     * ссылочный тип), {@code add_dcs_total_field} (ключ повтора), {@code add_dcs_data_set_query} (замена скелетного набора).
     * T62 раунд 1: 71400 -> 71700 (замер 71585): описание {@code add_dcs_setting_grouping} называет составную (не вложенную)
     * группировку и пересохранение файла целиком.
     */
    // T20/T21/T24: 72 015 байт с выбором версии ИБ, UUID метаданных, диапазонами строк и границами ячеек.
    // T22: замер 72 293 байта с режимом открытия формы и параметрами обработчика.
    // T25: 72 364 байта с параметрами учётной записи.
    // T27: замер 72 756 байт с ожиданием журнала и освобождением агента.
    // T34: 73 295 байт с инструментом выгрузки CFE.
    // T32: 74 239 байт с чтением и установкой параметров расширений.
    // T36: 75 868 байт. В схемах записи BSL и изменения метаданных добавлен необязательный waitMarkers.
    // T40: 76 470 байт с журналами EDT и агента, параметрами запуска обработки.
    // T48: 76 745 байт с новым delete_md_object и протоколом предпросмотра у обеих операций.
    // T58: 77 228 байт с wait_project_ready и диагностикой расхождения файлов BSL с моделью.
    // T59: 78 373 байта с четырьмя режимами ремонта и опцией fix.
    // T60: 78 870 байт с set_project_runtime_version.
    // T83: 80 173 байта с поиском по исходникам и структурой модуля.
    // T84: 80 954 байта с проверкой запросов конфигурации.
    // T85: 81 855 байт с порциями файлов, объектов, форм и модулей.
    // T86: фактические JSON-схемы SDK, аннотации 130 инструментов и описания всех параметров.
    // T87: 125 207 байт с двумя инструментами навигации по позиции в редакторе.
    // Т99: добавлены схемы check_release_fitness и list_interceptors, замер 128007 байт.
    // Т100: проверка CF/CFE добавила схему фонового задания, замер 128819 байт.
    static final long TOOLS_LIST_BYTES_BUDGET = 130210L;

    @Test
    public void goldenMatchesRegistry() throws Exception {
        List<ToolEntry> tools = ToolRegistryReader.readAll();
        Path golden = ToolRegistryReader.repoRoot().resolve(GOLDEN_RELATIVE);

        if ("1".equals(System.getenv(UPDATE_ENV))) {
            Files.write(golden, render(tools, readGolden(golden)).getBytes(StandardCharsets.UTF_8));
            return;
        }
        assertTrue("Нет golden-файла " + golden + "; создайте его scripts/gen-tools-golden.ps1",
            Files.isRegularFile(golden));

        Map<String, String[]> expected = readGolden(golden);
        assertTrue("В реестре нет ни одного инструмента: разбор plugin.xml сломан", !tools.isEmpty());
        TreeSet<String> actualNames = new TreeSet<>();
        List<String> diffs = new ArrayList<>();
        for (ToolEntry t : tools) {
            actualNames.add(t.name);
            String[] row = expected.get(t.name);
            if (row == null) {
                diffs.add("новый инструмент без строки в golden: " + t.name);
                continue;
            }
            if (!String.valueOf(t.description().length()).equals(row[1])) {
                diffs.add(t.name + ": descriptionChars " + row[1] + " -> " + t.description().length());
            }
            if (t.live()) {
                String sha = ToolRegistryReader.sha256(t.canonicalSchema());
                if (!sha.equals(row[0])) {
                    diffs.add(t.name + ": inputSchema sha256 изменился (" + row[0] + " -> " + sha + ")");
                }
            }
        }
        for (String name : expected.keySet()) {
            if (!actualNames.contains(name)) {
                diffs.add("в golden есть удалённый инструмент: " + name);
            }
        }
        if (!diffs.isEmpty()) {
            fail("Контракт tools/list разошёлся с golden (обновить: scripts/gen-tools-golden.ps1):\n"
                + String.join("\n", diffs));
        }
    }

    @Test
    public void totalToolsListBytes_underBudget() throws Exception {
        long total = 0;
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            total += toolsListEntryBytes(t);
        }
        assertTrue("Размер tools/list " + total + " байт превышает бюджет " + TOOLS_LIST_BYTES_BUDGET
            + " байт. Бюджет повышается только осознанно (замер плюс 10%)", total <= TOOLS_LIST_BYTES_BUDGET);
    }

    @Test
    public void everyPluginXmlToolIsInDocsToolsMd() throws Exception {
        String docs = Files.readString(ToolRegistryReader.repoRoot().resolve("docs/tools.md"), StandardCharsets.UTF_8);
        List<ToolEntry> tools = ToolRegistryReader.readAll();
        assertFalse("В реестре нет ни одного инструмента: разбор plugin.xml сломан", tools.isEmpty());
        List<String> missing = new ArrayList<>();
        for (ToolEntry t : tools) {
            // строка таблицы каталога: | `имя` | описание |
            if (!docs.contains("| `" + t.name + "` |")) {
                missing.add(t.name);
            }
        }
        assertTrue("Инструменты из plugin.xml без строки в docs/tools.md: " + missing, missing.isEmpty());
    }

    @Test
    public void everyToolHasReadOnlyFlagDecision() throws Exception {
        for (ToolEntry t : ToolRegistryReader.readAll()) {
            assertTrue(t.name, t.live());
            var impl = t.instance.getClass();
            assertTrue("Укажите эффекты инструмента " + t.name,
                impl.getMethod("readOnly").getDeclaringClass() != IMcpTool.class
                || impl.getMethod("destructive").getDeclaringClass() != IMcpTool.class);
            assertFalse(t.name, t.instance.readOnly() && t.instance.destructive());
        }
    }

    /** Бюджет фактического JSON инструмента, включая аннотации и публикуемые поля схемы. */
    private static long toolsListEntryBytes(ToolEntry tool) throws Exception {
        assertTrue(tool.name, tool.live());
        var spec = new ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter(null).adapt(tool.instance);
        return ru.fedukhin.edt.mcp.core.internal.protocol.JsonSchemaExtras.createMapper().writeValueAsBytes(spec.tool()).length;
    }

    /** Формат: {@code name<TAB>sha256<TAB>descriptionChars<TAB>source}; строки с {@code #} — комментарии. */
    private static Map<String, String[]> readGolden(Path file) throws Exception {
        Map<String, String[]> rows = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) {
            return rows;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] c = line.split("\t");
            if (c.length != 4) {
                throw new IllegalStateException("Битая строка golden: " + line);
            }
            rows.put(c[0], new String[] {c[1], c[2], c[3]});
        }
        return rows;
    }

    private static String render(List<ToolEntry> tools, Map<String, String[]> previous) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Сгенерировано scripts/gen-tools-golden.ps1. Не править вручную.\n");
        sb.append("# name\tsha256(canonical inputSchema)\tdescriptionChars\tsource(live|snapshot)\n");
        for (ToolEntry t : tools) {
            String sha;
            String source;
            if (t.live()) {
                sha = ToolRegistryReader.sha256(t.canonicalSchema());
                source = "live";
            } else {
                String[] old = previous.get(t.name);
                sha = old == null ? "unavailable" : old[0];
                source = "snapshot";
            }
            sb.append(t.name).append('\t').append(sha).append('\t').append(t.description().length()).append('\t')
                .append(source).append('\n');
        }
        return sb.toString();
    }

    @Test
    public void registryIsParsedFromAllToolBundles() throws Exception {
        // Страховка самого ратчета: разбор plugin.xml должен находить инструменты и считать их живыми.
        List<ToolEntry> tools = ToolRegistryReader.readAll();
        assertTrue("слишком мало инструментов в реестре: " + tools.size(), tools.size() >= 100);
        long live = tools.stream().filter(ToolEntry::live).count();
        assertEquals("не все инструменты поднимаются в тесте; недоступные: "
            + tools.stream().filter(t -> !t.live()).map(t -> t.name + " [" + t.unavailableReason + "]").toList(),
            tools.size(), live);
    }
}
