package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

/** Текст исходника с учётом несохранённых правок редактора EDT. */
public final class SourceText {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private SourceText() { }

    public static IProject project(Object value) throws ToolException {
        if (!(value instanceof String name) || name.isBlank() || !Path.ROOT.isValidSegment(name)) {
            throw new ToolException("Укажите имя проекта EDT");
        }
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (!project.isAccessible()) throw new ToolException("Проект недоступен: " + name);
        return project;
    }

    public static IFile module(IProject project, Object value) throws ToolException {
        return file(project,value,".bsl");
    }

    public static IFile file(IProject project, Object value, String suffix) throws ToolException {
        if (!(value instanceof String name) || !name.toLowerCase(java.util.Locale.ROOT).endsWith(suffix)) {
            throw new ToolException("Укажите путь к файлу " + suffix + " внутри проекта");
        }
        var path = new Path(name);
        if (path.isAbsolute() || path.getDevice() != null || name.contains("\\") || !path.toPortableString().equals(name)
                || java.util.Arrays.stream(name.split("/")).anyMatch(s -> s.equals("..") || s.equals("."))) {
            throw new ToolException("Требуется относительный путь внутри проекта");
        }
        var file = project.getFile(path);
        if (!file.isAccessible()) throw new ToolException("Модуль недоступен: " + name);
        return file;
    }

    public static String read(IFile file, EditorBuffers buffers) throws ToolException {
        try {
            if (file.getProject().getLocation() == null || file.getLocation() == null
                    || !file.getLocation().toFile().toPath().toRealPath().startsWith(
                        file.getProject().getLocation().toFile().toPath().toRealPath())) {
                throw new ToolException("Исходник вне каталога проекта: " + file.getProjectRelativePath());
            }
            var state = buffers.read(file);
            if (state.isPresent() && state.get().dirty()) {
                var text = state.get().text();
                if (text == null) throw new ToolException("Несохранённый текст недоступен");
                if (text.length() > MAX_BYTES) throw new ToolException("Слишком большой текст редактора");
                return stripBom(text);
            }
            if (Files.size(file.getLocation().toFile().toPath()) > MAX_BYTES) throw new ToolException("Файл больше 16 МиБ");
            try (var stream = file.getContents()) {
                var bytes = stream.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new ToolException("Файл больше 16 МиБ");
                return stripBom(new String(bytes, Charset.forName(file.getCharset())));
            }
        } catch (CoreException | IOException e) {
            throw new ToolException("Ошибка чтения " + file.getProjectRelativePath(), e);
        }
    }
    private static String stripBom(String text) { return text.startsWith("\uFEFF") ? text.substring(1) : text; }
}
