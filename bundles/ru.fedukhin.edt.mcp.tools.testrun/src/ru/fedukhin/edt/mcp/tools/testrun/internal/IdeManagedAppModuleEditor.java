package ru.fedukhin.edt.mcp.tools.testrun.internal;

import jakarta.inject.Singleton;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslMasker;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;

/**
 * Редактор файла {@code <project>/src/Configuration/ManagedApplicationModule.bsl} через прямое
 * файловое I/O. Вставляет/удаляет вызов раннера между маркерами
 * {@link TestRunnerInstaller#MARKER_BEGIN} / {@link TestRunnerInstaller#MARKER_END},
 * что обеспечивает идемпотентность установки/удаления без воздействия на остальной текст файла.
 *
 * <p>В конфигурации {@code ПриНачалеРаботыСистемы} в модуле может уже быть (типовое определение БСП):
 * второе определение того же имени ломает компиляцию модуля, а деплой при этом проходит. Поэтому
 * вызов вставляется <b>первой строкой тела</b> готовой процедуры (после объявлений {@code Перем}),
 * а свою процедуру редактор дописывает только когда готовой нет. Поиск идёт по тексту без
 * комментариев и строк ({@link BslMasker}): имя в комментарии определением не считается.
 */
@Singleton
public class IdeManagedAppModuleEditor implements TestRunnerInstaller.ManagedAppModuleEditor {

    private final EditorBuffers buffers = new EditorBuffers();

    private static final String MARKER_BEGIN = TestRunnerInstaller.MARKER_BEGIN;
    private static final String MARKER_END   = TestRunnerInstaller.MARKER_END;
    private static final String MODULE_PATH  = "src/Configuration/ManagedApplicationModule.bsl";

    /**
     * Метка в строке BEGIN: перед блоком редактор добавил перевод строки, потому что файл не кончался им.
     * {@link #removeMarkerBlock} при метке снимает и этот перевод строки - файл возвращается побайтно.
     * Блоки без метки (поставленные прежними версиями или в файл с переводом строки в конце) снимаются как раньше.
     */
    static final String SEPARATOR_TAG = " (eol)";

    /** Метка в строке BEGIN: файла модуля до установки не было, и снятие удаляет его, если в нём ничего больше нет. */
    static final String CREATED_TAG = " (new)";

    private static final String CONFIGURATION_MDO = "src/Configuration/Configuration.mdo";

    /** Строка признака модуля в блоке {@code extension}: только {@code Extended} (заимствованный и изменённый). */
    private static final Pattern MODULE_MARK = Pattern.compile(
        "(?m)^[ \\t]*<managedApplicationModule>Extended</managedApplicationModule>\\r?\\n");

    /** Определение обработчика старта: русский и английский синтаксис. */
    private static final Pattern ON_START = Pattern.compile(
        "(?iU)(?<![\\p{L}\\p{N}_])(?:Процедура|Procedure)\\s+(?:ПриНачалеРаботыСистемы|OnStart)\\s*\\(");

    /** Начало объявления переменной в теле процедуры (строка уже без отступа). */
    private static final Pattern VAR_DECLARATION = Pattern.compile("(?iU)(?:Перем|Var)(?![\\p{L}\\p{N}_]).*");

    @Override
    public boolean hasMarker(IProject project) {
        Path file = resolveModulePath(project);
        if (!Files.exists(file)) return false;
        try {
            return Files.readString(file, StandardCharsets.UTF_8).contains(MARKER_BEGIN);
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void appendConfigurationHandler(IProject project) throws ToolException {
        underLock(project, () -> appendConfigurationHandlerLocked(project));
    }

    private void appendConfigurationHandlerLocked(IProject project) throws ToolException {
        String call = BslRunnerTemplates.handlerCall(TestRunnerInstaller.clientModule(project.getName()));
        String existing = readExisting(project);
        if (existing.contains(MARKER_BEGIN)) {
            return; // уже установлено — идемпотентен
        }
        String masked = BslMasker.mask(existing);
        Matcher onStart = ON_START.matcher(masked);
        if (!onStart.find()) {
            append(project, existing, BslRunnerTemplates.handlerProcedureForConfiguration(
                TestRunnerInstaller.clientModule(project.getName())));
            return;
        }
        int afterOpenParen = onStart.end();
        if (onStart.find()) {
            throw new ToolException("в ManagedApplicationModule.bsl больше одного определения "
                + "ПриНачалеРаботыСистемы/OnStart: компиляция модуля уже сломана, а вставить вызов раннера "
                + "можно только в одно. Оставьте одно определение и повторите install_test_runner");
        }
        write(project, insertIntoHandler(existing, masked, afterOpenParen, call));
    }

    @Override
    public void appendExtensionHandler(IProject project) throws ToolException {
        underLock(project, () -> appendExtensionHandlerLocked(project));
    }

    private void appendExtensionHandlerLocked(IProject project) throws ToolException {
        String existing = readExisting(project);
        if (existing.contains(MARKER_BEGIN)) {
            return; // уже установлено — идемпотентен
        }
        append(project, existing, BslRunnerTemplates.handlerProcedureForExtension(
            TestRunnerInstaller.clientModule(project.getName())));
    }

    @Override
    public void removeMarkerBlock(IProject project) throws ToolException {
        underLock(project, () -> removeMarkerBlockLocked(project));
    }

    private void removeMarkerBlockLocked(IProject project) throws ToolException {
        Path file = resolveModulePath(project);
        if (!Files.exists(file)) return;
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolException("can't read ManagedApplicationModule.bsl: " + e.getMessage(), e);
        }
        int start = text.indexOf(MARKER_BEGIN);
        if (start < 0) return;
        int end = text.indexOf(MARKER_END, start);
        if (end < 0) {
            throw new ToolException("found " + MARKER_BEGIN + " but no matching " + MARKER_END
                    + " in ManagedApplicationModule.bsl");
        }
        int afterEnd = end + MARKER_END.length();
        // заглатываем один завершающий перевод строки, чтобы не накапливались пустые строки
        if (afterEnd < text.length() && text.charAt(afterEnd) == '\r') afterEnd++;
        if (afterEnd < text.length() && text.charAt(afterEnd) == '\n') afterEnd++;
        int cut = start;
        if (text.startsWith(MARKER_BEGIN + SEPARATOR_TAG, start)) {   // снимаем и добавленный нами перевод строки
            if (cut > 0 && text.charAt(cut - 1) == '\n') cut--;
            if (cut > 0 && text.charAt(cut - 1) == '\r') cut--;
        }
        String rest = text.substring(0, cut) + text.substring(afterEnd);
        if (rest.isBlank() && text.startsWith(MARKER_BEGIN + CREATED_TAG, start)) {
            delete(project, file);
        } else {
            write(project, rest);
        }
    }

    /** Файл создан установкой и пуст без блока: снятие возвращает проект к виду до установки. */
    private void delete(IProject project, Path file) throws ToolException {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new ToolException("can't delete ManagedApplicationModule.bsl: " + e.getMessage(), e);
        }
        refresh(project, "удалён");
    }

    /**
     * EDT сама ставит в {@code Configuration.mdo} расширения {@code <managedApplicationModule>Extended}, увидев модуль.
     * Файла нет, а признак остался: снятие раннера оставило бы изменённый {@code Configuration.mdo}. Правка точечная, строка
     * целиком: остальной файл не трогаем. Смена формата файла записью EDT не откатывается: у проекта, выгруженного EDT,
     * формат тот же, и после снятия файл совпадает побайтно.
     */
    @Override
    public void dropModuleMarkIfModuleGone(IProject project) throws ToolException {
        if (Files.exists(resolveModulePath(project))) return;
        Path mdo = Path.of(project.getLocation().toOSString(), "src", "Configuration", "Configuration.mdo");
        if (!Files.exists(mdo)) return;
        IFile resource = project.getFile(CONFIGURATION_MDO);
        if (resource == null) {
            dropModuleMark(mdo, null);
            return;
        }
        FileEditLocks.withLock(resource, () -> {
            dropModuleMark(mdo, resource);
            return null;
        });
    }

    private static void dropModuleMark(Path mdo, IFile resource) throws ToolException {
        try {
            String text = Files.readString(mdo, StandardCharsets.UTF_8);
            String cleaned = MODULE_MARK.matcher(text).replaceFirst("");
            if (cleaned.equals(text)) return;
            Files.writeString(mdo, cleaned, StandardCharsets.UTF_8);
            if (resource != null) resource.refreshLocal(IResource.DEPTH_ZERO, null);
        } catch (IOException | CoreException e) {
            throw new ToolException("can't update Configuration.mdo: " + e.getMessage(), e);
        }
    }

    // -------------------------------------------------------------------------

    /**
     * Вставляет блок с маркерами первой строкой тела: сразу за строкой заголовка процедуры либо
     * за последним из идущих подряд объявлений {@code Перем} (пустые строки и комментарии между
     * ними не мешают).
     */
    private static String insertIntoHandler(String text, String masked, int afterOpenParen, String call)
            throws ToolException {
        int closeParen = masked.indexOf(')', afterOpenParen);
        int headerEol = closeParen < 0 ? -1 : lineEnd(masked, closeParen);
        if (headerEol < 0 || headerEol >= text.length()) {
            throw new ToolException("не удалось разобрать заголовок ПриНачалеРаботыСистемы в "
                + "ManagedApplicationModule.bsl: нет закрывающей скобки или тела процедуры");
        }
        int bodyStart = skipLineBreak(text, headerEol);
        String newline = text.substring(headerEol, bodyStart);

        int insertAt = bodyStart;
        int cursor = bodyStart;
        while (cursor < masked.length()) {
            int eol = lineEnd(masked, cursor);
            String line = masked.substring(cursor, eol).trim();
            if (line.isEmpty()) {            // пустая строка или строка из одного комментария
                cursor = skipLineBreak(masked, eol);
                continue;
            }
            if (!VAR_DECLARATION.matcher(line).matches()) break;
            int semicolon = masked.indexOf(';', cursor);
            if (semicolon < 0) break;
            insertAt = skipLineBreak(masked, lineEnd(masked, semicolon));
            cursor = insertAt;
        }
        String prefix = insertAt > 0 && text.charAt(insertAt - 1) != '\n' && text.charAt(insertAt - 1) != '\r'
            ? newline : "";
        String begin = prefix.isEmpty() ? MARKER_BEGIN : MARKER_BEGIN + SEPARATOR_TAG;
        String block = prefix + begin + newline + "\t" + call + newline + MARKER_END + newline;
        return text.substring(0, insertAt) + block + text.substring(insertAt);
    }

    /** Индекс первого перевода строки на позиции {@code from} или позже; длина текста, если его нет. */
    private static int lineEnd(String text, int from) {
        int i = from;
        while (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r') i++;
        return i;
    }

    /** Позиция за переводом строки ({@code \r\n}, {@code \n} или {@code \r}), начинающимся в {@code at}. */
    private static int skipLineBreak(String text, int at) {
        int i = at;
        if (i < text.length() && text.charAt(i) == '\r') i++;
        if (i < text.length() && text.charAt(i) == '\n') i++;
        return i;
    }

    private String readExisting(IProject project) throws ToolException {
        Path file = resolveModulePath(project);
        if (!Files.exists(file)) return "";
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolException("can't read ManagedApplicationModule.bsl: " + e.getMessage(), e);
        }
    }

    /** Дописывает в конец файла блок с маркерами и готовой процедурой. */
    private void append(IProject project, String existing, String handlerBody) throws ToolException {
        // если файл не заканчивается переводом строки, добавляем разделитель
        String separator = (existing.isEmpty()
                || existing.endsWith("\r\n")
                || existing.endsWith("\n")) ? "" : "\r\n";
        String begin = !Files.exists(resolveModulePath(project)) ? MARKER_BEGIN + CREATED_TAG
            : separator.isEmpty() ? MARKER_BEGIN : MARKER_BEGIN + SEPARATOR_TAG;
        String block = separator + begin + "\r\n" + handlerBody + MARKER_END + "\r\n";
        write(project, existing + block);
    }

    /** Пишет файл и обновляет ресурс в workspace: иначе EDT до ручного обновления видит старый текст. */
    private void write(IProject project, String text) throws ToolException {
        Path file = resolveModulePath(project);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolException("can't write ManagedApplicationModule.bsl: " + e.getMessage(), e);
        }
        refresh(project, "записан");
    }

    private static void refresh(IProject project, String what) throws ToolException {
        IFile resource = project.getFile(MODULE_PATH);
        if (resource == null) return;
        try {
            resource.refreshLocal(IResource.DEPTH_ZERO, null);
        } catch (CoreException e) {
            throw new ToolException("ManagedApplicationModule.bsl " + what + ", но обновить ресурс в workspace не "
                + "удалось (" + e.getMessage() + "): обновите проект в EDT перед deploy_project", e);
        }
    }

    @FunctionalInterface
    private interface Step {
        void run() throws ToolException;
    }

    /**
     * Чтение, правка и запись модуля идут под замком его файла, общим с write_module и остальными
     * правками .bsl: параллельный вызов иначе читает старый текст и затирает результат.
     * Проект без ресурса модуля (заглушка в тестах) работает без замка.
     */
    private void underLock(IProject project, Step step) throws ToolException {
        IFile resource = project.getFile(MODULE_PATH);
        if (resource == null) {
            step.run();
            return;
        }
        FileEditLocks.withLock(resource, () -> {
            if (resource.exists()) {
                buffers.requireSaved(resource);   // несохранённые правки в редакторе не затираются
            }
            step.run();
            return null;
        });
    }

    private static Path resolveModulePath(IProject project) {
        return Path.of(project.getLocation().toOSString(),
                "src", "Configuration", "ManagedApplicationModule.bsl");
    }
}
