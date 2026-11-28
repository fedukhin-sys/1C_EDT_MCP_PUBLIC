package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import org.eclipse.core.resources.IFile;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.BmReadiness;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectLocator;
import ru.fedukhin.edt.mcp.tools.md.internal.PropertyAccessor;

/**
 * {@code set_md_property} — устанавливает свойство MdObject или его атрибута.
 *
 * <p>Args: {@code { project, fqn, path?, property, value }}.
 * <p>Result: {@code { fqn, path?, property, value }}.
 *
 * <p>path — опциональный путь вида "Attributes/Code" для доступа к дочернему элементу.
 */
public final class SetMdPropertyTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final BmPersistentExecutor    executor;
    private final MdObjectLocator         locator;
    private final PropertyAccessor        accessor;

    private final IResourceLookup resources;

    @Inject
    public SetMdPropertyTool(BmPersistentExecutor executor, MdObjectLocator locator,
                             PropertyAccessor accessor, IResourceLookup resources) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), executor, locator, accessor, resources);
    }

    /** Test seam. */
    public SetMdPropertyTool(Supplier<IWorkspaceRoot> rootSupplier,
                             BmPersistentExecutor executor, MdObjectLocator locator,
                             PropertyAccessor accessor) {
        this(rootSupplier, executor, locator, accessor, null);
    }

    private SetMdPropertyTool(Supplier<IWorkspaceRoot> rootSupplier, BmPersistentExecutor executor,
                              MdObjectLocator locator, PropertyAccessor accessor, IResourceLookup resources) {
        this.resources = resources;
        this.rootSupplier   = rootSupplier;
        this.executor       = executor;
        this.locator        = locator;
        this.accessor       = accessor;
    }

    @Override public String name()        { return "set_md_property"; }
    @Override public String description() {
        return "Set metadata scalar or enum properties (also Configuration), synonym, defaultForm or BusinessProcess.task by FQN.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> strType = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",  ToolProperty.described(strType, "EDT workspace project name"));
        props.put("fqn",      ToolProperty.described(strType, "Fully qualified metadata name"));
        props.put("path",     ToolProperty.described(strType, "Optional child path in Collection/Name form, e.g. Attributes/Code"));
        props.put("property", ToolProperty.described(strType, "Metadata property name"));
        props.put("value",    ToolProperty.described(Map.of(), "Value to assign"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "fqn", "property", "value"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String fqn         = requireString(args, "fqn");
        String path        = args.get("path") instanceof String s ? s : null;
        String property    = requireString(args, "property");
        Object value       = args.get("value");

        int dot = fqn.indexOf('.');
        boolean root = "Configuration".equals(fqn);
        if (!root && dot <= 0) {
            throw new ToolException("fqn '" + fqn + "' must be in form Kind.Name");
        }
        String kind = root ? "Configuration" : fqn.substring(0, dot);

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        executor.requireEditable(project, fqn);

        boolean waitMarkers = Boolean.TRUE.equals(args.get("waitMarkers"));
        IFile[] markerFile = new IFile[1];
        Throwable[] err = new Throwable[1];
        // Предупреждение собирается в задаче (поток BM), а отдаётся с потока вызова: ToolWarnings чужой поток теряет.
        String[] adoptedWarning = new String[1];
        // Задача может идти на другом потоке BM: флаг обязан быть виден вызывающему.
        java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();

        try {
        executor.execute(project, "MCP set_md_property " + fqn + "/" + property,
            (IBmSingleNamespaceTask<Void>) txn -> {
                started.set(true);
                try {
                    IBmObject bmObj = locator.findTop(txn, fqn, projectName);
                    EObject parent = (EObject) bmObj;
                    EObject target;
                    String targetKind;

                    if (path == null) {
                        target     = parent;
                        targetKind = kind;
                    } else {
                        // path = "Attributes/Code" or "Dimensions/Period" or "Resources/Amount"
                        int slash = path.indexOf('/');
                        if (slash <= 0) {
                            throw new ToolException("path '" + path + "' must be in form Coll/Name");
                        }
                        String coll = path.substring(0, slash);
                        String elemName = path.substring(slash + 1);

                        String accessor2;
                        switch (coll) {
                            case "Attributes":  accessor2 = "getAttributes"; targetKind = "Attribute"; break;
                            case "Dimensions":  accessor2 = "getDimensions"; targetKind = "Dimension"; break;
                            case "Resources":   accessor2 = "getResources";  targetKind = "Resource";  break;
                            default:
                                throw new ToolException("unknown collection '" + coll
                                        + "'; expected Attributes, Dimensions, or Resources");
                        }

                        Object listObj;
                        try {
                            listObj = parent.getClass().getMethod(accessor2).invoke(parent);
                        } catch (ReflectiveOperationException e) {
                            throw new ToolException("cannot access collection '" + coll + "' on kind " + kind);
                        }
                        if (!(listObj instanceof Iterable)) {
                            throw new ToolException("collection '" + coll + "' is not iterable on kind " + kind);
                        }
                        @SuppressWarnings("unchecked")
                        EObject found = locator.findInList((Iterable<EObject>) listObj, elemName);
                        target = found;
                    }

                    if (waitMarkers && resources != null && !root && MdObjectRegistry.folderName(kind) == null) {
                        markerFile[0] = resources.getPlatformResource(parent);
                    }
                    Object effectiveValue = value;
                    if ("task".equals(property) && path == null) {
                        // 1.20.x: задача бизнес-процесса — резолвим Task.X до EObject,
                        // PropertyAccessor ожидает уже отрезолвленный объект.
                        if (!(value instanceof String taskFqn) || !taskFqn.startsWith("Task.")) {
                            throw new ToolException(
                                    "'task' expects a Task FQN string (e.g. 'Task.МояЗадача')");
                        }
                        Object taskObj = locator.findTop(txn, taskFqn, projectName);
                        if (taskObj == null) {
                            throw new ToolException("task '" + taskFqn + "' not found in project '"
                                    + projectName + "'");
                        }
                        effectiveValue = taskObj;
                    }
                    if ("defaultForm".equals(property) && path == null) {
                        // BUG-07: resolve form FQN to the form EObject before delegating
                        // to PropertyAccessor, which expects an already-resolved EObject.
                        // CommonForm.X is a top object; Catalog.X.Form.Y / Document.X.Form.Y /
                        // Report.X.Form.Y / etc. are nested — found via owner.getForms().
                        if (!(value instanceof String formFqn) || formFqn.isEmpty()) {
                            throw new ToolException("'defaultForm' expects a string form FQN "
                                    + "(e.g. 'Catalog.X.Form.Main' or 'CommonForm.Foo')");
                        }
                        effectiveValue = resolveFormByFqn(txn, formFqn, projectName);
                    }
                    adoptedWarning[0] = checkAdopted(target, property, fqn);
                    accessor.set(target, targetKind, project, property, effectiveValue);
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
        ToolWarnings.add(adoptedWarning[0]);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fqn",      fqn);
        if (path != null) result.put("path", path);
        result.put("property", property);
        result.put("value",    value);
        if (waitMarkers) {
            String folder = MdObjectRegistry.folderName(kind);
            String name = fqn.substring(dot + 1);
            var file = root ? project.getFile("src/Configuration/Configuration.mdo") : folder == null ? markerFile[0] : project.getFile("src/" + folder + "/" + name + "/" + name + ".mdo");
            PostWriteMarkers.collect(file, result);
        }
        return result;
    }

    /** Свойства, которые у заимствованного объекта подтверждённо теряются при выгрузке (A31: {@code synonym}). */
    private static final java.util.Set<String> ADOPTED_LOST = java.util.Set.of("synonym");

    /**
     * У заимствованного объекта родные свойства задаёт основная конфигурация: запись через модель проходит, а
     * форматтер EDT выбрасывает её при выгрузке, и ответ «успех» был бы ложью (A31, {@code synonym} подтверждён).
     * Отказ до записи с перечнем того, что можно менять.
     */
    public static String checkAdopted(EObject target, String property, String fqn) throws ToolException {
        if (target instanceof com._1c.g5.v8.dt.metadata.mdclass.MdObject md
                && md.getObjectBelonging() == com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED) {
            if (PropertyAccessor.isOwnExtensionProperty(target, property)) return null;
            if (ADOPTED_LOST.contains(property)) {
                throw new ToolException("'" + fqn + "' is adopted from the main configuration: its property '" + property
                    + "' is defined there, and the EDT formatter drops a value written here on export (confirmed). "
                    + "Change '" + property + "' in the main configuration. Nothing was written");
            }
            return "adopted object '" + fqn + "': check property '" + property + "' after export - "
                    + "the formatter may drop values of properties defined in the main configuration "
                    + "(synonym is confirmed lost, comment is confirmed kept)";
        }
        return null;
    }

    /**
     * BUG-07: resolves a form FQN to its {@link EObject}. {@code CommonForm.X} is a top
     * object and resolves directly; {@code <Kind>.<Owner>.Form.<Name>} is nested and
     * resolves via {@code owner.getForms()}.
     */
    private EObject resolveFormByFqn(com._1c.g5.v8.bm.core.IBmTransaction txn,
                                     String formFqn, String projectName) throws ToolException {
        int formMarker = formFqn.indexOf(".Form.");
        if (formMarker < 0) {
            // top-level form (CommonForm.X) — resolve directly.
            return (EObject) locator.findTop(txn, formFqn, projectName);
        }
        String ownerFqn = formFqn.substring(0, formMarker);
        String formName = formFqn.substring(formMarker + ".Form.".length());
        if (formName.isEmpty() || formName.contains(".")) {
            throw new ToolException("invalid form FQN '" + formFqn + "'");
        }
        EObject owner = (EObject) locator.findTop(txn, ownerFqn, projectName);
        Object listObj;
        try {
            listObj = owner.getClass().getMethod("getForms").invoke(owner);
        } catch (ReflectiveOperationException e) {
            throw new ToolException("owner '" + ownerFqn + "' has no getForms()");
        }
        if (!(listObj instanceof Iterable)) {
            throw new ToolException("getForms() on '" + ownerFqn + "' is not iterable");
        }
        @SuppressWarnings("unchecked")
        EObject found = locator.findInList((Iterable<EObject>) listObj, formName);
        return found;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
