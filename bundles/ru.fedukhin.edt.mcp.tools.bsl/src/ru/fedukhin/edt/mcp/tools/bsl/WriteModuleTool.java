package ru.fedukhin.edt.mcp.tools.bsl;

import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.preferences.IScopeContext;
import org.eclipse.core.runtime.preferences.InstanceScope;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslParseException;
import ru.fedukhin.edt.mcp.tools.bsl.internal.ModuleEdit.EditSpec;
import ru.fedukhin.edt.mcp.tools.bsl.internal.ModuleEdit.Mode;
import ru.fedukhin.edt.mcp.tools.bsl.internal.ModuleEdit;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.ModuleMarks;

public class WriteModuleTool implements IMcpTool {

    @Override public boolean destructive() { return true; }

    /** Предел {@code workspace.run} записи: выше худшего законного ожидания блокировки ресурсов. */
    static final Duration WRITE_LIMIT = Duration.ofSeconds(120);


    private static final String CRLF = "\r\n";

    private final IWorkspace workspace;
    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final BslAstReader reader;
    private final EditGate gate;
    private final EditorBuffers buffers;
    private final Duration writeLimit;
    private final IProjectReadiness.WriteProtection protection;
    /** Правка {@code .mdo} заимствованного объекта; {@code null}: признак {@code Extended} не ставится. */
    private final Supplier<MdoFileEditor> mdoEditor;

    @Inject
    public WriteModuleTool(BslAstReader reader) {
        this(ResourcesPlugin.getWorkspace(),
             () -> ResourcesPlugin.getWorkspace().getRoot(), reader, EditGate.fromPlatform(), new EditorBuffers(),
             WRITE_LIMIT, memoized(MdoFileEditor::fromPlatform), WriteModuleTool::protectWrite);
    }

    private static Map<String, Object> protectWrite(String project, String module, byte[] planned) throws ToolException {
        IProjectReadiness.Provider provider;
        try {
            provider = IProjectReadiness.find();
        } catch (ToolException e) {
            return Map.of("warning", "Сервис EDT недоступен, состояние синхронизации не проверено");
        }
        return provider.beforeWrite(project, module, planned);
    }

    private static Supplier<MdoFileEditor> memoized(Supplier<MdoFileEditor> source) {
        AtomicReference<MdoFileEditor> cache = new AtomicReference<>();
        return () -> cache.updateAndGet(current -> current != null ? current : source.get());
    }

    /** Test seam: без гейта редактируемости. */
    public WriteModuleTool(IWorkspace workspace, Supplier<IWorkspaceRoot> rootSupplier, BslAstReader reader) {
        this(workspace, rootSupplier, reader, null, new EditorBuffers());
    }

    /** Test seam. */
    public WriteModuleTool(IWorkspace workspace, Supplier<IWorkspaceRoot> rootSupplier, BslAstReader reader,
            EditGate gate) {
        this(workspace, rootSupplier, reader, gate, new EditorBuffers());
    }

    /** Test seam: свой источник состояния редакторов. */
    public WriteModuleTool(IWorkspace workspace, Supplier<IWorkspaceRoot> rootSupplier, BslAstReader reader,
            EditGate gate, EditorBuffers buffers) {
        this(workspace, rootSupplier, reader, gate, buffers, WRITE_LIMIT);
    }

    /** Test seam: свой предел {@code workspace.run}. */
    public WriteModuleTool(IWorkspace workspace, Supplier<IWorkspaceRoot> rootSupplier, BslAstReader reader,
            EditGate gate, EditorBuffers buffers, Duration writeLimit) {
        this(workspace, rootSupplier, reader, gate, buffers, writeLimit, null);
    }

    /** Test seam: свой редактор {@code .mdo} для признака {@code Extended}. */
    public WriteModuleTool(IWorkspace workspace, Supplier<IWorkspaceRoot> rootSupplier, BslAstReader reader,
            EditGate gate, EditorBuffers buffers, Duration writeLimit, Supplier<MdoFileEditor> mdoEditor) {
        this(workspace, rootSupplier, reader, gate, buffers, writeLimit, mdoEditor, null);
    }

    public WriteModuleTool(IWorkspace workspace, Supplier<IWorkspaceRoot> rootSupplier, BslAstReader reader,
            EditGate gate, EditorBuffers buffers, Duration writeLimit, Supplier<MdoFileEditor> mdoEditor,
            IProjectReadiness.WriteProtection protection) {
        this.protection = protection;
        this.mdoEditor = mdoEditor;
        this.writeLimit = writeLimit;
        this.workspace = workspace;
        this.rootSupplier = rootSupplier;
        this.reader = reader;
        this.gate = gate;
        this.buffers = buffers;
    }

    @Override public String name() { return "write_module"; }
    @Override public String description() {
        return "Write a BSL module. full replaces all text. replace_method, insert_before, insert_after, append, "
             + "search_replace require expectedHash and a unique target where applicable. validate=true parses the "
             + "final BSL before writing. waitMarkers=true waits up to 20s for file diagnostics. Preserves BOM and "
             + "line endings. Removing a method or over half the lines requires allowMassDelete. Unsaved editor "
             + "changes block writing. During an active EDT synchronization, preserves unsynchronized sources and the planned module in .mcp/backup. dryRun returns diff and SHA-256.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> projectProp = new LinkedHashMap<>(); projectProp.put("type", "string");
        Map<String, Object> pathProp = new LinkedHashMap<>(); pathProp.put("type", "string");
        Map<String, Object> contentProp = new LinkedHashMap<>(); contentProp.put("type", "string");
        Map<String, Object> validateProp = new LinkedHashMap<>(); validateProp.put("type", "boolean");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", ToolProperty.described(projectProp, "EDT workspace project name"));
        properties.put("path", ToolProperty.described(pathProp, "Project-relative BSL module path"));
        properties.put("content", ToolProperty.described(contentProp, "Replacement or inserted BSL text"));
        properties.put("validate", ToolProperty.described(validateProp, "Validate the resulting module before writing"));
        properties.put("waitMarkers", PostWriteMarkers.option());
        Map<String, Object> hashProp = new LinkedHashMap<>(); hashProp.put("type", "string");
        hashProp.put("description", "Whole-file SHA-256 from read_module. Required for edits to part of a module.");
        properties.put("expectedHash", hashProp);
        Map<String, Object> modeProp = new LinkedHashMap<>(); modeProp.put("type", "string");
        List<String> modes = new ArrayList<>();
        for (Mode m : Mode.values()) {
            modes.add(m.wireName());
        }
        modeProp.put("enum", modes);
        properties.put("mode", ToolProperty.described(modeProp, "Select whole-module or targeted edit mode"));
        Map<String, Object> methodProp = new LinkedHashMap<>(); methodProp.put("type", "string");
        methodProp.put("description", "Method name for replace_method/insert_before/insert_after.");
        properties.put("method", methodProp);
        Map<String, Object> searchProp = new LinkedHashMap<>(); searchProp.put("type", "string");
        searchProp.put("description", "Match exactly once in search_replace. Replacement content is literal.");
        properties.put("search", searchProp);
        Map<String, Object> regexProp = new LinkedHashMap<>(); regexProp.put("type", "boolean");
        properties.put("regex", ToolProperty.described(regexProp, "Treat the search text as a regular expression"));
        Map<String, Object> massProp = new LinkedHashMap<>(); massProp.put("type", "boolean");
        massProp.put("description", "Permit removing methods or over half the module lines (default false)");
        properties.put("allowMassDelete", massProp);
        Map<String, Object> dryProp = new LinkedHashMap<>(); dryProp.put("type", "boolean");
        dryProp.put("description", "Return the proposed diff and hash without writing");
        properties.put("dryRun", dryProp);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project", "path", "content"));
        schema.put("additionalProperties", false);
        return schema;
    }

    /** Разобранные аргументы вызова. */
    private record Request(String projectName, String path, String content, boolean validate, String expectedHash,
            Mode mode, String method, String search, boolean regex, boolean allowMassDelete, boolean dryRun, boolean waitMarkers) { }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        Request req = parse(args);
        String path = req.path();
        if (!path.endsWith(".bsl")) {
            throw new ToolException("not a BSL module: " + path);
        }
        IProject project = rootSupplier.get().getProject(req.projectName());
        if (!project.exists()) {
            throw new ToolException("project '" + req.projectName() + "' not found");
        }
        IFile file = project.getFile(path);
        boolean creating = !file.exists();
        if (creating) {
            requireSameCase(project, path);
            if (req.mode().isPoint()) {
                throw new ToolException("module '" + path + "' does not exist: mode=" + req.mode().wireName()
                    + " changes an existing module (use mode=full to create one)");
            }
            if (req.expectedHash() != null) {
                throw new ToolException("expectedHash given, but module '" + path + "' does not exist yet");
            }
        }
        // Весь цикл «прочитать, сверить, изменить, записать» под замком файла; замок берётся снаружи
        // workspace.run: иначе правило workspace и замок ждали бы друг друга.
        record WriteResult(Map<String, Object> response, long stamp) {}
        var write = FileEditLocks.withLock(file, () -> new WriteResult(execute(req, project, file, creating),
            req.waitMarkers() ? file.getModificationStamp() : IResource.NULL_STAMP));
        var out = write.response();
        if (Boolean.TRUE.equals(out.get("written"))) {
            markExtended(project, path, out);
            if (req.waitMarkers()) PostWriteMarkers.collect(file, write.stamp(), out);
        }
        return out;
    }

    /**
     * Модуль заимствованного объекта без {@code <module>Extended</module>} в его {@code .mdo} EDT не считает
     * расширяющим основной (A15). После записи модуля ставит признак и подтверждает его перечитыванием
     * {@code .mdo} с диска: слушатель EDT мог поставить его только в модели. Свой объект расширения, уже
     * расширенный модуль и модули вне верхнего уровня объекта файл не меняют. Модуль уже записан, поэтому сбой
     * здесь предупреждение с лекарством, а не откат записи.
     */
    private void markExtended(IProject project, String path, Map<String, Object> out) {
        if (mdoEditor == null) {
            return;
        }
        Optional<ModuleMarks.Mark> mark = ModuleMarks.forModulePath(path);
        if (mark.isEmpty()) {
            return;
        }
        IFile mdo = project.getFile(mark.get().mdoPath());
        if (mdo == null || !mdo.exists()) {
            return;
        }
        // Свой объект расширения: признак не нужен, лишнего ожидания модели и записи нет.
        if (!MdoFileEditor.isAdopted(mdo)) {
            return;
        }
        String element = mark.get().element();
        if (!mark.get().known()) {
            out.put("moduleExtended", "unconfirmed");
            ToolWarnings.add("модуль записан в заимствованный объект, но имя признака <" + element + "> для '"
                + path + "' не подтверждено образцом EDT, '" + mark.get().mdoPath() + "' не правился. Допишите "
                + "<" + element + ">Extended</" + element + "> в блок extension по образцу вашей конфигурации");
            return;
        }
        try {
            MdoFileEditor editor = mdoEditor.get();
            MdoFileEditor.ModuleMark result = editor.ensureModuleExtended(mdo, element);
            if (result == MdoFileEditor.ModuleMark.NOT_APPLICABLE) {
                return;
            }
            if (result == MdoFileEditor.ModuleMark.NO_EXTENSION_BLOCK) {
                out.put("moduleExtended", "unconfirmed");
                ToolWarnings.add("модуль записан в заимствованный объект, но в '" + mark.get().mdoPath()
                    + "' нет блока extension: признак <" + element + ">Extended</" + element + "> поставить некуда. "
                    + "Проверьте файл объекта (borrow_md_object)");
                return;
            }
            if (!"Extended".equals(MdoFileEditor.readModuleMark(mdo, element))) {
                out.put("moduleExtended", "unconfirmed");
                ToolWarnings.add("модуль записан, но признак <" + element + ">Extended</" + element + "> не виден "
                    + "в '" + mark.get().mdoPath() + "' на диске: EDT может не считать модуль расширяющим. "
                    + "Перечитайте объект (get_md_object) и при отсутствии признака допишите его в блок extension");
                return;
            }
            out.put("moduleExtended", result == MdoFileEditor.ModuleMark.SET ? "set" : "already");
            if (result == MdoFileEditor.ModuleMark.SET && mark.get().commonModule()) {
                ToolWarnings.add("у заимствованного общего модуля признак Extended поставлен, а флаги контекста "
                    + "(server, clientManagedApplication, ...) не копировались: сверьте их с базовым модулем");
            }
        } catch (ToolException | RuntimeException | LinkageError e) {
            out.put("moduleExtended", "unconfirmed");
            ToolWarnings.add("модуль записан, но признак Extended в '" + mark.get().mdoPath() + "' не поставлен ("
                + e.getMessage() + "). Допишите <" + element + ">Extended</" + element + "> в блок extension");
        }
    }

    private static Request parse(Map<String, Object> args) throws ToolException {
        String projectName = ReadModuleTool.stringArg(args, "project");
        String path = ReadModuleTool.stringArg(args, "path").replace('\\', '/');
        // content проверяется только на тип: пустая строка — законное содержимое нового файла.
        Object contentArg = args == null ? null : args.get("content");
        if (!(contentArg instanceof String)) {
            throw new ToolException("missing or non-string 'content' argument");
        }
        boolean validate = !(args.get("validate") != null && Boolean.FALSE.equals(args.get("validate")));
        Object hashArg = args.get("expectedHash");
        if (hashArg != null && (!(hashArg instanceof String) || ((String) hashArg).isBlank())) {
            throw new ToolException("'expectedHash' must be a non-empty hex SHA-256 string (see sha256 of read_module)");
        }
        String expectedHash = hashArg == null ? null : ((String) hashArg).trim();
        Object modeArg = args.get("mode");
        if (modeArg != null && !(modeArg instanceof String)) {
            throw new ToolException("'mode' must be a string");
        }
        Mode mode = Mode.parse((String) modeArg);
        String method = optionalString(args, "method");
        String search = optionalString(args, "search");
        if (mode == Mode.REPLACE_METHOD || mode == Mode.INSERT_BEFORE || mode == Mode.INSERT_AFTER) {
            if (method == null || method.isBlank()) {
                throw new ToolException("mode=" + mode.wireName() + " needs 'method' (the method name)");
            }
        }
        if (mode == Mode.SEARCH_REPLACE && (search == null || search.isEmpty())) {
            throw new ToolException("mode=search_replace needs a non-empty 'search'");
        }
        if (mode.isPoint() && expectedHash == null) {
            throw new ToolException("mode=" + mode.wireName() + " needs expectedHash (sha256 from read_module): "
                + "a point edit is only safe against the version that was read");
        }
        return new Request(projectName, path, (String) contentArg, validate, expectedHash, mode, method, search,
            booleanArg(args, "regex"), booleanArg(args, "allowMassDelete"), booleanArg(args, "dryRun"), booleanArg(args, "waitMarkers"));
    }

    private static String optionalString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (v != null && !(v instanceof String)) {
            throw new ToolException("'" + key + "' must be a string");
        }
        return (String) v;
    }

    private static boolean booleanArg(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (v == null) {
            return false;
        }
        if (!(v instanceof Boolean)) {
            throw new ToolException("'" + key + "' must be a boolean");
        }
        return (Boolean) v;
    }

    private Map<String, Object> execute(Request req, IProject project, IFile file, boolean creating)
            throws ToolException {
        String path = req.path();
        // Цель уже разобрана и проверена, отказ раньше сверки версии и записи.
        if (gate != null) {
            gate.requireEditable(project, file);
        }
        if (!creating) {
            buffers.requireSaved(file);
        }
        byte[] oldBytes = creating ? new byte[0] : readBytes(file);
        if (req.expectedHash() != null) {
            String actual = ReadModuleTool.sha256Hex(oldBytes);
            if (!actual.equalsIgnoreCase(req.expectedHash())) {
                throw new ToolException("expectedHash mismatch: module '" + path + "' changed since it was read "
                    + "(current sha256 " + actual + "); re-read it with read_module and redo the edit");
            }
        }
        Charset charset = creating ? StandardCharsets.UTF_8 : charsetOf(file);
        boolean hadBom = !creating && StandardCharsets.UTF_8.equals(charset) && startsWithBom(oldBytes);
        byte[] oldBody = hadBom ? Arrays.copyOfRange(oldBytes, 3, oldBytes.length) : oldBytes;
        String oldText = decode(oldBody, charset, req.mode().isPoint(), path);

        // Типографские символы и невидимки вне литералов и комментариев: это почти всегда след генератора текста.
        // search_replace: content - фрагмент без контекста, вне литерала он выглядел бы кодом; не нормализуется.
        ModuleEdit.Normalized normalized = req.mode() == Mode.SEARCH_REPLACE
            ? new ModuleEdit.Normalized(stripBom(req.content()), List.of())
            : ModuleEdit.normalize(stripBom(req.content()));
        List<String> notes = new ArrayList<>(normalized.notes());
        List<String> invalid = ModuleEdit.invalidCharacters(normalized.text());
        for (String note : notes) {
            ToolWarnings.add("content: " + note);
        }
        if (!invalid.isEmpty()) {
            ToolWarnings.add("в тексте есть недопустимые символы (строка:столбец код): " + String.join(", ", invalid));
        }

        String newText;
        if (req.mode() == Mode.FULL) {
            String eol = creating ? newFileEol(project) : existingEol(oldText, project);
            newText = ModuleEdit.convertEol(normalized.text(), eol);
        } else {
            newText = ModuleEdit.apply(oldText, new EditSpec(req.mode(), req.method(), normalized.text(),
                req.search(), req.regex()));
        }
        if (!creating && !req.allowMassDelete()) {
            requireNoMassDelete(path, oldText, newText);
        }

        List<Map<String, Object>> lint = new ArrayList<>();
        List<String> syntaxErrors = List.of();
        if (req.validate()) {
            syntaxErrors = reader.inspectModule(newText, path, lint);
            if (!syntaxErrors.isEmpty()) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("path", path);
                out.put("written", false);
                out.put("validated", false);
                out.put("structureChecked", true);
                out.put("syntaxErrors", syntaxErrors);
                return out;
            }
        }

        byte[] bytes = encode(newText, charset, hadBom, path);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", path);
        out.put("created", creating);
        out.put("validated", req.validate());
        out.put("structureChecked", req.validate());
        if (req.validate()) {
            out.put("lint", lint.stream().limit(BslAstReader.MAX_LINT_FINDINGS).toList());
            if (lint.size() > BslAstReader.MAX_LINT_FINDINGS) out.put("lintTruncated", true);
        }
        out.put("bytes", bytes.length);
        out.put("sha256", ReadModuleTool.sha256Hex(bytes));
        out.put("syntaxErrors", syntaxErrors);
        if (req.mode().isPoint()) {
            out.put("mode", req.mode().wireName());
        }
        if (!notes.isEmpty()) {
            out.put("normalized", notes);
        }
        if (!invalid.isEmpty()) {
            out.put("invalidCharacters", invalid);
        }
        if (req.dryRun()) {
            out.put("written", false);
            out.put("dryRun", true);
            out.put("diff", ModuleEdit.diff(oldText, newText));
            return out;
        }
        if (req.mode().isPoint() && Arrays.equals(bytes, oldBytes)) {
            out.put("written", false);
            out.put("unchanged", true);
            return out;
        }

        if (protection != null) out.putAll(protection.beforeWrite(project.getName(), path, bytes));
        AtomicReference<ToolException> refusal = new AtomicReference<>();
        // Монитор отмены на запись: после отказа по сроку тело, ещё не начавшее писать, не должно писать вслепую.
        NullProgressMonitor writeMonitor = new NullProgressMonitor();
        try {
            Bounded.call(() -> {
                // Флаги 0, а не AVOID_UPDATE двухаргументного run: с ним POST_CHANGE уходит заданием через 1,5 с, и все это
                // время модель EDT о записи не знает: check_run и предпроверка деплоя видят прежнее состояние как готовое.
                workspace.run((IWorkspaceRunnable) monitor -> {
                    if (writeMonitor.isCanceled()) {
                        return; // отказ по сроку уже выдан: не пишем
                    }
                    try {
                        // Повторная сверка прямо перед записью: между планом и записью файл или редактор могли измениться.
                        recheck(file, path, creating, oldBytes);
                    } catch (ToolException e) {
                        refusal.set(e);
                        return;
                    }
                    if (writeMonitor.isCanceled()) {
                        return; // срок мог выйти во время сверки
                    }
                    if (creating) {
                        createParentFolders(file, monitor);
                        file.create(new ByteArrayInputStream(bytes), true, monitor);
                    } else {
                        file.setContents(new ByteArrayInputStream(bytes), true, true, monitor);
                    }
                }, workspace.getRoot(), 0, writeMonitor);
                return null;
            }, Instant.now().plus(writeLimit), "запись модуля " + path);
        } catch (Bounded.TimedOut e) {
            writeMonitor.setCanceled(true);
            throw new ToolException(e.getMessage() + (e.started()
                ? ". Перечитайте модуль (read_module) и убедитесь в его содержимом перед повторной записью" : ""));
        } catch (CoreException e) {
            throw new ToolException("failed to write: " + e.getMessage());
        } catch (InterruptedException e) {
            writeMonitor.setCanceled(true);
            Thread.currentThread().interrupt();
            throw new ToolException("запись модуля " + path + " прервана; перечитайте модуль перед повторной записью");
        } catch (ToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolException("failed to write: " + e);
        }
        if (refusal.get() != null) {
            throw refusal.get();
        }
        out.put("written", true);
        return out;
    }

    // ------------------------------------------------------------------ защита

    /** Файл не должен был измениться (и не стать правимым в редакторе) с момента, когда план построен. */
    private void recheck(IFile file, String path, boolean creating, byte[] planned) throws ToolException {
        if (creating) {
            if (file.exists()) {
                throw new ToolException("module '" + path + "' appeared while the write was being prepared; "
                    + "nothing was written, re-read it and repeat the call");
            }
            return;
        }
        buffers.requireSaved(file);
        if (!Arrays.equals(readBytes(file), planned)) {
            throw new ToolException("module '" + path + "' changed while the write was being prepared (another "
                + "tool or the editor saved it); nothing was written. Re-read it with read_module and redo the edit");
        }
    }

    /** Записать на диск можно только то, что не теряет код: иначе нужен явный allowMassDelete. */
    private static void requireNoMassDelete(String path, String oldText, String newText) throws ToolException {
        if (oldText.isBlank()) {
            return;
        }
        String how = "pass allowMassDelete=true if this is intended";
        if (newText.isBlank()) {
            throw new ToolException("refusing to overwrite existing module '" + path + "' with empty content: it "
                + "would erase all code (" + how + "). Nothing was written");
        }
        // Мультимножество имён заголовков: потеря одного из двух одноимённых методов тоже потеря, а
        // несбалансированный модуль защиту не отключает (разбор по заголовкам, без поиска концов).
        Map<String, Integer> after = new java.util.HashMap<>();
        for (String name : ModuleEdit.methodNames(newText)) {
            after.merge(name.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
        }
        List<String> lost = new ArrayList<>();
        for (String name : ModuleEdit.methodNames(oldText)) {
            Integer left = after.get(name.toLowerCase(java.util.Locale.ROOT));
            if (left == null || left == 0) {
                lost.add(name);
            } else {
                after.put(name.toLowerCase(java.util.Locale.ROOT), left - 1);
            }
        }
        long before = nonBlankLines(oldText);
        long left = nonBlankLines(newText);
        boolean tooManyLines = before > 0 && (before - left) * 2 > before;
        if (!lost.isEmpty() || tooManyLines) {
            throw new ToolException("refusing the write to '" + path + "': it would remove "
                + (lost.isEmpty() ? "" : "method(s) " + lost + " and ")
                + (before - left > 0 ? (before - left) + " of " + before + " non-blank lines" : "code")
                + " (" + how + "). Nothing was written");
        }
    }

    private static long nonBlankLines(String text) {
        return text.lines().filter(l -> !l.isBlank()).count();
    }

    /** NTFS без учёта регистра: путь с чужим регистром создал бы дубль или упал в EDT. */
    private static void requireSameCase(IProject project, String path) throws ToolException {
        // Все сегменты от проекта: регистр каталога расходится так же часто, как регистр файла.
        IContainer current = project;
        StringBuilder real = new StringBuilder();
        for (String segment : path.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            IResource[] members;
            try {
                members = current.members();
            } catch (CoreException e) {
                return;   // каталог не прочитать: проверить регистр нечем
            }
            if (members == null) {
                return;
            }
            IResource exact = null;
            String differing = null;
            for (IResource member : members) {
                String name = member.getName();
                if (name == null || !name.equalsIgnoreCase(segment)) {
                    continue;
                }
                if (name.equals(segment)) {
                    exact = member;
                    break;
                }
                differing = name;
            }
            if (exact == null && differing != null) {
                throw new ToolException("path '" + path + "' differs by case from the existing '" + real + differing
                    + "': use the real name '" + real + differing + "' (the file system ignores case, a second "
                    + "module would clash with it). Nothing was written");
            }
            if (!(exact instanceof IContainer next)) {
                return;   // сегмента нет или это файл: дальше расхождений быть не может
            }
            real.append(segment).append('/');
            current = next;
        }
    }

    // ------------------------------------------------------------------ байты

    /** Байты файла как есть; {@code getContents() == null} (заглушка в тестах) считается пустым файлом. */
    private static byte[] readBytes(IFile file) throws ToolException {
        try (InputStream in = file.getContents()) {
            return in == null ? new byte[0] : in.readAllBytes();
        } catch (IOException | CoreException e) {
            throw new ToolException("failed to read current module: " + e.getMessage());
        }
    }

    private static Charset charsetOf(IFile file) throws ToolException {
        String charsetName;
        try {
            charsetName = file.getCharset();
        } catch (CoreException e) {
            throw new ToolException("failed to detect charset: " + e.getMessage());
        }
        try {
            return Charset.forName(charsetName);
        } catch (RuntimeException e) {
            throw new ToolException("unsupported charset: " + charsetName);
        }
    }

    /**
     * Точечная правка вернёт файлу то, что прочитала, поэтому нечитаемое в кодировке файла для неё
     * отказ: запись молча испортила бы нетронутые байты. Полная замена старый текст только сравнивает.
     */
    private static String decode(byte[] bytes, Charset charset, boolean strict, String path) throws ToolException {
        if (!strict) {
            return new String(bytes, charset);
        }
        CharsetDecoder decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ToolException("module '" + path + "' contains bytes that are not valid " + charset
                + ": a point edit would corrupt them. Fix the encoding or use mode=full. Nothing was written");
        }
    }

    private static boolean startsWithBom(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF;
    }

    private static String stripBom(String text) {
        return !text.isEmpty() && text.charAt(0) == BOM_CHAR ? text.substring(1) : text;
    }

    /**
     * Кодирует текст в кодировке файла, возвращая BOM, который был у файла. Символ, которого в кодировке
     * нет, не заменяется на «?»: запись отклоняется с указанием места.
     */
    private static byte[] encode(String content, Charset charset, boolean withBom, String path) throws ToolException {
        String body = stripBom(content);
        CharsetEncoder encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        byte[] bytes;
        try {
            ByteBuffer buf = encoder.encode(CharBuffer.wrap(body));
            bytes = new byte[buf.remaining()];
            buf.get(bytes);
        } catch (CharacterCodingException e) {
            throw new ToolException(unrepresentable(body, charset, path));
        }
        if (!withBom) {
            return bytes;
        }
        byte[] out = new byte[3 + bytes.length];
        out[0] = (byte) 0xEF; out[1] = (byte) 0xBB; out[2] = (byte) 0xBF;
        System.arraycopy(bytes, 0, out, 3, bytes.length);
        return out;
    }

    private static String unrepresentable(String body, Charset charset, String path) {
        // Свежий кодировщик: после сбоя кодирования состояние прежнего не позволяет canEncode.
        CharsetEncoder encoder = charset.newEncoder();
        int line = 1;
        int col = 1;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\n') {
                line++;
                col = 1;
                continue;
            }
            if (!encoder.canEncode(c) && !Character.isSurrogate(c)) {
                return "character '" + c + "' (" + ModuleEdit.codePoint(c) + ", line " + line + ", column " + col
                    + ") cannot be written in the module encoding " + charset + " of '" + path
                    + "'; replace it or change the file encoding. Nothing was written";
            }
            if (Character.isSurrogate(c)) {
                return "character at line " + line + ", column " + col + " (outside the BMP, e.g. an emoji) cannot be "
                    + "written in the module encoding " + charset + " of '" + path + "'. Nothing was written";
            }
            col++;
        }
        return "text cannot be written in the module encoding " + charset + " of '" + path + "'. Nothing was written";
    }

    // ------------------------------------------------------------------ переводы строк

    /** У существующего файла перевод строки его же; у файла без переводов — как у нового. */
    private static String existingEol(String oldText, IProject project) {
        String eol = ModuleEdit.detectEol(oldText);
        return eol != null ? eol : newFileEol(project);
    }

    /** Настройка проекта {@code Platform.PREF_LINE_SEPARATOR}, иначе CRLF (формат 1С). */
    private static String newFileEol(IProject project) {
        try {
            String value = Platform.getPreferencesService().getString(Platform.PI_RUNTIME,
                Platform.PREF_LINE_SEPARATOR, null,
                new IScopeContext[] {new ProjectScope(project), InstanceScope.INSTANCE});
            if ("\n".equals(value) || CRLF.equals(value)) {
                return value;
            }
        } catch (RuntimeException | LinkageError e) {
            // Настроек нет (тест, окружение без платформы): формат по умолчанию.
        }
        return CRLF;
    }

    /** U+FEFF — см. {@code ReadModuleTool.BOM}; числом, т.к. сам символ невидим. */
    private static final char BOM_CHAR = (char) 0xFEFF;

    /** Creates any missing parent folders of {@code file}, outermost-first. */
    private static void createParentFolders(IFile file, IProgressMonitor monitor) throws CoreException {
        Deque<IFolder> missing = new ArrayDeque<>();
        for (IContainer c = file.getParent(); c instanceof IFolder folder && !c.exists(); c = c.getParent()) {
            missing.push(folder);
        }
        for (IFolder folder : missing) {
            folder.create(true, true, monitor);
        }
    }
}
