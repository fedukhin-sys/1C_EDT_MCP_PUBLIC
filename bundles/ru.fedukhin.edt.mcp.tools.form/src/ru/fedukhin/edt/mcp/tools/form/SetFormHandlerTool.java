package ru.fedukhin.edt.mcp.tools.form;

import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.BslMethodInsertion;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;
import ru.fedukhin.edt.mcp.tools.form.internal.FormHandlerStubFactory;

/**
 * {@code set_form_handler} — добавить event handler на форму или item (Stage 8c).
 *
 * <p>Args: {@code { project, formFqn, event, handlerName, itemPath? }}
 * <p>Result: {@code { formFqn, event, handlerName, itemPath, formPath }}
 *
 * <p>itemPath: {@code null} = form-level handler ({@code ПриСозданииНаСервере},
 * {@code ПриОткрытии}), иначе путь "/" к item (например {@code "Таблица"} или
 * {@code "Страницы/Реквизиты/Поле1"}).
 *
 * <p>event — имя события в EDT-API, e.g. {@code OnCreateAtServer}, {@code OnOpen},
 * {@code OnChange}, {@code Click}, {@code BeforeWrite}. Список зависит от kind хоста.
 *
 * <p>handlerName — имя BSL-процедуры в модуле формы. BSL-обработчик должен быть
 * написан отдельно через {@code write_module}.
 */
public final class SetFormHandlerTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final FormFileEditor           editor;
    private final EditorBuffers            buffers;

    @Inject
    public SetFormHandlerTool(FormFileEditor editor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), editor, new EditorBuffers());
    }

    public SetFormHandlerTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileEditor editor) {
        this(rootSupplier, editor, new EditorBuffers());
    }

    /** Test seam: свой источник состояния редакторов. */
    public SetFormHandlerTool(Supplier<IWorkspaceRoot> rootSupplier, FormFileEditor editor, EditorBuffers buffers) {
        this.rootSupplier = rootSupplier;
        this.editor       = editor;
        this.buffers      = buffers;
    }

    @Override public String name()        { return "set_form_handler"; }
    @Override public String description() {
        return "Bind an event handler on a form or item. itemPath=null targets form root "
             + "(ПриСозданииНаСервере, ПриОткрытии), else item by '/'-separated path. "
             + "The handler is written where EDT keeps the event: on the element itself or "
             + "inside its extInfo (e.g. OnWriteAtServer, field StartChoice); result.placement "
             + "says which. Creates the form Module.bsl if missing; write the handler procedure "
             + "body separately via write_module.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> str = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("project",     ToolProperty.described(str, "EDT workspace project name"));
        props.put("formFqn",     ToolProperty.described(str, "Fully qualified form name"));
        props.put("event",       ToolProperty.described(str, "Form event to bind"));
        props.put("handlerName", ToolProperty.described(str, "BSL event handler name"));
        props.put("itemPath",    ToolProperty.described(str, "Form item path"));
        props.put("region", ToolProperty.described(str, "BSL region for the generated handler"));
        props.put("generateStub", Map.of("type", "boolean", "description", "Create a handler stub in the form module"));
        props.put("callType", ToolProperty.described(Map.of("type", "string", "enum", List.of("Before", "After", "Override", "ChangeAndValidate")),
            "Call type for the form event handler"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "formFqn", "event", "handlerName"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String formFqn     = requireString(args, "formFqn");
        String event       = requireString(args, "event");
        String handlerName = requireString(args, "handlerName");
        String itemPath    = args.get("itemPath") instanceof String s ? s : null;

        String region = args.get("region") instanceof String s ? s : null;
        boolean generateStub = !Boolean.FALSE.equals(args.get("generateStub"));
        String callType = args.get("callType") instanceof String s ? s : null;
        if (callType != null && !List.of("Before", "After", "Override", "ChangeAndValidate").contains(callType)) {
            throw new ToolException("недопустимый callType: " + callType);
        }
        IProject project = rootSupplier.get().getProject(projectName);
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        String formPath = AddFormAttributeTool.formFileRelPath(formFqn);
        IFile formFile = project.getFile(formPath);
        if (!formFile.exists()) {
            throw new ToolException("Form.form not found at '" + formPath + "'");
        }

        // Модуль формы с несохранёнными правками в редакторе не перезаписывается: отказ раньше любой записи,
        // иначе форма уже получила бы привязку, а заглушка не легла бы.
        IFile moduleResource = moduleFile(project, formPath);
        if (generateStub && moduleResource != null && moduleResource.exists()) {
            buffers.requireSaved(moduleResource);
        }

        if (generateStub && region != null) {
            planStub(moduleResource, event, handlerName, region);
        }

        // Узел выбирает редактор: сам элемент или его extInfo (как держит EDT, см. FormEventPlacement).
        String placement = editor.setHandler(formFile, new FormFileEditor.HandlerSpec(
                itemPath, event, handlerName, callType));

        // BUG-06 fix: ensure the form has a Module.bsl with a stub procedure carrying
        // the correct &НаСервере/&НаКлиенте annotation and a standard parameter
        // signature for the bound event. Idempotent: a re-bind for the same handler
        // name does not duplicate the procedure body.
        // Чтение модуля и дозапись заглушки: два обработчика одной формы параллельно иначе теряли бы
        // заглушку при успешной привязке. Форму редактор уже отпустил, вложенного захвата нет.
        ModuleStubResult moduleRes = generateStub
                ? FileEditLocks.withLock(moduleResource, () -> ensureModuleAndStub(project, formPath, event, handlerName, region))
                : new ModuleStubResult(moduleRelPath(formPath), false);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("formFqn",     formFqn);
        result.put("event",       event);
        result.put("handlerName", handlerName);
        result.put("itemPath",    itemPath);
        result.put("placement",   placement);
        result.put("formPath",    formPath);
        result.put("modulePath",  moduleRes.modulePath);
        result.put("stubAdded",   moduleRes.stubAdded);
        return result;
    }

    private record ModuleStubResult(String modulePath, boolean stubAdded) {}

    private static String moduleRelPath(String formPath) {
        return formPath.substring(0, formPath.length() - "Form.form".length()) + "Module.bsl";
    }

    private static IFile moduleFile(IProject project, String formPath) {
        return project.getFile(moduleRelPath(formPath));
    }

    /**
     * Creates {@code Module.bsl} next to {@code Form.form} if missing, then appends a
     * BSL stub procedure for {@code handlerName} unless one already exists. Returns
     * the relative module path and whether a stub was actually appended.
     */
    private ModuleStubResult ensureModuleAndStub(IProject project, String formPath,
                                              String event, String handlerName, String region)
            throws ToolException {
        String modulePath = moduleRelPath(formPath);
        IFile module = project.getFile(modulePath);
        boolean exists = module.exists();
        if (exists) {
            try {
                buffers.requireSaved(module);   // повторно под замком: редактор мог измениться за это время
            } catch (ToolException e) {
                throw new ToolException(e.getMessage().replace("Nothing was written",
                    "The form binding is already written, the module is unchanged"), e);
            }
        }

        String updated = planStub(module, event, handlerName, region);
        if (updated == null) return new ModuleStubResult(modulePath, false);
        try (var in = new ByteArrayInputStream(updated.getBytes(StandardCharsets.UTF_8))) {
            if (exists) module.setContents(in, true, true, new NullProgressMonitor());
            else module.create(in, false, new NullProgressMonitor());
        } catch (CoreException | IOException e) {
            throw new ToolException("привязка формы записана, ошибка записи модуля '" + modulePath + "': " + e.getMessage(), e);
        }
        return new ModuleStubResult(modulePath, true);
    }

    private static String planStub(IFile module, String event, String name, String region) throws ToolException {
        String existing = "";
        if (module.exists()) {
            try (var in = module.getContents()) {
                existing = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException | CoreException e) {
                throw new ToolException("ошибка чтения модуля формы: " + e.getMessage(), e);
            }
        }
        if (hasProcedure(existing, name)) return null;
        String eol = BslMethodInsertion.detectEol(existing);
        String stub = FormHandlerStubFactory.stub(event, name).replace("\n", eol);
        try {
            return BslMethodInsertion.insertMethod(existing, stub, eol, region);
        } catch (IllegalArgumentException e) {
            throw new ToolException(e.getMessage(), e);
        }
    }

    /**
     * Returns {@code true} if {@code source} already declares a procedure named
     * {@code handlerName}. Case-insensitive ({@code Процедура}/{@code ПРОЦЕДУРА}).
     */
    static boolean hasProcedure(String source, String handlerName) {
        if (source == null || source.isEmpty()) return false;
        String escaped = Pattern.quote(handlerName);
        // (?iu) — case-insensitive с Unicode case folding (нужен для кириллицы:
        // без (?u) "ПРОЦЕДУРА" не матчится против "Процедура"); (?m) — ^ привязан
        // к началу строки. Лидирующие пробелы/табы допускаем, чтобы поймать
        // отступленное объявление, но не комментарий — комментарий начинается с "//"
        // и не имеет "Процедура" в начале строки после whitespace.
        Pattern p = Pattern.compile(
                "(?ium)^\uFEFF?[ \\t]*(?:(?:Асинх|Async)[ \\t]+)?(?:Процедура|Procedure)[ \\t]+" + escaped + "[ \\t]*\\(");
        return p.matcher(source).find();
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
