package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Optional;
import org.eclipse.core.resources.IFile;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Состояние открытого в редакторе файла: правки в окне EDT, ещё не сохранённые на диск. Запись в файл
 * поверх них молча стирала бы работу пользователя, а чтение с диска отдавало бы клиенту не тот текст,
 * который виден в окне.
 *
 * <p>Два источника. Основной: список открытых редакторов workbench ({@link OpenEditors}), потому что
 * редактор BSL и редактор форм EDT не подключены к {@code ITextFileBufferManager}. Второй:
 * {@code org.eclipse.core.filebuffers} ({@link FileBuffersGateway}), для редакторов на файловых буферах.
 * Несохранённый буфер любого из них важнее. Нет окна или бандлов: «буфера нет». Сбой самой проверки:
 * {@link ToolException}, запись вслепую не идёт.
 */
public class EditorBuffers {

    /**
     * Текст буфера ({@code null}, если редактор не текстовый или текст недоступен), признак
     * несохранённых правок и совпадение с диском.
     */
    public record BufferState(String text, boolean dirty, boolean synchronizedWithDisk) { }

    private final OpenEditors editors;

    public EditorBuffers() {
        this(new OpenEditors());
    }

    /** Test seam: свой опрос редакторов workbench. */
    public EditorBuffers(OpenEditors editors) {
        this.editors = editors;
    }

    /** Буфер файла, если он открыт; {@link Optional#empty()}, если нет окна, бандлов или буфера. */
    public Optional<BufferState> read(IFile file) throws ToolException {
        Optional<BufferState> editor = editors.find(file);
        if (editor.isPresent() && editor.get().dirty()) {
            return editor;
        }
        Optional<BufferState> buffer = fileBuffer(file);
        if (buffer.isPresent() && buffer.get().dirty()) {
            return buffer;
        }
        return editor.isPresent() ? editor : buffer;
    }

    /** Итог чтения без отказа: буфер (если определён) и предупреждение, если проверить редактор не удалось. */
    public record Lenient(Optional<BufferState> state, String warning) { }

    /**
     * Буфер файла для чтения: сбой проверки (интерфейс EDT занят, прервано) не отказ, а откат на диск с
     * предупреждением. Запись так не читает — {@link #requireSaved} и {@link #read} по-прежнему отказывают.
     */
    public Lenient readLenient(IFile file) {
        try {
            return new Lenient(read(file), null);
        } catch (ToolException e) {
            return new Lenient(Optional.empty(), "не удалось проверить, открыт ли файл '" + file.getFullPath()
                + "' в редакторе (" + e.getMessage() + "): content прочитан с диска и может не совпадать с текстом "
                + "несохранённого редактора");
        }
    }

    /** Отказ, если файл открыт в редакторе с несохранёнными правками. */
    public void requireSaved(IFile file) throws ToolException {
        Optional<BufferState> state = read(file);
        if (state.isPresent() && state.get().dirty()) {
            throw new ToolException("module '" + file.getFullPath() + "' has unsaved changes in an open EDT "
                + "editor; refusing to overwrite them. Save or close the editor and repeat the call "
                + "(read_module shows the editor text). Nothing was written");
        }
    }

    private Optional<BufferState> fileBuffer(IFile file) throws ToolException {
        try {
            Optional<BufferState> state = lookup(file);
            return state == null ? Optional.empty() : state;
        } catch (LinkageError e) {
            return Optional.empty();   // бандла org.eclipse.core.filebuffers нет: файловых буферов нет
        } catch (RuntimeException e) {
            throw new ToolException("не удалось проверить буфер редактора файла '" + file.getFullPath() + "' (" + e
                + "). Ничего не записано, повторите вызов");
        }
    }

    /** Обращение к менеджеру файловых буферов; точка подмены в тестах. */
    protected Optional<BufferState> lookup(IFile file) {
        return FileBuffersGateway.read(file);
    }
}
