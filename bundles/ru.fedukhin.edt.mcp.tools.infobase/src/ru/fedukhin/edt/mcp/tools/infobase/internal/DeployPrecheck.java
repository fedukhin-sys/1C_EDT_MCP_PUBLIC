package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerClassifier;
import ru.fedukhin.edt.mcp.tools.quality.internal.ProjectBslLint;
import ru.fedukhin.edt.mcp.tools.quality.internal.MdTypeNames;

/**
 * Предпроверка деплоя: в базу и проект ничего не пишет. Порядок: {@code refreshLocal} с пределом, ожидание модели, поток
 * синхронизации, режим загрузки, висячие ссылки, маркеры. Идёт в потоке вызова до замка базы, каждое ожидание с пределом: не дождались —
 * предупреждение, а не отказ.
 *
 * <p>Решение по маркеру берётся из {@link MarkerClassifier.Classified#deploy()}: {@code blocksCompile} значит «блокирует
 * хотя бы одну операцию» и для деплоя шире нужного. Отказ по компиляции только у расширений (chk.B1): на типовых
 * конфигурациях EDT даёт ложные ошибки, и первый релиз там предупреждает.
 *
 * <p>{@code skipPrecheck} снимает отказ по висячим ссылкам и маркерам, но они перечисляются в предупреждениях. Полную
 * загрузку основной конфигурации он не разрешает: у неё свой флаг {@code allowFullLoad}.
 */
public class DeployPrecheck {

    /** Предел {@code refreshLocal}. Дольше не держим поток вызова: задание под замком обновит проект ещё раз. */
    static final long REFRESH_LIMIT_MS = 30_000L;
    /** Предел ожидания модели и проверок. Дольше ждёт уже само задание, под замком. */
    static final long MODEL_WAIT_MS = 60_000L;
    public static final int DEFAULT_BUSY_WAIT_SECONDS = 15;
    static final long MARKERS_LIMIT_MS = 60_000L;
    /** Предел обхода {@code .mdo}: у типовой конфигурации их тысячи. */
    static final long MDO_SCAN_LIMIT_MS = 20_000L;
    private static final int MAX_LISTED = 20;
    private static final String CONFIGURATION_MDO = "src/Configuration/Configuration.mdo";

    public enum LoadMode {
        INCREMENTAL, FULL, UNKNOWN;

        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public record DeployOptions(DeployMode mode, boolean allowFullLoad, boolean skipPrecheck) {}

    /**
     * @param mode режим загрузки
     * @param refusal отказ по нему; {@code skipPrecheck} его не снимает. {@code null} — деплой идёт
     */
    public record LoadCheck(LoadMode mode, String refusal) {}

    /**
     * @param loadMode какой будет загрузка
     * @param blockers маркеры, блокирующие деплой
     * @param warnings что не помешало
     * @param danglingRefs строки {@code .mdo} со ссылкой на то, чего нет
     * @param fullLoadRefusal отказ по режиму загрузки ({@link LoadCheck#refusal()}); {@code skipPrecheck} его не снимает
     * @param refuseDangling висячие ссылки дают отказ: нет {@code skipPrecheck}
     * @param refuseMarkers маркеры дают отказ: не основная конфигурация и нет {@code skipPrecheck}
     * @param changedResources что увидел {@code refreshLocal} предпроверки: следующий рефреш этого уже не покажет
     */
    public record Report(LoadMode loadMode, List<CheckMarker> blockers, List<String> warnings,
                         List<String> danglingRefs, String fullLoadRefusal, boolean refuseDangling,
                         boolean refuseMarkers, List<String> changedResources, Map<String, Object> lint,
                         ModelLagCheck.Result modelLag, boolean refuseModelLag) {

        public Report(LoadMode loadMode, List<CheckMarker> blockers, List<String> warnings,
                List<String> danglingRefs, String fullLoadRefusal, boolean refuseDangling,
                boolean refuseMarkers, List<String> changedResources, Map<String, Object> lint) {
            this(loadMode, blockers, warnings, danglingRefs, fullLoadRefusal, refuseDangling,
                refuseMarkers, changedResources, lint, null, false);
        }

        public Report(LoadMode loadMode, List<CheckMarker> blockers, List<String> warnings,
                List<String> danglingRefs, String fullLoadRefusal, boolean refuseDangling,
                boolean refuseMarkers, List<String> changedResources) {
            this(loadMode, blockers, warnings, danglingRefs, fullLoadRefusal, refuseDangling,
                refuseMarkers, changedResources, Map.of());
        }

        public boolean refused() {
            return refusal() != null;
        }

        /** Текст отказа; {@code null} — деплой идёт. */
        public String refusal() {
            if (fullLoadRefusal != null) return fullLoadRefusal;
            if (!refuseDangling && !refuseMarkers && !refuseModelLag) return null;
            StringBuilder text = new StringBuilder("deploy refused by precheck, nothing was loaded.");
            if (refuseModelLag) {
                text.append("\nМодули BSL на диске расходятся с моделью EDT: ").append(modelLag.count());
                listInto(text, modelLag.paths());
            }
            if (refuseDangling) {
                text.append("\nDangling references in .mdo (").append(danglingRefs.size()).append("):");
                listInto(text, danglingRefs);
            }
            if (refuseMarkers) {
                text.append("\nMarkers blocking deploy (").append(blockers.size()).append("):");
                List<String> lines = new ArrayList<>();
                for (CheckMarker marker : blockers) lines.add(describe(marker));
                listInto(text, lines);
            }
            text.append("\nFix them and repeat. If a marker is out of date, run check_run. "
                + "To deploy anyway: skipPrecheck=true");
            return text.toString();
        }

        /** Поле {@code precheck} ответа. */
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("loadMode", loadMode.wire());
            out.put("compileBlockers", blockers.size());
            out.putAll(lint);
            if (modelLag != null) modelLag.addTo(out);
            out.put("warnings", warnings);
            if (!danglingRefs.isEmpty()) out.put("danglingRefs", danglingRefs);
            return out;
        }

        private static void listInto(StringBuilder text, List<String> lines) {
            for (int i = 0; i < lines.size() && i < MAX_LISTED; i++) text.append("\n- ").append(lines.get(i));
            if (lines.size() > MAX_LISTED) text.append("\n- and ").append(lines.size() - MAX_LISTED).append(" more");
        }
    }

    /** Что предпроверка спрашивает у EDT; тестам — подставное. */
    public interface Sources {
        /** @return {@code null} — тип неизвестен: EDT ещё не загрузила проект */
        Boolean isExtension(IProject project);

        /** {@code refreshLocal} с пределом. Что не уложилось, пишется в {@code warnings}. @return изменённые файлы */
        List<String> refresh(IProject project, List<String> warnings);

        /** @return {@code null} — модель и проверки готовы, иначе причина */
        String awaitModel(IProject project);

        /** @return {@code null} — синхронизации с базой нет, иначе причина */
        String awaitFlow(InfobaseReference infobase, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max);

        EdtSyncSnapshot.Previous previous(IProject project, InfobaseReference infobase);

        List<CheckMarker> markers(IProject project);

        default DataLossPlan.Check dataLoss(IProject project, InfobaseReference infobase) throws Exception {
            return DataLossPlan.Check.unavailable("Снимок синхронизации недоступен");
        }

        default ModelLagCheck.Result modelLag(IProject project) { return null; }

        default List<String> roleWarnings(IProject project, Set<String> registered) { return List.of(); }
    }

    private final Sources sources;

    @Inject
    public DeployPrecheck(IBmModelManager models, IV8ProjectManager projects, SyncV2 syncV2, SyncStateProbe probe) {
        this(new EdtSources(models, projects, syncV2, probe));
    }

    public DeployPrecheck(Sources sources) {
        this.sources = sources;
    }

    public String awaitNoActiveFlow(InfobaseReference ref, org.eclipse.core.runtime.IProgressMonitor monitor, int seconds) {
        return sources.awaitFlow(ref, monitor, Duration.ofSeconds(seconds));
    }

    public DataLossPlan.Check dataLoss(IProject project, InfobaseReference ref) {
        try {
            return ru.fedukhin.edt.mcp.core.api.Bounded.call(() -> sources.dataLoss(project, ref),
                java.time.Instant.now().plusSeconds(25), "deploy_project: сравнение UUID");
        } catch (Exception | LinkageError failure) {
            return DataLossPlan.Check.unavailable("Сравнение со снимком недоступно: " + McpJobs.describe(failure));
        }
    }

    /** Один вызов EDT может применить изменения конфигурации и нескольких расширений. */
    public DataLossPlan.Check dataLossFor(List<IProject> loaded, InfobaseReference ref) {
        var losses = new ArrayList<DataLossPlan.Loss>();
        var missing = new ArrayList<String>();
        for (var project : loaded) {
            var check = dataLoss(project, ref);
            for (var loss : check.losses()) {
                losses.add(new DataLossPlan.Loss(loss.fqn(), loss.kind(), project.getName()));
            }
            if (!"compared".equals(check.status())) missing.add(project.getName() + ": " + check.note());
        }
        String note = "Сверены UUID со снимками последней синхронизации. Сужение типов и внешние изменения базы не определяются.";
        if (!missing.isEmpty()) note += " Сравнение недоступно для " + String.join(", ", missing);
        return new DataLossPlan.Check(missing.isEmpty() ? "compared" : "notCompared", losses, note);
    }

    public Report run(IProject project, InfobaseReference infobase, DeployOptions options) {
        List<String> warnings = new ArrayList<>();
        Boolean extension = extension(project, warnings);

        List<String> changed = refresh(project, warnings);
        note(warnings, "model", () -> sources.awaitModel(project));
        note(warnings, "sync flow", () -> sources.awaitFlow(infobase, null, Duration.ZERO));

        Path root = rootOf(project);
        warnRuntimeMismatch(root, infobase, warnings);
        ConfigurationMdo configuration = ConfigurationMdo.read(root, warnings);
        LoadCheck load = evaluate(project, infobase, options, extension, configuration, warnings);
        if (load.mode() == LoadMode.FULL && options.mode() != DeployMode.FULL && Boolean.TRUE.equals(extension)) {
            warnings.add("full load of the extension: normal for a new extension");
        }

        List<String> dangling = new ArrayList<>();
        if (root != null) {
            try {
                configuration.danglingInto(root, dangling);
                MdoScan.scan(root, dangling, warnings);
            } catch (RuntimeException e) {
                warnings.add("references in .mdo not checked completely: " + McpJobs.describe(e));
            }
        }

        if (Boolean.TRUE.equals(extension)) {
            try {
                warnings.addAll(sources.roleWarnings(project, configuration.registered()));
            } catch (RuntimeException | LinkageError e) {
                warnings.add("Не удалось проверить права новых объектов расширения: " + McpJobs.describe(e));
            }
        }
        List<CheckMarker> blockers = new ArrayList<>();
        try {
            triage(sources.markers(project), blockers, warnings);
        } catch (RuntimeException | LinkageError e) {
            warnings.add("markers not read, compile errors not checked: " + McpJobs.describe(e));
        }

        if (Boolean.FALSE.equals(extension) && !blockers.isEmpty()) {
            warnings.add(blockers.size() + " marker(s) would block an extension; for a configuration project this is "
                + "only a warning: " + firstOf(blockers));
        }
        if (options.skipPrecheck() && (!blockers.isEmpty() || !dangling.isEmpty())) {
            warnings.add("skipPrecheck=true, deploying despite: " + blockers.size() + " blocking marker(s), "
                + dangling.size() + " dangling reference(s)"
                + (blockers.isEmpty() ? "" : ": " + firstOf(blockers))
                + (dangling.isEmpty() ? "" : "; " + String.join("; ", first(dangling))));
        }
        String prefix = "/" + project.getName() + "/";
        List<String> changedModules = changed.stream().filter(s -> s.startsWith(prefix))
            .map(s -> s.substring(prefix.length())).filter(ProjectBslLint::isModule).toList();
        var lint = ProjectBslLint.scan(project, changedModules, "project", java.time.Instant.now().plusSeconds(3));
        ModelLagCheck.Result lag = sources.modelLag(project);
        if (lag != null && lag.warning() != null) warnings.add("Проверка файлов BSL неполна: " + lag.warning());
        boolean lagging = lag != null && lag.count() > 0;
        if (lagging && options.skipPrecheck()) {
            warnings.add("skipPrecheck=true: подписи модели EDT расходятся с файлами BSL (" + lag.count() + ")");
        }
        return new Report(load.mode(), blockers, warnings, dangling, load.refusal(),
            !options.skipPrecheck() && !dangling.isEmpty(),
            // Отказ снимает только точно основная конфигурация: неизвестный тип проверку не обходит.
            !options.skipPrecheck() && !Boolean.FALSE.equals(extension) && !blockers.isEmpty(), changed, lint, lag, lagging && !options.skipPrecheck());
    }

    /**
     * Повторное вычисление режима под замком базы, прямо перед обновлением: за время ожиданий UUID проекта или снимок
     * могли смениться. Только чтение.
     */
    public LoadCheck recheckLoadMode(IProject project, InfobaseReference infobase, DeployOptions options) {
        List<String> ignored = new ArrayList<>();
        return evaluate(project, infobase, options, extension(project, ignored),
            ConfigurationMdo.read(rootOf(project), ignored), ignored);
    }

    /** @return {@code null} — тип неизвестен, с предупреждением: отказы по типу тогда как у не-конфигурации */
    private Boolean extension(IProject project, List<String> warnings) {
        try {
            Boolean extension = sources.isExtension(project);
            if (extension == null) warnings.add("project type not determined: EDT has not loaded it as a 1C project");
            return extension;
        } catch (RuntimeException | LinkageError e) {
            warnings.add("project type not determined: " + McpJobs.describe(e));
            return null;
        }
    }

    private List<String> refresh(IProject project, List<String> warnings) {
        try {
            return sources.refresh(project, warnings);
        } catch (RuntimeException | LinkageError e) {
            warnings.add("refreshLocal failed, edits outside EDT may be missed: " + McpJobs.describe(e));
            return List.of();
        }
    }

    private EdtSyncSnapshot.Previous previous(IProject project, InfobaseReference infobase) {
        try {
            return sources.previous(project, infobase);
        } catch (RuntimeException | LinkageError e) {
            return EdtSyncSnapshot.Previous.failed(McpJobs.describe(e));
        }
    }

    /**
     * Режим загрузки и отказ по нему. Без отказа {@code UNKNOWN} только там, где API нет совсем (старая ветка EDT): иначе
     * деплой был бы там невозможен. Временный сбой и отсутствие UUID у проекта, который не расширение, — отказ без
     * {@code allowFullLoad}: неизвестный режим может оказаться полной загрузкой.
     */
    private LoadCheck evaluate(IProject project, InfobaseReference infobase, DeployOptions options, Boolean extension,
                               ConfigurationMdo configuration, List<String> warnings) {
        EdtSyncSnapshot.Previous previous = previous(project, infobase);
        LoadMode mode = loadMode(options, configuration, previous, warnings);
        if (options.mode() == DeployMode.FULL || options.allowFullLoad() || Boolean.TRUE.equals(extension)) {
            return new LoadCheck(mode, null);
        }
        if (mode == LoadMode.FULL) {
            String who = Boolean.FALSE.equals(extension) ? "is a configuration project" : "is not known to be an extension";
            return new LoadCheck(mode, "deploy refused: project '" + project.getName() + "' " + who + " and this deploy "
                + "would be a FULL load of the configuration into infobase '" + infobase.getName()
                + "' (project Configuration UUID " + configuration.uuid() + ", sync snapshot "
                + (previous.uuid() == null ? "has no record" : previous.uuid()) + "). A full load replaces the "
                + "whole configuration, takes hours on a standard one and removes it from support. Nothing was "
                + "loaded. If it is intended and the infobase is a test one, repeat with allowFullLoad: true");
        }
        if (mode == LoadMode.UNKNOWN && previous.status() != EdtSyncSnapshot.PreviousStatus.UNAVAILABLE) {
            String reason = previous.reason() != null ? previous.reason() : "no Configuration UUID in " + CONFIGURATION_MDO;
            return new LoadCheck(mode, "deploy refused: режим загрузки не определён (" + reason + "), а это может быть "
                + "полная загрузка конфигурации. Ничего не загружено. Повторите позже или передайте allowFullLoad: true");
        }
        return new LoadCheck(mode, null);
    }

    /** Правило {@code UpdateInfobaseFlow.start}: UUID проекта не равен записанному в снимке — полная загрузка. */
    private static LoadMode loadMode(DeployOptions options, ConfigurationMdo configuration,
                                     EdtSyncSnapshot.Previous previous, List<String> warnings) {
        if (options.mode() == DeployMode.FULL) return LoadMode.FULL;
        switch (previous.status()) {
            case UNAVAILABLE:
            case FAILED:
                warnings.add("load mode not determined: " + previous.reason());
                return LoadMode.UNKNOWN;
            case NONE:
                return LoadMode.FULL;
            default:
                if (configuration.uuid() == null) {
                    warnings.add("load mode not determined: no Configuration UUID in " + CONFIGURATION_MDO);
                    return LoadMode.UNKNOWN;
                }
                return configuration.uuid().equalsIgnoreCase(previous.uuid()) ? LoadMode.INCREMENTAL : LoadMode.FULL;
        }
    }

    private static void triage(List<CheckMarker> markers, List<CheckMarker> blockers, List<String> warnings) {
        List<String> strong = new ArrayList<>();
        Map<String, Integer> weak = new LinkedHashMap<>();
        for (CheckMarker marker : markers) {
            MarkerClassifier.Classified c = MarkerClassifier.classify(marker);
            switch (c.deploy()) {
                case BLOCK -> blockers.add(marker);
                case STRONG_WARN -> strong.add(describe(marker));
                case WARN -> weak.merge(c.category().wire(), 1, Integer::sum);
                default -> { /* SKIP: качество кода, деплою не важно */ }
            }
        }
        if (!strong.isEmpty()) {
            warnings.add(strong.size() + " marker(s) to look at before deploy: " + String.join("; ", first(strong)));
        }
        if (!weak.isEmpty()) warnings.add("other markers by category: " + weak);
    }

    private static String firstOf(List<CheckMarker> markers) {
        List<String> lines = new ArrayList<>();
        for (CheckMarker marker : markers) lines.add(describe(marker));
        return String.join("; ", first(lines));
    }

    private static List<String> first(List<String> lines) {
        return lines.size() <= 5 ? lines : lines.subList(0, 5);
    }

    private static String describe(CheckMarker marker) {
        return marker.path() + ":" + marker.line() + " [" + MarkerClassifier.classify(marker).category().wire() + "] "
            + marker.message() + (marker.stale() ? " (stale)" : "")
            + (MarkerClassifier.note(marker) == null ? "" : " — " + MarkerClassifier.note(marker));
    }

    private static void note(List<String> warnings, String what, Supplier<String> wait) {
        try {
            String reason = wait.get();
            if (reason != null) warnings.add(what + " not ready, the check may be out of date: " + reason);
        } catch (RuntimeException | LinkageError e) {
            warnings.add(what + " not ready, the check may be out of date: " + McpJobs.describe(e));
        }
    }

    private static void warnRuntimeMismatch(Path root, InfobaseReference ref, List<String> warnings) {
        if (root == null || ref == null) return;
        Path pmf = root.resolve("DT-INF/PROJECT.PMF");
        if (!Files.isRegularFile(pmf)) return;
        try {
            String runtime = ref.getVersion();
            if (runtime == null || runtime.isBlank()) runtime = ref.getDefaultVersion();
            if (runtime == null || !runtime.matches("[0-9]+(?:\\.[0-9]+){2,3}")) return;
            String model = ru.fedukhin.edt.mcp.core.api.PmfEditor.read(Files.readAllBytes(pmf)).version();
            if (!runtime.equals(model) && !runtime.startsWith(model + ".")) {
                warnings.add("Runtime-Version проекта " + model + " отличается от версии платформы базы " + runtime);
            }
        } catch (IOException | IllegalArgumentException e) {
            warnings.add("Не удалось проверить Runtime-Version: " + e.getMessage());
        }
    }

    private static Path rootOf(IProject project) {
        IPath location = project.getLocation();
        return location == null ? null : location.toFile().toPath();
    }

    /** Виды объектов вне {@link MdTypeNames}, которые встречаются в {@code Configuration.mdo}. */
    private static final Map<String, String> EXTRA_FOLDERS = Map.of(
        "CommandGroup", "CommandGroups",
        "StyleItem", "StyleItems",
        "Style", "Styles",
        "Sequence", "Sequences",
        "FilterCriterion", "FilterCriteria",
        "SettingsStorage", "SettingsStorages",
        "ExternalDataSource", "ExternalDataSources",
        "WSReference", "WSReferences");

    private static Optional<String> folderOf(String kind) {
        String extra = EXTRA_FOLDERS.get(kind);
        if (extra != null) return Optional.of(extra);
        return MdTypeNames.find(kind).filter(k -> k.english().equals(kind)).map(MdTypeNames.Kind::folder);
    }

    /** Корень {@code Configuration.mdo}: UUID и прямые ссылки на объекты. */
    private record ConfigurationMdo(String uuid, List<String[]> refs) {

        private static final Pattern REF = Pattern.compile("(?U)^([A-Za-z]+)\\.([^.\\s]+)$");

        static ConfigurationMdo read(Path root, List<String> warnings) {
            if (root == null) {
                warnings.add("project location unknown: " + CONFIGURATION_MDO + " not checked");
                return new ConfigurationMdo(null, List.of());
            }
            Path file = root.resolve(CONFIGURATION_MDO);
            if (!Files.isRegularFile(file)) {
                warnings.add(CONFIGURATION_MDO + " not found: load mode and references not checked");
                return new ConfigurationMdo(null, List.of());
            }
            try {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setNamespaceAware(true);
                Element top = factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(Files.readAllBytes(file))).getDocumentElement();
                List<String[]> refs = new ArrayList<>();
                for (Node n = top.getFirstChild(); n != null; n = n.getNextSibling()) {
                    if (n.getNodeType() != Node.ELEMENT_NODE) continue;
                    if (n.getFirstChild() == null || n.getFirstChild() != n.getLastChild()
                        || n.getFirstChild().getNodeType() != Node.TEXT_NODE) continue;
                    refs.add(new String[] {n.getLocalName(), n.getTextContent().trim()});
                }
                String uuid = top.getAttribute("uuid");
                return new ConfigurationMdo(uuid.isBlank() ? null : uuid, refs);
            } catch (IOException | ParserConfigurationException | SAXException e) {
                warnings.add(CONFIGURATION_MDO + " not read: " + McpJobs.describe(e));
                return new ConfigurationMdo(null, List.of());
            }
        }

        Set<String> registered() {
            Set<String> result = new LinkedHashSet<>();
            for (String[] ref : refs) {
                Matcher match = REF.matcher(ref[1]);
                if (match.matches() && folderOf(match.group(1)).filter(ref[0]::equalsIgnoreCase).isPresent()) {
                    result.add(ref[1]);
                }
            }
            return result;
        }

        void danglingInto(Path root, List<String> out) {
            for (String[] ref : refs) {
                Matcher m = REF.matcher(ref[1]);
                if (!m.matches()) continue;
                Optional<String> folder = folderOf(m.group(1));
                if (folder.isEmpty()) continue;
                String directory = "src/" + folder.get() + "/" + m.group(2);
                if (!Files.isDirectory(root.resolve(directory))) {
                    out.add(CONFIGURATION_MDO + ": <" + ref[0] + ">" + ref[1] + "</" + ref[0] + ">: no " + directory);
                }
            }
        }
    }

    /** Дешёвый обход {@code src/<Вид>/<Имя>/<Имя>.mdo}: висячая форма по умолчанию (A41), составная строка без длины (A35). */
    private static final class MdoScan {

        private static final Pattern DEFAULT_FORM = Pattern.compile("(?U)<(default\\w*Form)>\\s*([^<\\s]+)\\s*</");
        private static final Pattern TYPE_BLOCK = Pattern.compile("(?s)<type>(.*?)</type>");
        private static final Pattern TYPES = Pattern.compile("<types>");
        private static final Pattern POSITIVE_LENGTH = Pattern.compile("<length>\\s*[1-9]");
        /**
         * У заимствованного объекта ссылка ведёт в основную конфигурацию, а самой формы в расширении нет: это норма.
         */
        private static final String ADOPTED = "<objectBelonging>Adopted</objectBelonging>";

        static void scan(Path root, List<String> dangling, List<String> warnings) {
            Path src = root.resolve("src");
            if (!Files.isDirectory(src)) return;
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(MDO_SCAN_LIMIT_MS);
            List<String> compound = new ArrayList<>();
            try (DirectoryStream<Path> kinds = Files.newDirectoryStream(src, Files::isDirectory)) {
                for (Path kind : kinds) {
                    try (DirectoryStream<Path> objects = Files.newDirectoryStream(kind, Files::isDirectory)) {
                        for (Path object : objects) {
                            if (System.nanoTime() > deadline) {
                                warnings.add(".mdo scan stopped after " + MDO_SCAN_LIMIT_MS / 1000
                                    + " s: not all default forms and string types were checked");
                                report(compound, warnings);
                                return;
                            }
                            Path mdo = object.resolve(object.getFileName() + ".mdo");
                            if (Files.isRegularFile(mdo)) inspect(root, mdo, dangling, compound);
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                warnings.add(".mdo scan failed: " + McpJobs.describe(e));
            }
            report(compound, warnings);
        }

        private static void report(List<String> compound, List<String> warnings) {
            if (compound.isEmpty()) return;
            warnings.add("composite type with String without length in " + compound.size() + " file(s), the platform "
                + "may reject it on load: " + String.join(", ", first(compound)));
        }

        private static void inspect(Path root, Path mdo, List<String> dangling, List<String> compound)
                throws IOException {
            String text = new String(Files.readAllBytes(mdo), StandardCharsets.UTF_8);
            if (text.contains(ADOPTED)) return;
            String relative = root.relativize(mdo).toString().replace('\\', '/');
            Matcher form = DEFAULT_FORM.matcher(text);
            while (form.find()) {
                if (!formExists(root, mdo, text, form.group(2))) {
                    dangling.add(relative + ": <" + form.group(1) + ">" + form.group(2) + "</" + form.group(1)
                        + ">: no such form");
                }
            }
            Matcher type = TYPE_BLOCK.matcher(text);
            while (type.find()) {
                String block = type.group(1);
                if (block.contains("<types>String</types>") && count(block) > 1
                    && !POSITIVE_LENGTH.matcher(block).find()) {
                    compound.add(relative);
                    break;
                }
            }
        }

        private static int count(String block) {
            int n = 0;
            Matcher m = TYPES.matcher(block);
            while (m.find()) n++;
            return n;
        }

        /**
         * {@code CommonForm.X} или {@code Catalog.Y.Form.X}: каталог формы либо её запись {@code <forms>} в {@code .mdo}
         * владельца. Форму незнакомого вида не судим: ложный отказ хуже пропуска.
         */
        private static boolean formExists(Path root, Path mdo, String text, String value) throws IOException {
            String[] parts = value.split("\\.");
            if (parts.length == 2) {
                Optional<String> folder = folderOf(parts[0]);
                return folder.isEmpty() || Files.isDirectory(root.resolve("src").resolve(folder.get()).resolve(parts[1]));
            }
            if (parts.length != 4 || !"Form".equals(parts[2])) return true;
            Optional<String> folder = folderOf(parts[0]);
            if (folder.isEmpty()) return true;
            Path owner = root.resolve("src").resolve(folder.get()).resolve(parts[1]);
            if (Files.isDirectory(owner.resolve("Forms").resolve(parts[3]))) return true;
            Path ownerMdo = owner.resolve(parts[1] + ".mdo");
            String ownerText = ownerMdo.equals(mdo) ? text
                : Files.isRegularFile(ownerMdo) ? new String(Files.readAllBytes(ownerMdo), StandardCharsets.UTF_8) : "";
            return Pattern.compile("(?sU)<forms\\b[^>]*>(?:(?!</forms>).)*?<name>" + Pattern.quote(parts[3]) + "</name>")
                .matcher(ownerText).find();
        }
    }

    /** Боевые источники. Маркеры и готовность — лениво ({@link DeployMarkers}), см. там почему. */
    private static final class EdtSources implements Sources {
        private final IBmModelManager models;
        private final IV8ProjectManager projects;
        private final SyncV2 syncV2;
        private final SyncStateProbe probe;
        private volatile DeployMarkers markers;

        EdtSources(IBmModelManager models, IV8ProjectManager projects, SyncV2 syncV2, SyncStateProbe probe) {
            this.probe = probe;
            this.models = models;
            this.projects = projects;
            this.syncV2 = syncV2;
        }

        @Override public DataLossPlan.Check dataLoss(IProject project, InfobaseReference ref) throws Exception {
            var v8 = projects.getProject(project);
            if (v8 == null) return DataLossPlan.Check.unavailable("EDT ещё не загрузила проект");
            var owner = v8 instanceof IExtensionProject extension ? extension.getParentProject() : project;
            if (owner == null) return DataLossPlan.Check.unavailable("Неизвестна основная конфигурация расширения");
            var entries = DataLossPlan.read(syncV2.dataLossBaseline(owner, project, ref));
            var provider = com._1c.g5.wiring.ServiceAccess.get(com._1c.g5.v8.dt.core.platform.IConfigurationProvider.class);
            var losses = models.executeReadOnlyTask(project, txn -> {
                var literal = txn.getTopObjectByFqn("Configuration");
                var cfg = literal instanceof com._1c.g5.v8.dt.metadata.mdclass.Configuration value ? value : null;
                if (cfg == null && provider != null) {
                    var global = provider.getConfiguration(project);
                    if (global != null) cfg = txn.toTransactionObject(global);
                }
                return DataLossPlan.compare(entries,cfg);
            });
            return new DataLossPlan.Check("compared",losses,
                "Сверены UUID со снимком последней синхронизации. Сужение типов и внешние изменения базы не определяются.");
        }

        @Override public ModelLagCheck.Result modelLag(IProject project) {
            return ModelLagCheck.inspect(project, probe.currentSignatures(project), MAX_LISTED);
        }

        private DeployMarkers markers() {
            DeployMarkers local = markers;
            if (local == null) {
                local = new DeployMarkers(models);
                markers = local;
            }
            return local;
        }

        @Override public List<String> roleWarnings(IProject project, Set<String> registered) {
            if (registered.isEmpty()) return List.of();
            var rights = com._1c.g5.wiring.ServiceAccess.get(com._1c.g5.v8.dt.rights.IRightInfosService.class);
            if (rights == null) return List.of("EDT не предоставил сервис прав объектов");
            long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            return models.executeReadOnlyTask(project,
                    (com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask<List<String>>) tx ->
                    ExtensionRoleCoverage.warnings(registered, tx::getTopObjectByFqn,
                            object -> rights.getRights(object).stream().map(r -> r.getName()).collect(java.util.stream.Collectors.toSet()), deadline));
        }

        @Override public Boolean isExtension(IProject project) {
            Object v8 = projects.getProject(project);
            return v8 == null ? null : Boolean.valueOf(v8 instanceof IExtensionProject);
        }

        @Override public List<String> refresh(IProject project, List<String> warnings) {
            try {
                return ProjectRefresh.run(project, new NullProgressMonitor() {
                    @Override public boolean isCanceled() {
                        return super.isCanceled() || Thread.currentThread().isInterrupted();
                    }
                }, REFRESH_LIMIT_MS, warnings);
            } catch (CoreException e) {
                warnings.add("refreshLocal failed, edits outside EDT may be missed: " + e.getMessage());
                return List.of();
            }
        }

        @Override public String awaitModel(IProject project) {
            return markers().awaitReady(project, MODEL_WAIT_MS);
        }

        @Override public String awaitFlow(InfobaseReference infobase, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max) {
            return syncV2.awaitNoActiveFlow(infobase, monitor, max);
        }

        @Override public EdtSyncSnapshot.Previous previous(IProject project, InfobaseReference infobase) {
            return syncV2.previousConfiguration(project, infobase);
        }

        @Override public List<CheckMarker> markers(IProject project) {
            return markers().read(project, MARKERS_LIMIT_MS);
        }
    }
}
