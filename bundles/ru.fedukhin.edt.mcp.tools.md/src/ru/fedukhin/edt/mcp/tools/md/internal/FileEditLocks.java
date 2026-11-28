package ru.fedukhin.edt.mcp.tools.md.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;

/**
 * Внутрипроцессный замок на файл метаданных: цикл «чтение, правка, запись» одного файла идёт
 * строго по очереди.
 *
 * <p>Без него параллельные вызовы читали одну версию файла и затирали правки друг друга: живой
 * зонд дал потерю 6–8 из 10 {@code add_attribute} при ответе «успех» (находка A13).
 *
 * <ul>
 * <li>Замок свой на каждый файл, а не полосатый: разные файлы не блокируют друг друга даже при
 * совпадении хэша, и порядок захвата нескольких файлов не зависит от номеров полос.</li>
 * <li>Ключ: путь на диске без регистра. На NTFS {@code X.mdo} и {@code x.mdo} один файл; на
 * регистрозависимой ФС совпадение даст лишь лишнее ожидание, а не потерю.</li>
 * <li>Замок реентерабелен: инструмент держит его на время правки нескольких файлов и вызывает
 * редактор, берущий тот же замок.</li>
 * <li>Ожидание ограничено. Истёк предел: отказ {@link ToolException}, записи мимо замка нет.</li>
 * <li>Несколько файлов одной операцией берутся только через {@link #withLocks}: порядок по ключу
 * фиксирован, встречных захватов нет.</li>
 * </ul>
 *
 * <p>Состояние статическое намеренно: у каждого бандла свой Guice-инжектор, а файл один на всех.
 * Класс в Guice не биндится. Записи EDT из BM-модели замок не покрывает, это запись самого EDT.
 */
public final class FileEditLocks {

    /** Предел ожидания замка по умолчанию. */
    public static final long DEFAULT_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(30);

    /** Предел ожидания импорта прошлой правки под замком. */
    static final long IMPORT_WAIT_MILLIS = TimeUnit.SECONDS.toMillis(10);

    private static final Map<String, Entry> LOCKS = new ConcurrentHashMap<>();

    private FileEditLocks() { }

    /** Замок и число его пользователей: запись живёт в карте, пока кто-то держит или ждёт её. */
    private static final class Entry {
        final ReentrantLock lock = new ReentrantLock();
        int users;
    }

    /** {@link #withLock(IFile, long, Callable)} с пределом {@value #DEFAULT_TIMEOUT_MILLIS} мс. */
    public static <T> T withLock(IFile file, Callable<T> body) throws ToolException {
        return withLocks(List.of(file), DEFAULT_TIMEOUT_MILLIS, body);
    }

    /** Выполняет {@code body} под замком файла; вся последовательность чтения и записи внутри. */
    public static <T> T withLock(IFile file, long timeoutMillis, Callable<T> body) throws ToolException {
        return withLocks(List.of(file), timeoutMillis, body);
    }

    /** {@link #withLocks(Collection, long, Callable)} с пределом {@value #DEFAULT_TIMEOUT_MILLIS} мс. */
    public static <T> T withLocks(Collection<IFile> files, Callable<T> body) throws ToolException {
        return withLocks(files, DEFAULT_TIMEOUT_MILLIS, body);
    }

    /**
     * Выполняет {@code body} под замками всех файлов. Порядок захвата определяется ключами, а не
     * порядком в коллекции, поэтому два вызова с одними файлами не встают друг против друга.
     * Предел общий на всю операцию. Отказ на любом файле отпускает уже взятые.
     */
    public static <T> T withLocks(Collection<IFile> files, long timeoutMillis, Callable<T> body)
            throws ToolException {
        TreeMap<String, IFile> ordered = new TreeMap<>();
        for (IFile file : files) {
            ordered.putIfAbsent(keyOf(file), file);
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        List<String> held = new ArrayList<>(ordered.size());
        try {
            for (Map.Entry<String, IFile> e : ordered.entrySet()) {
                acquire(e.getKey(), e.getValue(), deadline, timeoutMillis);
                held.add(e.getKey());
            }
            awaitPreviousImport(ordered.values());
            return call(body);
        } finally {
            for (int i = held.size() - 1; i >= 0; i--) {
                release(held.get(i));
            }
        }
    }

    /**
     * Следующая правка файла ждёт, пока модель примет предыдущую: запись посреди импорта того же файла оставляла модель без
     * последней правки при верном файле на диске (живой зонд 1.28.0: 10 параллельных {@code add_attribute}, диск 10,
     * модель 9, повторного импорта нет). Предел короткий: замок держат другие вызовы; вышел — пишем, как раньше, и говорим.
     */
    private static void awaitPreviousImport(Collection<IFile> files) {
        Set<String> projects = new LinkedHashSet<>();
        for (IFile file : files) {
            if (file.getProject() != null && file.getProject().getName() != null) projects.add(file.getProject().getName());
        }
        for (String project : projects) {
            try {
                if (awaitImport(file(files, project), IMPORT_WAIT_MILLIS) == EdtImportJobs.Outcome.TIMEOUT) {
                    ToolWarnings.add("модель EDT ещё принимает прошлую правку проекта " + project + " (ждали "
                        + IMPORT_WAIT_MILLIS / 1000 + " с): эта правка записана поверх, сверьте объект через get_md_object");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static IFile file(Collection<IFile> files, String project) {
        for (IFile file : files) {
            if (file.getProject() != null && project.equals(file.getProject().getName())) return file;
        }
        throw new IllegalStateException(project);
    }

    private static EdtImportJobs.Outcome awaitImport(IFile file, long limitMs) throws InterruptedException {
        return BmSyncWaiter.awaitImport(file.getProject(), limitMs);
    }

    /** Ключ замка: путь на диске без регистра; вне файловой системы, путь в workspace. */
    static String keyOf(IFile file) throws ToolException {
        IPath location = file.getLocation();
        if (location != null) {
            return canonical(location).toLowerCase(Locale.ROOT);
        }
        IPath fullPath = file.getFullPath();
        if (fullPath == null) {
            throw new ToolException("cannot lock file '" + file.getName() + "': it has no path; nothing was written");
        }
        return fullPath.toString().toLowerCase(Locale.ROOT);
    }

    private static String canonical(IPath location) {
        try {
            return location.toFile().getCanonicalPath();
        } catch (IOException e) {
            return location.toString() + " (" + e.getClass().getSimpleName() + ")";
        }
    }

    /** Сколько файлов сейчас под замком или в ожидании: для проверки, что карта не течёт. */
    public static int activeLocks() {
        return LOCKS.size();
    }

    private static void acquire(String key, IFile file, long deadline, long timeoutMillis) throws ToolException {
        Entry entry = LOCKS.compute(key, (k, e) -> {
            Entry current = e == null ? new Entry() : e;
            current.users++;
            return current;
        });
        boolean locked = false;
        try {
            locked = entry.lock.tryLock(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (!locked) {
                throw new ToolException("файл '" + file.getFullPath() + "' занят другой операцией (другой вызов MCP "
                    + "или ожидание сборки): замок не освободился за " + timeoutMillis
                    + " мс. Ничего не записано, повторите вызов");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("прервано ожидание замка файла '" + file.getFullPath()
                + "'. Ничего не записано");
        } finally {
            if (!locked) {
                forget(key);
            }
        }
    }

    private static void release(String key) {
        LOCKS.get(key).lock.unlock();
        forget(key);
    }

    private static void forget(String key) {
        LOCKS.compute(key, (k, e) -> --e.users == 0 ? null : e);
    }

    private static <T> T call(Callable<T> body) throws ToolException {
        try {
            return body.call();
        } catch (ToolException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolException("file edit failed: " + e.getMessage(), e);
        }
    }
}
