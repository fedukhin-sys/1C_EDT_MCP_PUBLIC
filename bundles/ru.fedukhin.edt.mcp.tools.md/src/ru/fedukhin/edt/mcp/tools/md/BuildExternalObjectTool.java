package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import ru.fedukhin.edt.mcp.tools.md.internal.ExternalObjectImporter;
import ru.fedukhin.edt.mcp.tools.md.internal.ExternalObjectComposition;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BuildPrecheck;
import ru.fedukhin.edt.mcp.tools.md.internal.ExternalObjectBuilder;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code build_external_object} — собирает внешний объект проекта external-object
 * в {@code .epf}/{@code .erf}.
 *
 * <p>Args: {@code { project, fqn, outPath, timeoutSeconds?, force? }}
 * <p>Result: {@code { epfPath, fqn, durationMs, warnings[], bypassedMarkers[]? }}
 *
 * <p>{@code force=true} собирает мимо блокеров precheck; обойдённые маркеры перечисляются
 * в {@code bypassedMarkers}, чтобы обход не был молчаливым.
 *
 * <p>Сборку делает штатный сервис EDT ({@code IExternalObjectDumper}) — тот же, что за
 * «Экспортом» в IDE: ИБ, учётку и версию платформы он берёт из приложения, ассоциированного
 * с проектом, поэтому в аргументах их нет.
 *
 * <p>Порядок шагов важен: сначала <b>precheck</b> по EDT-маркерам ({@link BuildPrecheck}),
 * и только потом сборка. Синтаксис BSL не проверяет ни выгрузка, ни платформа, поэтому без
 * precheck сломанный модуль молча оказался бы в готовом файле.
 *
 * <p>Маркеры читаются как есть (как в {@code check_list_markers}), без перезапуска проверок:
 * если валидация в проекте ни разу не отрабатывала, барьер пропустит всё — в этом случае
 * стоит сначала прогнать {@code check_run}.
 */
public final class BuildExternalObjectTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    /** kind → каталог в src/ и расширение результата. */

    private static final int DEFAULT_TIMEOUT_SECONDS = 300;
    private static final int MIN_TIMEOUT_SECONDS     = 30;
    private static final int MAX_TIMEOUT_SECONDS     = 3600;

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final MarkerReader             markerReader;
    private final ExternalObjectBuilder    builder;

    private final Provider<ExternalObjectImporter> importer;
    private final ModelReadiness readiness;

    @Inject
    public BuildExternalObjectTool(MarkerReader markerReader, ExternalObjectBuilder builder, Provider<ExternalObjectImporter> importer,
                                   IBmModelManager bm, IDerivedDataManagerProvider derived) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), markerReader, builder, importer, new ModelReadiness(bm, derived));
    }

    /** Test seam. */
    public BuildExternalObjectTool(Supplier<IWorkspaceRoot> rootSupplier, MarkerReader markerReader,
                                   ExternalObjectBuilder builder) {
        this(rootSupplier, markerReader, builder, null, null);
    }

    public BuildExternalObjectTool(Supplier<IWorkspaceRoot> rootSupplier, MarkerReader markerReader,
                                   ExternalObjectBuilder builder, Provider<ExternalObjectImporter> importer,
                                   ModelReadiness readiness) {
        this.readiness = readiness;
        this.importer = importer;
        this.rootSupplier = rootSupplier;
        this.markerReader = markerReader;
        this.builder      = builder;
    }

    @Override public String name() { return "build_external_object"; }

    @Override public String description() {
        return "Export an external object to .epf/.erf using the parent EDT application. Checks source forms and markers. "
             + "verify=true unpacks the result before replacing outPath. force=true bypasses blocking markers.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> fqnProp = new LinkedHashMap<>();
        fqnProp.put("type", "string");
        fqnProp.put("description", "'ExternalDataProcessor.<Name>' or 'ExternalReport.<Name>'");
        Map<String, Object> timeout = new LinkedHashMap<>();
        timeout.put("type", "integer");
        timeout.put("minimum", MIN_TIMEOUT_SECONDS);
        timeout.put("maximum", MAX_TIMEOUT_SECONDS);
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("project",        ToolProperty.described(str, "EDT workspace project name"));
        props.put("fqn",            fqnProp);
        props.put("outPath",        ToolProperty.described(str, "Output path for the built external object"));
        props.put("timeoutSeconds", ToolProperty.described(timeout, "Overall operation timeout in seconds"));
        props.put("force", Map.of("type", "boolean",
                "description", "Build despite BSL errors. Returns bypassedMarkers. Defaults to false."));
        props.put("verify", Map.of("type", "boolean", "description", "Unpack and compare forms, modules and templates before replacing outPath."));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "fqn", "outPath"));
        schema.put("additionalProperties", false);
        return schema;
    }

    /**
     * Ключ проекта для межпроцессного замка — абсолютный путь, а не имя: в разных
     * рабочих областях могут лежать разные проекты с одинаковым именем.
     */
    static String projectLocationKey(IProject project) {
        org.eclipse.core.runtime.IPath loc = project.getLocation();
        String raw = (loc == null) ? project.getName() : loc.toString();
        return raw.toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String fqn         = requireString(args, "fqn");
        String outPath     = requireString(args, "outPath");
        int timeoutSeconds = optTimeout(args);
        boolean force      = optForce(args);
        Object rawVerify = args.getOrDefault("verify", false);
        if (!(rawVerify instanceof Boolean verify)) throw new ToolException("'verify' must be a boolean");

        int dot = fqn.indexOf('.');
        if (dot <= 0 || dot == fqn.length() - 1) {
            throw new ToolException("fqn must be 'Kind.Name': '" + fqn + "'");
        }
        String kind   = fqn.substring(0, dot);
        String folder = MdFqnResolver.EXTERNAL_FOLDERS.get(kind);
        if (folder == null) {
            throw new ToolException("kind '" + kind + "' is not buildable; supported: "
                    + MdFqnResolver.EXTERNAL_FOLDERS.keySet());
        }

        MdFqnResolver.Resolved owner = MdFqnResolver.parse(fqn);
        if (owner.formName() != null) throw new ToolException("Ожидается FQN внешнего объекта");
        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }
        if (readiness != null) {
            if (!readiness.awaitReady(project, Math.min(20, timeoutSeconds) * 1000L)) {
                throw new ToolException("Модель или проверки проекта " + projectName + " ещё не готовы. "
                    + "Дождитесь modelReady в check_list_markers и повторите сборку");
            }
        } else {
            BmSyncWaiter.refresh(project);
        }

        String objectDir = MdFqnResolver.portable(owner.mdoPath().getParent());
        String mdoPath = MdFqnResolver.portable(owner.mdoPath());
        if (!project.getFile(mdoPath).exists()) {
            throw new ToolException("external object '" + fqn + "' not found: no .mdo at " + mdoPath);
        }

        // Precheck скоупится на каталог собираемой обработки, а не на весь проект: .epf
        // содержит одну обработку, поэтому битый BSL в соседней (external-object проект может
        // держать их десятками) в этот файл не попадёт и блокировать сборку не должен.
        BuildPrecheck.Verdict verdict = BuildPrecheck.of(
                markerReader.read(project, objectDir, null, null, null));
        List<String> bypassed = List.of();
        if (!verdict.blockers().isEmpty()) {
            if (!force) {
                throw new ToolException(blockerMessage(projectName, verdict.blockers()));
            }
            bypassed = verdict.blockers().stream().map(BuildPrecheck::format).toList();
        }

        // Два замка. По проекту — потому что EDT поднимает платформу на связанной
        // с проектом информационной базе, и параллельная сборка из другой инстанции
        // упирается в занятую базу. По выходному файлу — потому что outPath приходит
        // от клиента, а цель заменяется атомарно: две сессии в один путь
        // молча затёрли бы результат друг друга.
        Path outNorm = Path.of(outPath).toAbsolutePath().normalize();
        String projectKey = "extobj:" + projectLocationKey(project);
        String outKey = "out:" + outNorm.toString().toLowerCase(java.util.Locale.ROOT);
        String holder = "build_external_object project=" + projectName + " fqn=" + fqn
                + " pid=" + ProcessHandle.current().pid();

        ExternalObjectBuilder.BuildOutcome outcome;
        // Порядок захвата (проект, затем файл) обязан быть одинаковым везде — иначе клинч.
        try (ru.fedukhin.edt.mcp.core.ipc.InterProcessLock projectLock =
                     ru.fedukhin.edt.mcp.core.ipc.InterProcessLock.acquire(
                             projectKey, holder, java.time.Duration.ofSeconds(timeoutSeconds));
             ru.fedukhin.edt.mcp.core.ipc.InterProcessLock outLock =
                     ru.fedukhin.edt.mcp.core.ipc.InterProcessLock.acquire(
                             outKey, holder, java.time.Duration.ofSeconds(30))) {
            var expected = ExternalObjectComposition.source(project, objectDir, project.getFile(mdoPath), verify);
            var request = new ExternalObjectBuilder.BuildRequest(project, fqn, outNorm, timeoutSeconds);
            outcome = builder.build(request, verify ? part -> {
                try {
                    var restored = importer.get().inspect(
                        new ExternalObjectImporter.ImportRequest(project, part, false, timeoutSeconds), fqn);
                    return expected.verify(restored);
                } catch (LinkageError e) {
                    throw new ToolException("Проверка распаковкой недоступна в этой версии EDT", e);
                }
            } : null);
        } catch (ru.fedukhin.edt.mcp.core.ipc.LockTimeoutException e) {
            throw new ToolException(e.getMessage());
        } catch (java.io.IOException e) {
            throw new ToolException("не удалось взять замок сборки: " + e.getMessage(), e);
        }

        List<String> warnings = new ArrayList<>(verdict.warnings());
        warnings.addAll(outcome.warnings());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("epfPath",    outcome.epfPath().toString());
        result.put("fqn",        fqn);
        result.put("durationMs", outcome.durationMs());
        result.put("sizeBytes", outcome.sizeBytes());
        result.put("modifiedAt", outcome.modifiedAt().toString());
        result.put("sha256", outcome.sha256());
        if (outcome.composition() != null) result.put("composition", outcome.composition());
        result.put("warnings",   List.copyOf(warnings));
        if (!bypassed.isEmpty()) result.put("bypassedMarkers", bypassed);
        return result;
    }

    private static String blockerMessage(String projectName, List<CheckMarker> blockers) {
        StringBuilder sb = new StringBuilder("precheck failed: project '").append(projectName)
                .append("' has ").append(blockers.size())
                .append(" blocking marker(s); the build would silently pack broken code into the "
                        + "output file:");
        for (CheckMarker m : blockers) {
            sb.append("\n  - ").append(BuildPrecheck.format(m));
        }
        return sb.append("\nFix them (full list: check_list_markers) and retry, or pass force=true to build anyway.").toString();
    }

    private static boolean optForce(Map<String, Object> args) throws ToolException {
        Object v = args.get("force");
        if (v == null) return false;
        if (!(v instanceof Boolean b)) throw new ToolException("'force' must be a boolean");
        return b;
    }

    private static int optTimeout(Map<String, Object> args) throws ToolException {
        Object v = args.get("timeoutSeconds");
        if (v == null) return DEFAULT_TIMEOUT_SECONDS;
        if (!(v instanceof Number n)) {
            throw new ToolException("'timeoutSeconds' must be a number");
        }
        int seconds = n.intValue();
        if (seconds < MIN_TIMEOUT_SECONDS || seconds > MAX_TIMEOUT_SECONDS) {
            throw new ToolException("'timeoutSeconds' must be within ["
                    + MIN_TIMEOUT_SECONDS + ", " + MAX_TIMEOUT_SECONDS + "]");
        }
        return seconds;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
