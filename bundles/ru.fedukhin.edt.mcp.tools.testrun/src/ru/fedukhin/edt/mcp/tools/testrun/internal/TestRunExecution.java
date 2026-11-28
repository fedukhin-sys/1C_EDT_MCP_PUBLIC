package ru.fedukhin.edt.mcp.tools.testrun.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.InfobaseTextToolException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.core.ipc.LockTimeoutException;
import ru.fedukhin.edt.mcp.core.privacy.ContentPatterns;
import ru.fedukhin.edt.mcp.core.privacy.IPrivacyFilter;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncStateJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;

/** Замок базы и выдача результата одиночного или группового прогона. */
public final class TestRunExecution {
    @FunctionalInterface public interface Task {
        Map<String, Object> run(IProgressMonitor monitor) throws ToolException;
    }

    private TestRunExecution() {}

    // По одной записи последнего незавершённого прогона на базу, в памяти этого EDT.
    private static final Map<String, ObservedSession> pending = new LinkedHashMap<>();

    public static String profileName(Object value, String user, String password) throws ToolException {
        if (value == null) return null;
        if (!(value instanceof String name) || name.isBlank()) throw new ToolException("launchConfiguration: требуется имя профиля EDT");
        if (user != null || password != null) throw new ToolException("Учётная запись задаётся в профиле EDT");
        return name;
    }

    public static TestRunResult runClient(TestRunnerLauncher launcher, InfobaseReference ref, String exe,
            String selector, int seconds, String user, String password, IProgressMonitor monitor,
            String profileName, String owner, java.util.function.BooleanSupplier extensionSafe) throws ToolException {
        String key = InfobaseLockKey.of(ref);
        String previous = previousWarning(key);
        var profile = profileName == null ? null : ProfileTestClient.prepare(profileName, owner, ref, selector);
        boolean safeMode = extensionSafe.getAsBoolean();
        var probe = profile == null ? SessionErrorProbe.forInfobase(ref, user, exe) : profile.probe(ref);
        boolean completed = false;
        try {
            var result = launcher.run(exe, ref.getConnectionString().asConnectionString(),
                selector, seconds, user, password, probe, monitor, profile);
            // После принудительной остановки даже записанный результат не подтверждает закрытие сеанса.
            completed = result.warning() == null;
            return previous == null ? result : result.withWarning(result.warning() == null
                ? previous : previous + "; " + result.warning());
        } catch (InfobaseTextToolException e) {
            if (safeMode) {
                e = e.withPrefix("По данным агента EDT у тестируемого расширения включён безопасный режим. ");
            }
            if (previous == null) throw e;
            throw e.withPrefix(previous + ". ");
        } catch (ToolException e) {
            if (previous == null) throw e;
            throw new ToolException(previous + ". " + e.getMessage(), e);
        } finally {
            if (!completed && probe != null && probe.observedSession() != null) {
                synchronized (pending) {
                    pending.remove(key);
                    if (pending.size() >= 128) pending.remove(pending.keySet().iterator().next());
                    pending.put(key, probe.observedSession());
                }
            }
        }
    }

    private static String previousWarning(String key) {
        ObservedSession session;
        synchronized (pending) { session = pending.get(key); }
        if (session == null) return null;
        try {
            if (Bounded.call(session::finishConfirmed, Instant.now().plusSeconds(2), "окончание сеанса тестов")) {
                synchronized (pending) { pending.remove(key, session); }
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new org.eclipse.core.runtime.OperationCanceledException();
        } catch (Exception | LinkageError ignored) {
            // Отсутствующий журнал не доказывает закрытие.
        }
        return "Журнал не подтвердил завершение сеанса " + session.number() + " предыдущего прогона";
    }

    public static int timeout(Object value, boolean background) throws ToolException {
        if (value == null) return 600;
        int limit = background ? TestRunnerLauncher.MAX_BACKGROUND_SECONDS : TestRunnerLauncher.MAX_TIMEOUT_SECONDS;
        if (!(value instanceof Number n) || n.doubleValue() != n.intValue()
                || n.intValue() < 30 || n.intValue() > limit) {
            throw new ToolException("timeoutSeconds must be an integer in [30, " + limit + "]");
        }
        return n.intValue();
    }

    public static Map<String, Object> start(String tool, String subject, InfobaseReference ref, Path resultFile,
            int seconds, boolean background, InfobaseJobs jobs, Task task) throws ToolException {
        Duration timeout = Duration.ofSeconds(seconds);
        if (background) {
            var privacy = McpCorePlugin.getPlugin().getInjector().getInstance(IPrivacyFilter.class);
            return startJob(tool, subject, ref, resultFile, timeout, jobs, task, privacy);
        }
        String holder = tool + " " + subject + " pid=" + ProcessHandle.current().pid();
        // Один срок на ожидание замка и ещё один на сам прогон. При отмене запроса
        // замок остаётся в рабочем потоке до выхода запущенного им клиента.
        try {
            return Bounded.call(() -> {
                try (var lock = InterProcessLock.acquire(InfobaseLockKey.of(ref), holder, timeout)) {
                    var out = task.run(new NullProgressMonitor());
                    out.put("resultFile", resultFile.toString());
                    return out;
                }
            }, Instant.now().plus(timeout.multipliedBy(2)).plusSeconds(30), tool);
        } catch (ToolException e) {
            throw e;
        } catch (LockTimeoutException e) {
            throw new ToolException(e.getMessage());
        } catch (IOException e) {
            throw new ToolException("Не удалось взять замок базы: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("Прогон прерван");
        } catch (Exception e) {
            throw new ToolException(e.getMessage(), e);
        }
    }

    public static Map<String, Object> startJob(String tool, String subject, InfobaseReference ref, Path resultFile,
            Duration timeout, InfobaseJobs jobs, Task task, IPrivacyFilter privacy) throws ToolException {
        // Результат может вычитать другой клиент после смены флага ИБ. В журнале заданий храним
        // версию, уже прошедшую правила именно тестового инструмента для неизвестной базы.
        String reason = privacy.unavailableReason(null);
        if (reason != null) throw new ToolException(reason);
        var echo = Map.<String, Object>of("resultFile", resultFile.toString());
        return jobs.start(tool, tool + " " + subject, ref, subject,
            timeout.plus(EdtSyncStateJobs.DEFAULT_MAX).plusSeconds(30), ctx -> {
            ctx.put("resultFile", resultFile.toString());
            var safe = ctx.step("tests", () -> {
                try {
                    return (Map<?, ?>) privacy.redact(tool, null, task.run(ctx.monitor()));
                } catch (InfobaseTextToolException e) {
                    if (e.diagnosis() != null) ctx.put("diagnosis", e.diagnosis());
                    throw new ToolException(ContentPatterns.maskInline(EdtErrorChain.maskSecrets(e.render(t -> privacy.redactFreeText(tool, null, t)))));
                } catch (ToolException e) {
                    throw new ToolException(ContentPatterns.maskInline(EdtErrorChain.maskSecrets(e.getMessage())));
                }
            });
            safe.forEach((key, value) -> ctx.put((String) key, value));
        }, echo);
    }
}
