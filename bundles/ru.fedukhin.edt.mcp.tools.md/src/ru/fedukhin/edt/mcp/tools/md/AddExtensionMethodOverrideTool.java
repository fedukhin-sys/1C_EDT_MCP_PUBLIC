package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BaseMethodChecker;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.ExtensionModuleMerger;
import ru.fedukhin.edt.mcp.tools.md.internal.ExtendedModuleMetadata;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.ObjectModuleGuard;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code add_extension_method_override} — добавить annotated procedure
 * ({@code &ИзменениеИКонтроль}, {@code &Перед}, {@code &После}, и т.п.) в
 * extension's BSL-модуль (Stage 9c).
 *
 * <p>Args: {@code { project, modulePath, source }}
 * <ul>
 *   <li>{@code project} — extension project name.</li>
 *   <li>{@code modulePath} — относительный путь к .bsl файлу
 *       (e.g. {@code src/Documents/ЗаказКлиента/ObjectModule.bsl},
 *       {@code src/CommonModules/Контр_МойМодуль/Module.bsl},
 *       {@code src/Documents/ЗаказКлиента/Forms/ФормаДокумента/Module.bsl}).
 *       Файл и родительские папки будут созданы при необходимости.</li>
 *   <li>{@code source} — полный BSL-текст для добавления в конец модуля:
 *       аннотация (&amp;ИзменениеИКонтроль / &amp;Перед / &amp;После / &amp;Вместо)
 *       + {@code Процедура ...} + тело с {@code #Вставка/#КонецВставки} маркерами
 *       + {@code КонецПроцедуры}.</li>
 * </ul>
 *
 * <p>Result: {@code { project, modulePath, action, procName?, appendedBytes, totalBytes }}.
 * {@code action} — {@code "appended"} (новая процедура) или {@code "merged"} (тело
 * новой процедуры влито в конец уже существующей с тем же именем).
 *
 * <p>Tool парсит из {@code source} имя процедуры/функции (через
 * {@link ExtensionModuleMerger}), и если такая процедура уже есть в модуле —
 * инжектирует тело новой в конец существующей. Это покрывает кейс «дважды
 * {@code &После("ПриЗаписи")}», когда оба вызова генерят {@code Расш1_ПриЗаписи_После}
 * и EDT-компилятор валится «Метод уже определён».
 */
public final class AddExtensionMethodOverrideTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final IV8ProjectManager projectManager;
    private final EditGate gate;
    private final EditorBuffers buffers = new EditorBuffers();

    @Inject
    public AddExtensionMethodOverrideTool(IV8ProjectManager projectManager) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), projectManager, EditGate.fromPlatform());
    }

    /** Test seam: без гейта редактируемости. */
    public AddExtensionMethodOverrideTool(Supplier<IWorkspaceRoot> rootSupplier,
                                          IV8ProjectManager projectManager) {
        this(rootSupplier, projectManager, null);
    }

    /** Test seam. */
    public AddExtensionMethodOverrideTool(Supplier<IWorkspaceRoot> rootSupplier,
                                          IV8ProjectManager projectManager, EditGate gate) {
        this.rootSupplier = rootSupplier;
        this.projectManager = projectManager;
        this.gate = gate;
    }

    @Override public String name()        { return "add_extension_method_override"; }
    @Override public String description() {
        return "Add an override and check its parameters against the base module. generateFromBase copies the method into an empty ChangeAndValidate handler, insertion adds code at its end.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project",    ToolProperty.described(str, "EDT workspace project name"));
        props.put("modulePath", ToolProperty.described(str, "Project-relative path to the BSL module"));
        props.put("source",     ToolProperty.described(str, "BSL override handler text to insert in the extension module"));
        props.put("generateFromBase", Map.of("type", "boolean", "description", "Copy the base method into an empty ChangeAndValidate handler"));
        props.put("insertion", ToolProperty.described(str, "BSL code to insert at the end of the handler"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "modulePath", "source"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String modulePath  = requireString(args, "modulePath");
        String source      = requireString(args, "source");

        boolean generate = Boolean.TRUE.equals(args.get("generateFromBase"));
        String insertion = args.containsKey("insertion") ? requireString(args, "insertion") : "";
        if (!generate && args.containsKey("insertion")) throw new ToolException("insertion требует generateFromBase=true.");
        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        BmSyncWaiter.refresh(project);

        IFile file = project.getFile(modulePath);
        // Инструмент для расширений, но вид проекта не проверяет: основная конфигурация на поддержке
        // сюда тоже может попасть, и судит её гейт.
        if (gate != null) {
            gate.requireEditable(project, file);
        }

        // Цикл «прочитать, слить, записать» целиком под замком файла: параллельные вызовы не теряют правки друг друга.
        var metadata = ExtendedModuleMetadata.forPath(project, modulePath);
        var locked = metadata == null ? List.of(file) : List.of(file, metadata.file());
        var out = FileEditLocks.withLocks(locked, () -> {
        try {
            // Read existing content (or empty if file doesn't exist)
            if (file.exists()) {
                buffers.requireSaved(file);   // несохранённые правки в редакторе не затираются
            }
            byte[] existing = file.exists() ? readAll(file.getContents()) : new byte[0];
            String existingText = new String(existing, StandardCharsets.UTF_8);

            // BUG-17: an object-side override method must carry the same #Если
            // preprocessor guard as the base module, otherwise EDT reports
            // «Метод расширения имеет большую видимость». Wrap it if needed.
            IProject parent = resolveParentProject(project);
            String base = null;
            if (parent != null && parent.isAccessible()) {
                IFile baseFile = parent.getFile(modulePath);
                if (baseFile.exists()) {
                    buffers.requireSaved(baseFile);
                    base = new String(readAll(baseFile.getContents()), StandardCharsets.UTF_8);
                }
            }
            boolean forbidAround = org.eclipse.core.runtime.Platform.getPreferencesService()
                    .getBoolean("ru.fedukhin.edt.mcp.core", "forbidAroundOverride", false, null);
            String checked = BaseMethodChecker.prepare(base, source, generate, insertion, forbidAround);
            String[] guard = base != null && ObjectModuleGuard.isGuardedModule(modulePath)
                    && !ObjectModuleGuard.alreadyGuarded(checked) ? ObjectModuleGuard.detectGuard(base) : null;
            String effectiveSource = guard == null ? checked : ObjectModuleGuard.wrap(checked, guard);

            // Merge: либо append с blank-line separator, либо inject в существующую
            // процедуру с тем же именем (см. ExtensionModuleMerger).
            if (generate && BaseMethodChecker.alreadyDeclared(existingText, source)) {
                throw new ToolException("Перехват уже существует. Для изменения используйте редактирование модуля.");
            }
            ExtensionModuleMerger.Result merged = ExtensionModuleMerger.merge(existingText, effectiveSource);
            byte[] bytes = merged.text().getBytes(StandardCharsets.UTF_8);

            // Подготавливаем обе правки до записи BSL. Если сохранение .mdo не удастся,
            // восстанавливаем исходные байты модуля, пока его версия не изменилась.
            org.w3c.dom.Document owner = metadata == null ? null : XmlFiles.read(metadata.file());
            boolean mark = owner != null && ExtendedModuleMetadata.mark(owner, metadata.property());
            if (mark) buffers.requireSaved(metadata.file());
            // Ensure parent folders
            if (file.getParent() instanceof IFolder folder) {
                ensureFolder(folder);
            }

            boolean existed = file.exists();
            if (existed) {
                file.setContents(new ByteArrayInputStream(bytes), true, true, new NullProgressMonitor());
            } else {
                file.create(new ByteArrayInputStream(bytes), true, new NullProgressMonitor());
            }

            if (mark) {
                long writtenStamp = file.getModificationStamp();
                try {
                    XmlFiles.write(metadata.file(), owner, false);
                } catch (ToolException e) {
                    if (file.getModificationStamp() == writtenStamp) {
                        if (existed) file.setContents(new ByteArrayInputStream(existing), false, true, new NullProgressMonitor());
                        else file.delete(false, true, new NullProgressMonitor());
                    }
                    throw e;
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("project",       projectName);
            result.put("modulePath",    modulePath);
            result.put("action",        merged.action().name().toLowerCase());
            if (merged.procName() != null) result.put("procName", merged.procName());
            result.put("appendedBytes", effectiveSource.getBytes(StandardCharsets.UTF_8).length);
            result.put("totalBytes",    bytes.length);
            return result;

        } catch (CoreException | IOException e) {
            throw new ToolException("failed to append to " + modulePath + ": " + e.getMessage());
        }
        });
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(file, out);
        return out;
    }

    /** Resolves the parent configuration project of an extension project. */
    private IProject resolveParentProject(IProject extProject) {
        if (projectManager == null) {
            return null;
        }
        IV8Project v8 = projectManager.getProject(extProject);
        return (v8 instanceof IDependentProject dep) ? dep.getParentProject() : null;
    }

    private static void ensureFolder(IFolder folder) throws CoreException {
        if (folder.exists()) return;
        if (folder.getParent() instanceof IFolder parent) ensureFolder(parent);
        folder.create(/*force*/ false, /*local*/ true, new NullProgressMonitor());
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (in) {
            return in.readAllBytes();
        }
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
