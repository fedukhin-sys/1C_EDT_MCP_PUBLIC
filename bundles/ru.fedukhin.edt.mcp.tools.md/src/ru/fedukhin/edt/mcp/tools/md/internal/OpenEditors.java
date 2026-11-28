package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.core.resources.IFile;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers.BufferState;

/**
 * Открытый редактор файла и его несохранённые правки по списку редакторов окон workbench. Это основной
 * источник: редактор BSL (Xtext) и редактор форм EDT не подключены к {@code ITextFileBufferManager}, поэтому
 * {@link FileBuffersGateway} их не видит.
 *
 * <p>Три исхода {@link #find}:
 * <ul>
 * <li>нет workbench (headless) или нет его бандлов ({@link LinkageError}): проверки нет, {@code empty};</li>
 * <li>редактор найден или не найден: {@code Optional};</li>
 * <li>интерфейс не ответил за {@link #LIMIT_MILLIS}, поток прерван, обход упал: {@link ToolException}
 * «не удалось проверить редактор, ничего не записано, повторите». Писать вслепую поверх возможных
 * несохранённых правок нельзя.</li>
 * </ul>
 * UI-поток не блокируется: запрос уходит в {@code asyncExec}, ожидание ограничено. Подменяется в тестах
 * переопределением {@link #probe}.
 */
public class OpenEditors {

    /** Предел ожидания ответа UI-потока. */
    public static final long LIMIT_MILLIS = 3000;

    public Optional<BufferState> find(IFile file) throws ToolException {
        try {
            Optional<BufferState> state = probe(file);
            return state == null ? Optional.empty() : state;
        } catch (TimeoutException e) {
            throw new ToolException("не удалось проверить, открыт ли файл '" + file.getFullPath() + "' в редакторе с "
                + "несохранёнными правками: интерфейс EDT не ответил за " + LIMIT_MILLIS
                + " мс. Ничего не записано, повторите вызов");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("прервана проверка открытых редакторов для '" + file.getFullPath()
                + "'. Ничего не записано, повторите вызов");
        } catch (LinkageError e) {
            return Optional.empty();   // нет бандла workbench: открытых редакторов нет
        } catch (RuntimeException e) {
            throw new ToolException("не удалось проверить редактор файла '" + file.getFullPath() + "' (" + e
                + "). Ничего не записано, повторите вызов");
        }
    }

    /** Несохранённые редакторы исходников могут содержать новые ссылки или правки удаляемого объекта. */
    static java.util.List<String> dirtySources(java.util.List<org.eclipse.core.resources.IProject> scope) throws ToolException {
        try {
            return WorkbenchProbe.inspect(editors -> editors.stream().filter(EditorRef::dirty).map(EditorRef::file)
                    .filter(f -> f != null && scope.contains(f.getProject()) && f.getProjectRelativePath().segmentCount() > 1
                            && "src".equals(f.getProjectRelativePath().segment(0)))
                    .map(f -> f.getFullPath().toPortableString()).distinct().sorted().toList(), java.util.List.of(), LIMIT_MILLIS);
        } catch (NoClassDefFoundError e) {
            return java.util.List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("Прервана проверка несохранённых редакторов", e);
        } catch (TimeoutException | RuntimeException e) {
            throw new ToolException("Не удалось проверить несохранённые редакторы", e);
        }
    }

    /** Открытый редактор: файл на входе, признак несохранённых правок и текст документа (если он есть). */
    public interface EditorRef {
        IFile file();

        boolean dirty();

        /** Текст документа редактора; {@code null} у нетекстовых редакторов. */
        String text();
    }

    /** Редактор файла среди данных: несохранённый важнее чистого. */
    public static Optional<BufferState> scan(Iterable<? extends EditorRef> references, IFile file) {
        BufferState clean = null;
        for (EditorRef reference : references) {
            IFile opened = reference.file();
            if (opened == null || opened.getFullPath() == null || !opened.getFullPath().equals(file.getFullPath())) {
                continue;
            }
            if (reference.dirty()) {
                return Optional.of(new BufferState(reference.text(), true, false));
            }
            if (clean == null) {
                clean = new BufferState(null, false, true);
            }
        }
        return Optional.ofNullable(clean);
    }

    /** Опрос редакторов окон; точка подмены в тестах. */
    protected Optional<BufferState> probe(IFile file) throws TimeoutException, InterruptedException {
        return WorkbenchProbe.find(file, LIMIT_MILLIS);
    }

    /** Все классы workbench и SWT здесь: загрузка без бандлов даёт {@link LinkageError}. */
    public static final class WorkbenchProbe {
        private WorkbenchProbe() {
        }

        static Optional<BufferState> find(IFile file, long limitMillis) throws TimeoutException, InterruptedException {
            return inspect(editors -> scan(editors, file), Optional.empty(), limitMillis);
        }

        static <T> T inspect(java.util.function.Function<java.util.List<EditorRef>, T> read, T fallback, long limitMillis)
                throws TimeoutException, InterruptedException {
            if (!org.eclipse.ui.PlatformUI.isWorkbenchRunning()) {
                return fallback;
            }
            org.eclipse.ui.IWorkbench workbench = org.eclipse.ui.PlatformUI.getWorkbench();
            org.eclipse.swt.widgets.Display display = workbench.getDisplay();
            if (display == null || display.isDisposed()) {
                return fallback;
            }
            AtomicReference<Object> result = new AtomicReference<>();
            Runnable task = () -> {
                try {
                    result.set(read.apply(allEditors(workbench)));
                } catch (RuntimeException | LinkageError e) {
                    result.set(e);
                }
            };
            if (Thread.currentThread() == display.getThread()) {
                task.run();
            } else {
                CountDownLatch done = new CountDownLatch(1);
                display.asyncExec(() -> {
                    try {
                        task.run();
                    } finally {
                        done.countDown();
                    }
                });
                if (!done.await(limitMillis, TimeUnit.MILLISECONDS)) {
                    throw new TimeoutException("UI thread did not answer in " + limitMillis + " ms");
                }
            }
            Object value = result.get();
            if (value instanceof RuntimeException) {
                throw (RuntimeException) value;
            }
            if (value instanceof LinkageError) {
                throw (LinkageError) value;
            }
            @SuppressWarnings("unchecked")
            T state = (T) value;
            return state;
        }

        private static java.util.List<EditorRef> allEditors(org.eclipse.ui.IWorkbench workbench) {
            java.util.List<EditorRef> all = new java.util.ArrayList<>();
            for (org.eclipse.ui.IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                for (org.eclipse.ui.IWorkbenchPage page : window.getPages()) {
                    for (org.eclipse.ui.IEditorReference reference : page.getEditorReferences()) {
                        all.add(new Ref(reference));
                    }
                }
            }
            return all;
        }

        /** Редактор workbench как {@link EditorRef}. */
        private static final class Ref implements EditorRef {
            private final org.eclipse.ui.IEditorReference reference;

            Ref(org.eclipse.ui.IEditorReference reference) {
                this.reference = reference;
            }

            @Override
            public IFile file() {
                try {
                    org.eclipse.ui.IEditorInput input = reference.getEditorInput();
                    return input == null ? null : input.getAdapter(IFile.class);
                } catch (org.eclipse.ui.PartInitException e) {
                    return null;
                }
            }

            @Override
            public boolean dirty() {
                return reference.isDirty();
            }

            @Override
            public String text() {
                try {
                    org.eclipse.ui.IEditorInput input = reference.getEditorInput();
                    org.eclipse.ui.IEditorPart part = reference.getEditor(false);
                    if (part instanceof org.eclipse.ui.texteditor.ITextEditor) {
                        org.eclipse.ui.texteditor.IDocumentProvider provider =
                            ((org.eclipse.ui.texteditor.ITextEditor) part).getDocumentProvider();
                        org.eclipse.jface.text.IDocument document = provider == null ? null : provider.getDocument(input);
                        return document == null ? null : document.get();
                    }
                } catch (org.eclipse.ui.PartInitException e) {
                    return null;
                }
                return null;   // не текстовый редактор (редактор форм): текста нет
            }
        }
    }
}
