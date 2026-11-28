package ru.fedukhin.edt.mcp.tools.bsl;

import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.Paging;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;

public class ReadModuleTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    /**
     * U+FEFF — BOM, которым 1С предваряет .bsl. Записан числом намеренно: сам символ
     * невидим, и литерал в исходнике невозможно ни прочитать, ни надёжно отредактировать.
     */
    private static final char BOM = (char) 0xFEFF;

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final EditorBuffers buffers;

    @Inject
    public ReadModuleTool() {
        this(() -> ResourcesPlugin.getWorkspace().getRoot());
    }

    public ReadModuleTool(Supplier<IWorkspaceRoot> rootSupplier) {
        this(rootSupplier, new EditorBuffers());
    }

    /** Test seam: свой источник состояния редакторов. */
    public ReadModuleTool(Supplier<IWorkspaceRoot> rootSupplier, EditorBuffers buffers) {
        this.rootSupplier = rootSupplier;
        this.buffers = buffers;
    }

    @Override public String name() { return "read_module"; }
    @Override public String description() {
        return "Read BSL text or inclusive line range. Hash covers the entire module. If it is open in an editor with unsaved changes, content is the "
             + "editor text (dirtyBuffer=true, sha256 of that text, diskSha256 of the file); write_module refuses "
             + "until the editor is saved.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> projectProp = new LinkedHashMap<>(); projectProp.put("type", "string");
        Map<String, Object> pathProp = new LinkedHashMap<>(); pathProp.put("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("project", ToolProperty.described(projectProp, "EDT workspace project name"));
        properties.put("path", ToolProperty.described(pathProp, "Project-relative BSL module path"));
        properties.put("startLine", Map.of("type", "integer", "minimum", 1, "description", "First line, inclusive"));
        properties.put("endLine", Map.of("type", "integer", "minimum", 1, "description", "Last line, inclusive"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("project", "path"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String projectName = stringArg(args, "project");
        String path = stringArg(args, "path");
        if (!path.endsWith(".bsl")) {
            throw new ToolException("not a BSL module: " + path);
        }

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists()) {
            throw new ToolException("project '" + projectName + "' not found");
        }
        IFile file = project.getFile(path);
        if (!file.exists()) {
            throw new ToolException("module '" + path + "' not found in project '" + projectName + "'");
        }

        String charsetName;
        try {
            charsetName = file.getCharset();
        } catch (CoreException e) {
            throw new ToolException("failed to detect charset: " + e.getMessage());
        }
        Charset charset;
        try {
            charset = Charset.forName(charsetName);
        } catch (RuntimeException e) {
            throw new ToolException("unsupported charset: " + charsetName);
        }

        // Хеш — от байтов файла как есть (с BOM): по нему write_module(expectedHash) отличает
        // «файл изменился после чтения» от «содержимое то же».
        byte[] raw;
        try (InputStream in = file.getContents()) {
            raw = in.readAllBytes();
        } catch (IOException | CoreException e) {
            throw new ToolException("failed to read: " + e.getMessage());
        }
        // Несохранённые правки в открытом редакторе: клиент должен видеть то, что видно в окне.
        // Чтение не отказывает при занятом UI: откат на диск с предупреждением (запись по-прежнему отказывает).
        EditorBuffers.Lenient lenient = buffers.readLenient(file);
        Optional<BufferState> editor = lenient.state();
        if (lenient.warning() != null) ToolWarnings.add(lenient.warning());
        boolean dirty = editor.isPresent() && editor.get().dirty();
        String diskText = new String(raw, charset);
        boolean diskBom = !diskText.isEmpty() && diskText.charAt(0) == BOM;
        StringBuilder sb = new StringBuilder(dirty && editor.get().text() != null ? editor.get().text() : diskText);
        if (dirty && sb.length() > 0 && sb.charAt(0) == BOM) sb.deleteCharAt(0);
        int newlineCount = 0;
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '\n' || (c == '\r' && (i + 1 == sb.length() || sb.charAt(i + 1) != '\n'))) newlineCount++;
        }
        // 1С пишет .bsl с BOM. При чтении в UTF-8 он приезжает первым символом (U+FEFF) и
        // ломает всё, что смотрит на начало модуля (сравнение первой строки, парсинг директив
        // «&НаКлиенте», поиск «Процедура»). Снимаем его из content, а сам факт наличия отдаём
        // отдельным полем — write_module по нему восстановит BOM и не изменит кодировку файла.
        boolean hasBom = dirty ? diskBom : sb.length() > 0 && sb.charAt(0) == BOM;
        if (!dirty && hasBom) sb.deleteCharAt(0);

        int lineCount = sb.length() == 0 ? 0 : newlineCount + 1;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("project", projectName);
        out.put("path", path);
        out.put("charset", charsetName);
        boolean ranged = args.containsKey("startLine") || args.containsKey("endLine");
        int start = Paging.integer(args, "startLine", 1, 1);
        int end = Paging.integer(args, "endLine", Integer.MAX_VALUE, 1);
        if (end < start) throw new ToolException("endLine должен быть не меньше startLine");
        String content = sb.toString();
        if (ranged) {
            int from = afterLines(content, 0, start - 1);
            int to = afterLines(content, from, end - start + 1);
            content = content.substring(from, to);
            out.put("nextStartLine", end < lineCount ? end + 1 : null);
            out.put("totalLines", lineCount);
        }
        out.put("content", content);
        out.put("lineCount", lineCount);
        out.put("hasBom", hasBom);
        if (dirty) {
            // sha256 относится к возвращённому тексту (текст редактора), а не к файлу: так хеш и content согласованы.
            out.put("sha256", sha256Hex(((hasBom ? String.valueOf(BOM) : "") + sb).getBytes(charset)));
            out.put("diskSha256", sha256Hex(raw));
            out.put("dirtyBuffer", true);
            ToolWarnings.add("модуль '" + path + "' открыт в редакторе с несохранёнными правками: content - текст "
                + "редактора, а не файла на диске; write_module откажется писать, пока редактор не сохранён");
        } else {
            out.put("sha256", sha256Hex(raw));
            if (editor.isPresent()) {
                out.put("editorOpen", true);
                if (!editor.get().synchronizedWithDisk()) {
                    out.put("bufferOutOfSync", true);
                    ToolWarnings.add("редактор модуля '" + path + "' не синхронизирован с диском (файл изменён "
                        + "снаружи): content - текст с диска");
                }
            }
        }
        return out;
    }

    /** Смещение начала следующей строки с сохранением исходных разделителей строк. */
    private static int afterLines(String content, int pos, int count) {
        while (count > 0 && pos < content.length()) {
            char c = content.charAt(pos++);
            if (c == '\r' && pos < content.length() && content.charAt(pos) == '\n') pos++;
            if (c == '\r' || c == '\n') count--;
        }
        return pos;
    }

    /** SHA-256 байтов в нижнем регистре hex. */
    static String sha256Hex(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 недоступен в JRE", e);   // обязателен для любой JRE
        }
    }

    static String stringArg(Map<String, Object> args, String key) throws ToolException {
        Object v = (args == null) ? null : args.get(key);
        if (!(v instanceof String) || ((String) v).isEmpty()) {
            throw new ToolException("missing or empty '" + key + "' argument");
        }
        return (String) v;
    }
}
