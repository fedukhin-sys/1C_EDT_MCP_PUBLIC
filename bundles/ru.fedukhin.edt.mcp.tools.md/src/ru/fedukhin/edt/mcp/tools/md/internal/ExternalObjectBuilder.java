package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.platform.services.core.dump.IExternalObjectDumper;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.TransientRetry;

/**
 * Сборка внешнего объекта в {@code .epf}/{@code .erf} штатным сервисом EDT
 * {@link IExternalObjectDumper} — тем же, что стоит за «Экспортом» в IDE.
 *
 * <p>Сервис сам выгружает объект в XML конфигуратора, находит ИБ (через приложение,
 * ассоциированное с проектом), подставляет учётку и запускает платформу. Поэтому здесь
 * нет ни строки подключения к ИБ, ни резолва {@code 1cv8.exe}, ни разбора его лога:
 * до v1.18.1 всё это делалось руками и требовало свободной служебной ИБ в аргументах.
 *
 * <p>Остаётся то, чего сервис не делает: собрать во временный {@code .part}-файл (прежний
 * результат цел при любом сбое, «dump вхолостую» не выглядит успехом), ограничить время,
 * убедиться, что файл есть, непуст и свежий, и подменить цель атомарно. Проверку
 * синтаксиса BSL не делает никто — за это отвечает {@link BuildPrecheck} до вызова.
 *
 * <p>Сеймы ({@link ObjectResolver}, сам {@link IExternalObjectDumper}) позволяют тестам
 * прогонять оркестрацию без EDT и без запуска платформы.
 */
public class ExternalObjectBuilder {

    /** Резолв EObject внешнего объекта по FQN. */
    public interface ObjectResolver {
        EObject resolve(IProject project, String fqn) throws ToolException;
    }

    /** @param outFile куда положить .epf/.erf */
    public record BuildRequest(IProject project, String fqn, Path outFile, int timeoutSeconds) { }

    public record BuildOutcome(Path epfPath, long durationMs, List<String> warnings, long sizeBytes,
                               java.time.Instant modifiedAt, String sha256, Map<String, Object> composition) { }

    /** Допуск на грубую гранулярность mtime файловых систем. */
    private static final long MTIME_TOLERANCE_MS = 2_000L;

    /** Подмена цели готовым файлом; обязана быть атомарной. */
    @FunctionalInterface
    public interface FileMover {
        void moveAtomically(Path source, Path target) throws IOException;
    }

    private final IExternalObjectDumper dumper;
    private final ObjectResolver        resolver;
    private final FileMover             mover;

    @Inject
    public ExternalObjectBuilder(IExternalObjectDumper dumper, IBmModelManager bmModelManager) {
        this(dumper, new BmObjectResolver(bmModelManager));
    }

    /** Test seam. */
    public ExternalObjectBuilder(IExternalObjectDumper dumper, ObjectResolver resolver) {
        this(dumper, resolver, (src, dst) -> Files.move(src, dst,
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }

    /** Test seam: подмена файла. */
    public ExternalObjectBuilder(IExternalObjectDumper dumper, ObjectResolver resolver,
                                 FileMover mover) {
        this.dumper   = dumper;
        this.resolver = resolver;
        this.mover    = mover;
    }

    @FunctionalInterface
    public interface PartVerifier {
        Map<String, Object> inspect(Path part) throws ToolException;
    }

    public BuildOutcome build(BuildRequest req) throws ToolException {
        return build(req, null);
    }

    public BuildOutcome build(BuildRequest req, PartVerifier verifier) throws ToolException {
        EObject object = resolver.resolve(req.project(), req.fqn());

        // EDT пишет во временный файл рядом с целью, прежний файл жив до самой подмены:
        // неудачная сборка его не уничтожает (A7). Путь /Out не совпадает с целью.
        Path target = req.outFile().toAbsolutePath().normalize();
        Path part   = partPath(target);
        var location = req.project() == null ? null : req.project().getLocation();
        Path projectRoot = location == null || location.toFile() == null ? null : location.toFile().toPath().toAbsolutePath().normalize();
        refuseInsideProjectBin(projectRoot, part);
        if (Files.exists(part)) throw new ToolException("Временный файл уже существует: " + part);

        long t0 = System.currentTimeMillis();
        try {
            dump(new BuildRequest(req.project(), req.fqn(), part, req.timeoutSeconds()), object);
            long durationMs = System.currentTimeMillis() - t0;
            verifyPart(part, t0);
            List<String> warnings = projectRoot != null && target.startsWith(projectRoot)
                    ? List.of("outPath находится в проекте EDT. Запись артефакта может запустить автосборку.")
                    : List.of();
            Map<String, Object> composition = verifier == null ? null : verifier.inspect(part);
            BuildOutcome result;
            try (var input = Files.newInputStream(part)) {
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                try (var stream = new java.security.DigestInputStream(input, digest)) {
                    long size = stream.transferTo(java.io.OutputStream.nullOutputStream());
                    result = new BuildOutcome(req.outFile(), durationMs, warnings, size,
                        Files.getLastModifiedTime(part).toInstant(), java.util.HexFormat.of().formatHex(digest.digest()), composition);
                }
            } catch (IOException | java.security.NoSuchAlgorithmException e) {
                throw new ToolException("не удалось проверить результат сборки " + target + ": " + e.getMessage(), e);
            }
            replaceTarget(part, target);
            return result;
        } finally {
            try { Files.deleteIfExists(part); } catch (IOException ignored) { /* best effort */ }
        }
    }

    /** {@code Имя.epf} → {@code UUID.part.epf} в том же каталоге (та же ФС нужна для ATOMIC_MOVE). */
    public static Path partPath(Path target) {
        String name = target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String partName = java.util.UUID.randomUUID() + ".part" + (dot > 0 ? name.substring(dot) : "");
        return target.resolveSibling(partName);
    }

    /**
     * Временный файл в {@code bin/} проекта EDT принял бы за правку и запустил автосборку
     * (в том числе зацикленную, см. заметку edt-epf-build-via-mcp), поэтому туда не пишем.
     */
    private static void refuseInsideProjectBin(Path projectRoot, Path part) throws ToolException {
        if (projectRoot == null) return;
        Path bin = projectRoot.resolve("bin");
        if (part.toAbsolutePath().normalize().startsWith(bin)) {
            throw new ToolException("outPath лежит в каталоге bin/ проекта (" + bin + "): временный "
                + "файл сборки там запустил бы автосборку EDT. Укажите outPath вне проекта, "
                + "например в каталоге _dist");
        }
    }

    /** Возврат без исключения ничего не гарантирует — верим только файлу: есть, непуст, свежий. */
    private static void verifyPart(Path part, long startedAtMs) throws ToolException {
        if (!Files.isRegularFile(part)) {
            throw new ToolException("EDT завершил выгрузку без ошибки, но файл " + part
                + " не создан; прежний результат сохранён");
        }
        try {
            if (Files.size(part) == 0) {
                throw new ToolException("EDT завершил выгрузку без ошибки, но файл " + part
                    + " пуст; прежний результат сохранён");
            }
            if (Files.getLastModifiedTime(part).toMillis() < startedAtMs - MTIME_TOLERANCE_MS) {
                throw new ToolException("файл " + part + " старше начала сборки: EDT подсунул "
                    + "кэш, а не результат; прежний результат сохранён");
            }
        } catch (IOException e) {
            throw new ToolException("не удалось прочитать " + part + ": " + e.getMessage(), e);
        }
    }

    private void replaceTarget(Path part, Path target) throws ToolException {
        try {
            mover.moveAtomically(part, target);
        } catch (AtomicMoveNotSupportedException e) {
            throw new ToolException("файловая система не поддерживает атомарную подмену "
                + target + ": сборка отвергнута, прежний файл не тронут (копировать вместо "
                + "подмены не будем)", e);
        } catch (IOException e) {
            throw new ToolException("не удалось заменить " + target + ": " + e.getMessage()
                + "; прежний файл не тронут", e);
        }
    }

    /** Сбой сервиса выгрузки, переданный как исключение, чтобы {@link TransientRetry} его оценил. */
    private static final class DumpFailure extends Exception {
        private static final long serialVersionUID = 1L;
        DumpFailure(Throwable cause) { super(cause); }
    }

    /**
     * Прогон {@link IExternalObjectDumper#dump} с ограничением по времени и одним повтором
     * при транзиентном сбое EDT ({@link TransientRetry}: «already connected» и гонка потоков синхронизации).
     *
     * <p>Первое обращение к ИБ проекта в свежем сеансе EDT переводит её в connected и при этом
     * падает {@code IllegalArgumentException "Infobase … is already connected"} (checkArgument в
     * стратегии синхронизации). Повторный вызов уже использует готовое подключение и проходит —
     * live-smoke 2026-07-17 это подтвердил. Поэтому такой отказ один раз ретраим, а не выдаём
     * наружу как ошибку сборки.
     */
    private void dump(BuildRequest req, EObject object) throws ToolException {
        try {
            TransientRetry.once(() -> {
                Throwable cause = runDumpOnce(req, object);
                if (cause != null) throw new DumpFailure(cause);
                return null;
            }, TransientRetry.ALREADY_CONNECTED.or(TransientRetry.FLOW_RACE));
        } catch (DumpFailure e) {
            throw toToolException(e.getCause());
        } catch (ToolException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolException("сборка .epf не удалась: " + e, e);
        }
    }

    /**
     * Одна попытка выгрузки в отдельном потоке. Возвращает {@code null} при успехе или причину
     * отказа сервиса; таймаут и прерывание — не отказ сервиса, они бросаются напрямую.
     *
     * <p>Сервис синхронный и на занятой ИБ умеет ждать сколько угодно, поэтому крутим его в
     * отдельном потоке: по таймауту отменяем {@link IProgressMonitor} — единственный способ
     * попросить EDT остановиться (платформу он гасит сам).
     */
    private Throwable runDumpOnce(BuildRequest req, EObject object) throws ToolException {
        IProgressMonitor monitor = new NullProgressMonitor();
        ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "edt-mcp-epf-dump");
            t.setDaemon(true);
            return t;
        });
        try {
            Future<?> task = pool.submit(() -> {
                try {
                    dumper.dump(req.project(), object, req.outFile(), monitor);
                    return null;
                } finally {
                    if (monitor.isCanceled()) Files.deleteIfExists(req.outFile());
                }
            });
            try {
                task.get(req.timeoutSeconds(), TimeUnit.SECONDS);
                return null;
            } catch (TimeoutException e) {
                monitor.setCanceled(true);
                throw new ToolException("выгрузка .epf: timeout after " + req.timeoutSeconds()
                    + "s; ИБ проекта могла быть занята другим сеансом", e);
            } catch (InterruptedException e) {
                monitor.setCanceled(true);
                Thread.currentThread().interrupt();
                throw new ToolException("сборка .epf прервана", e);
            } catch (ExecutionException e) {
                return e.getCause();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Транзиентный отказ «ИБ уже подключена» — checkArgument в стратегии синхронизации EDT. */
    private static boolean isAlreadyConnected(Throwable cause) {
        return cause instanceof IllegalArgumentException
            && cause.getMessage() != null
            && cause.getMessage().toLowerCase(java.util.Locale.ROOT).contains("already connected");
    }

    /**
     * Причина отказа сервиса → {@link ToolException} с actionable-подсказкой. Оригинальное
     * сообщение сохраняется всегда: EDT кладёт в него настоящую причину, домысливать её нельзя.
     */
    private static ToolException toToolException(Throwable cause) {
        if (cause instanceof CoreException e && noDevelopingApplication(e)) {
            return new ToolException("EDT не смог собрать внешний объект: " + describe(e.getStatus())
                + "\nПредусловие сборки: у базового проекта конфигурации есть разрабатываемое приложение на "
                + "информационной базе. Свяжите базовый проект с базой (associate_infobase) и начните на ней "
                + "разработку приложения в EDT, затем повторите сборку", e);
        }
        if (cause instanceof CoreException e) {
            return new ToolException("EDT не смог собрать внешний объект: " + describe(e.getStatus())
                + "; если причина в отсутствии информационной базы у проекта — свяжите проект с ИБ "
                + "(associate_infobase) или создайте её (create_infobase)", e);
        }
        if (isAlreadyConnected(cause)) {
            return new ToolException("ИБ проекта занята (EDT: " + cause.getMessage()
                + "); повтор не помог — закройте сеансы этой ИБ и повторите сборку", cause);
        }
        if (cause instanceof IllegalArgumentException e) {
            return new ToolException("EDT отклонил сборку внешнего объекта: " + e.getMessage()
                + " (типичная причина — проект не является проектом внешних отчётов и обработок)", e);
        }
        if (cause instanceof RuntimeException e) throw e;
        return new ToolException("сборка .epf не удалась: " + cause, cause);
    }

    /** Отказ {@code AbstractExternalObjectOperator}: текст сверен по messages.properties бандла platform.services.core. */
    private static boolean noDevelopingApplication(CoreException e) {
        for (String message : EdtErrorChain.messages(e)) {
            if (message.contains("разрабатываемых приложений") || message.contains("no developing infobase applications")) {
                return true;
            }
        }
        return false;
    }

    /** Текст статуса вместе с children: EDT кладёт настоящую причину во вложенные статусы. */
    private static String describe(IStatus status) {
        if (status == null) return "<без статуса>";
        StringBuilder sb = new StringBuilder(String.valueOf(status.getMessage()));
        for (IStatus child : status.getChildren()) {
            sb.append("; ").append(child.getMessage());
        }
        if (status.getException() != null) sb.append("; ").append(status.getException());
        return sb.toString();
    }

    /**
     * Production-резолвер: top-object по FQN в BM-модели проекта.
     *
     * <p>Объект достаётся read-only задачей и используется снаружи неё: так же поступает
     * сам EDT ({@code ExternalObjectDumpSupport}), потому что держать BM-транзакцию всё
     * время сборки (минуты, запуск платформы) нельзя.
     */
    static final class BmObjectResolver implements ObjectResolver {
        private final IBmModelManager bmModelManager;
        BmObjectResolver(IBmModelManager bmModelManager) { this.bmModelManager = bmModelManager; }

        @Override public EObject resolve(IProject project, String fqn) throws ToolException {
            if (!BmSyncWaiter.awaitModelOrWarnNoRefresh(bmModelManager, project)) {
                throw new ToolException("модель проекта '" + project.getName()
                    + "' не синхронизирована: сборка по устаревшей модели могла бы дать неверный файл");
            }
            IBmModel model = bmModelManager.getModel(project);
            if (model == null) {
                throw new ToolException("проект '" + project.getName()
                    + "' не проиндексирован EDT (нет BM-модели)");
            }
            EObject object = model.executeReadonlyTask(new IBmTask<EObject>() {
                @Override public String getName() { return "resolve external object " + fqn; }
                @Override public Object getId() { return null; }
                @Override public Object getServiceId() { return null; }
                @Override public EObject execute(com._1c.g5.v8.bm.core.IBmTransaction txn,
                                                 IProgressMonitor monitor) {
                    return txn.getTopObjectByFqn(fqn);
                }
            });
            if (object == null) {
                throw new ToolException("внешний объект '" + fqn + "' не найден в BM-модели проекта '"
                    + project.getName() + "'");
            }
            return object;
        }
    }
}
