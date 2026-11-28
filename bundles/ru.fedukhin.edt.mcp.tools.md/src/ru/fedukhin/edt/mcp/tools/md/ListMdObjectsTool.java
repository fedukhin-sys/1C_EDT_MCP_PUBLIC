package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import ru.fedukhin.edt.mcp.tools.md.internal.ExternalObjectFiles;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BmReadiness;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectKind;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;

/**
 * {@code list_md_objects} — list top-level MdObjects in a project,
 * optionally filtered by kind.
 *
 * <p>Result: {@code { "objects": [ { "kind", "name", "fqn" } ] }}
 *
 * <p>Resolves Configuration root via Spike 8 two-path strategy
 * (literal FQN "Configuration" → IConfigurationProvider fallback).
 * Uses {@code executeReadOnlyTask} for a read-only BM transaction.
 *
 * <p>Проекты внешних объектов Configuration root не имеют вовсе — они перечисляются файловым
 * сканом {@code src/ExternalDataProcessors|ExternalReports}.
 */
public final class ListMdObjectsTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final IBmModelManager         bmModelManager;
    private final IConfigurationProvider  cfgProvider;
    private final MdObjectRegistry        registry;
    /** Тип проекта по EDT: у пустого проекта внешних объектов нет папок, по которым его узнаёт файловый скан. */
    private final Predicate<IProject>     externalProject;

    @Inject
    public ListMdObjectsTool(IBmModelManager bm, IConfigurationProvider cfgProvider,
                             MdObjectRegistry registry, IV8ProjectManager projects) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), bm, cfgProvider, registry,
            ExternalObjectFiles.externalType(projects));
    }

    /** Test seam. */
    public ListMdObjectsTool(Supplier<IWorkspaceRoot> rootSupplier,
                             IBmModelManager bm,
                             IConfigurationProvider cfgProvider,
                             MdObjectRegistry registry) {
        this(rootSupplier, bm, cfgProvider, registry, p -> false);
    }

    public ListMdObjectsTool(Supplier<IWorkspaceRoot> rootSupplier, IBmModelManager bm,
                             IConfigurationProvider cfgProvider, MdObjectRegistry registry,
                             Predicate<IProject> externalProject) {
        this.rootSupplier    = rootSupplier;
        this.bmModelManager  = bm;
        this.cfgProvider     = cfgProvider;
        this.registry        = registry;
        this.externalProject = externalProject;
    }

    @Override public String name()        { return "list_md_objects"; }
    @Override public String description() {
        return "List MdObjects in a project, optionally filtered by kind (case-insensitive; an unknown kind "
             + "is refused with the list of valid ones) and textFilter (case-insensitive substring of the "
             + "name or the synonym)";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> strType = new LinkedHashMap<>();
        strType.put("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", ToolProperty.described(new LinkedHashMap<>(strType), "EDT workspace project name"));
        properties.put("kind",    ToolProperty.described(new LinkedHashMap<>(strType), "Metadata object kind"));
        properties.put("textFilter", ToolProperty.described(new LinkedHashMap<>(strType),
            "Case-insensitive substring of name or synonym"));
        Paging.addSchema(properties);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String rawKind     = (args.get("kind") instanceof String s && !s.isEmpty()) ? s : null;
        String textFilter  = (args.get("textFilter") instanceof String t && !t.isBlank())
                ? t.trim().toLowerCase(Locale.ROOT) : null;

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        // Проекты внешних объектов не имеют Configuration root — BM-маршрут на них падал
        // с «cannot resolve Configuration root». Перечисляем их файловым сканом.
        // Без проверки типа пустой проект внешних объектов шёл по маршруту конфигурации: провайдер отдавал
        // Configuration базового проекта, и toTransactionObject падал BmAssertionException.
        boolean external = ExternalObjectFiles.isExternalProject(project, externalProject);
        String filterKind = resolveKind(rawKind, external);
        if (external) {
            return objects(args, scanExternalObjects(project, filterKind, textFilter));
        }

        List<Map<String, Object>> entries = new ArrayList<>();
        Throwable[] err = new Throwable[1];
        // Задача может идти на другом потоке BM: флаг обязан быть виден вызывающему.
        java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();

        try {
        bmModelManager.executeReadOnlyTask(project,
            (IBmSingleNamespaceTask<Void>) txn -> {
                started.set(true);
                try {
                    Configuration cfg = resolveConfiguration(txn, project);
                    for (MdObjectKind k : registry.allKinds()) {
                        if (filterKind != null && !filterKind.equals(k.name())) continue;
                        Object listObj;
                        try {
                            listObj = cfg.getClass().getMethod(k.containerFeatureName()).invoke(cfg);
                        } catch (ReflectiveOperationException e) {
                            continue;
                        }
                        if (!(listObj instanceof Iterable)) continue;
                        for (Object o : (Iterable<?>) listObj) {
                            if (!(o instanceof EObject)) continue;
                            Object objName;
                            try {
                                objName = ((EObject) o).getClass().getMethod("getName").invoke(o);
                            } catch (ReflectiveOperationException e) {
                                continue;
                            }
                            if (textFilter != null
                                    && !matchesText(textFilter, String.valueOf(objName), (EObject) o)) continue;
                            Map<String, Object> e = new LinkedHashMap<>();
                            e.put("kind", k.name());
                            e.put("name", objName);
                            e.put("fqn",  k.name() + "." + objName);
                            entries.add(e);
                        }
                    }
                } catch (ToolException te) {
                    err[0] = te;
                }
                return null;
            });
        } catch (RuntimeException e) {
            ToolException refusal = BmReadiness.refusal(projectName, e, started.get());
            if (refusal != null) throw refusal;
            throw e;
        }

        if (err[0] instanceof ToolException te) throw te;
        return objects(args, entries);
    }

    private static Map<String, Object> objects(Map<String, Object> args, List<Map<String, Object>> entries) throws ToolException {
        if (!args.containsKey("offset") && !args.containsKey("limit")) return Map.of("objects", entries);
        entries.sort(java.util.Comparator.comparing(e -> String.valueOf(e.get("fqn"))));
        return Paging.of(args, 100, 1000).page("objects", entries);
    }

    private static List<Map<String, Object>> scanExternalObjects(IProject project, String filterKind,
                                                                  String textFilter) throws ToolException {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (var owner : ExternalObjectFiles.list(project, filterKind)) {
            if (textFilter == null || owner.name().toLowerCase(Locale.ROOT).contains(textFilter)) {
                entries.add(Map.of("kind", owner.kind(), "name", owner.name(), "fqn", owner.fqn()));
            }
        }
        return entries;
    }

    /**
     * Приводит {@code kind} к каноническому имени без учёта регистра. Неизвестный kind — отказ
     * со списком допустимых, а не пустой ответ.
     */
    private String resolveKind(String rawKind, boolean external) throws ToolException {
        if (rawKind == null) return null;
        List<String> allowed = new ArrayList<>();
        if (external) allowed.addAll(MdFqnResolver.EXTERNAL_FOLDERS.keySet());
        else registry.allKinds().forEach(k -> allowed.add(k.name()));
        for (String a : allowed) {
            if (a.equalsIgnoreCase(rawKind.trim())) return a;
        }
        throw new ToolException("unknown kind '" + rawKind + "'; valid kinds (case-insensitive): "
                + String.join(", ", allowed.stream().sorted().toList()));
    }

    /** Подстрока (уже в нижнем регистре) в имени или в любом из синонимов объекта. */
    private static boolean matchesText(String needle, String name, EObject obj) {
        if (name.toLowerCase(Locale.ROOT).contains(needle)) return true;
        try {
            Object syn = obj.getClass().getMethod("getSynonym").invoke(obj);
            // Синоним - EMap<язык, текст>; EMap не java.util.Map, значения даёт map().
            if (syn instanceof EMap<?, ?> emap) {
                for (Object v : emap.map().values()) {
                    if (v instanceof String vs && vs.toLowerCase(Locale.ROOT).contains(needle)) return true;
                }
            }
        } catch (ReflectiveOperationException e) {
            // getSynonym есть у каждого MdObject: сбой - смена API EDT, а не «синонима нет»;
            // тихий false выдал бы это за «ничего не найдено».
            throw new IllegalStateException("cannot read synonym of '" + name + "': " + e, e);
        }
        return false;
    }

    private Configuration resolveConfiguration(IBmTransaction txn, IProject project)
            throws ToolException {
        IBmObject byLiteral = txn.getTopObjectByFqn("Configuration");
        if (byLiteral instanceof Configuration) {
            return (Configuration) byLiteral;
        }
        Configuration global = cfgProvider.getConfiguration(project);
        if (global != null) {
            EObject viaProvider = txn.toTransactionObject(global);
            if (viaProvider instanceof Configuration) {
                return (Configuration) viaProvider;
            }
        }
        throw new ToolException("cannot resolve Configuration root in project '"
                + project.getName() + "'");
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
