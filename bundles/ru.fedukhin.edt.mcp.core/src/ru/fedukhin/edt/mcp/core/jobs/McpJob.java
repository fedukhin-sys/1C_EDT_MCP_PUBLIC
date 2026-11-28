package ru.fedukhin.edt.mcp.core.jobs;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

/**
 * Фоновое задание MCP: статус, шаги и результат.
 *
 * <p>Пишет в задание поток исполнения, читают — вызовы {@code get_job_status} из других потоков.
 * Поэтому состояние лежит в volatile-полях и потокобезопасных коллекциях, а статус выставляется
 * последним: читатель, увидевший итоговый статус, видит и всё остальное.
 */
public final class McpJob {

    /** Сколько отмена может оставаться незамеченной, прежде чем клиенту подскажут перезапуск EDT. */
    static final Duration CANCEL_STUCK_AFTER = Duration.ofSeconds(60);

    /** Сколько после лимита времени тело может не возвращаться, прежде чем задание считается зависшим. */
    static final Duration HUNG_AFTER = Duration.ofSeconds(60);

    /** Сколько кадров стека зависшего потока отдаётся в ответ. */
    static final int STACK_FRAMES = 40;

    private final String id;
    private final String tool;
    private final String title;
    private final Clock clock;
    private final Instant startedAt;
    private final List<JobStep> steps = new CopyOnWriteArrayList<>();
    private final Map<String, Object> result = new LinkedHashMap<>();
    private final CompletableFuture<Void> done = new CompletableFuture<>();
    private final AtomicBoolean finishing = new AtomicBoolean();

    private volatile JobStatus status = JobStatus.RUNNING;
    private volatile Instant finishedAt;
    private volatile String error;
    private volatile String currentStep;
    private volatile String cancelReason;
    private volatile IProgressMonitor monitor;
    private volatile Runnable canceller;
    /** Тождественность операции для {@link McpJobs#attachOrStart}; наружу не отдаётся. */
    private volatile String identity;
    /** Замок базы, который держит задание; {@code null} — такого нет. */
    private volatile String lockKey;
    private volatile Instant cancelRequestedAt;
    /** Когда вышел лимит времени; {@code null} — не выходил. */
    private volatile Instant timedOutAt;
    private volatile Duration limit;
    /** Поток тела задания: нужен для снимка стека зависшего задания. */
    private volatile Thread bodyThread;
    private volatile String lateNote;

    McpJob(String id, String tool, String title, Clock clock) {
        this.id = id;
        this.tool = tool;
        this.title = title;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    public String id() { return id; }

    public String tool() { return tool; }

    public String title() { return title; }

    /**
     * Статус для клиента. {@link JobStatus#HUNG} вычисляется на чтении: лимит вышел давно, а тело не вернулось.
     * Хранимый статус остаётся {@code RUNNING} до возврата тела, поэтому {@link #isFinished()} и замок базы не
     * меняются.
     */
    public JobStatus status() {
        JobStatus s = status;
        return s == JobStatus.RUNNING && isHung() ? JobStatus.HUNG : s;
    }

    /** Лимит времени вышел {@link #HUNG_AFTER} назад или раньше, а тело ещё не вернулось. */
    public boolean isHung() {
        Instant at = timedOutAt;
        return status == JobStatus.RUNNING && at != null
            && !clock.instant().isBefore(at.plus(HUNG_AFTER));
    }

    public boolean isFinished() { return status != JobStatus.RUNNING; }

    /** Что сказать про лимит времени, пока тело не вернулось; {@code null} — лимит не выходил или задание завершено. */
    public String timeoutNote() {
        if (timedOutAt == null || isFinished()) return null;
        return "лимит времени" + (limit == null ? "" : " (" + McpJobs.formatLimit(limit) + ")") + " вышел, отмена "
            + "запрошена, но принудительно задание не прерывается: тело может ещё работать и менять базу, замок "
            + "базы не снят. Зависшим оно считается через " + HUNG_AFTER.toSeconds() + " с после лимита";
    }

    /** Пометка о позднем возврате тела после зависания; {@code null} — такого не было. */
    public String lateNote() { return lateNote; }

    public Instant startedAt() { return startedAt; }

    public Instant finishedAt() { return finishedAt; }

    public String error() { return error; }

    public String currentStep() { return currentStep; }

    /** Отмена запрошена: через {@code cancel_job}, лимитом времени или из Progress view EDT (монитор отменён). */
    public boolean isCancelRequested() {
        if (cancelReason != null) return true;
        IProgressMonitor m = monitor;
        return m != null && m.isCanceled();
    }

    /**
     * Подсказка, если отмена запрошена давно, а задание всё идёт: операция EDT не слушает монитор. Задание не
     * убивается и замок не снимается, потому что операция продолжает менять базу; остаётся перезапуск EDT. Отмену
     * из Progress view реестр не видит в момент запроса, её отсчёт идёт от первого замеченного вызова.
     *
     * @return текст подсказки; {@code null} — подсказывать нечего
     */
    public String stuckCancelHint() {
        if (isFinished() || !isCancelRequested()) return null;
        Instant now = clock.instant();
        Instant since = cancelRequestedAt;
        if (since == null) {
            cancelRequestedAt = now;
            since = now;
        }
        long seconds = Duration.between(since, now).toSeconds();
        if (seconds < CANCEL_STUCK_AFTER.toSeconds()) return null;
        return "отмена запрошена " + seconds + " с назад, а операция EDT её не замечает. Задание не убивается и замок "
            + "базы не снимается: операция ещё может менять базу. Если ждать нельзя, перезапустите эту инстанцию 1C:EDT";
    }

    public List<JobStep> steps() { return List.copyOf(steps); }

    public Map<String, Object> result() {
        synchronized (result) {
            return new LinkedHashMap<>(result);
        }
    }

    /**
     * Ждёт завершения задания не дольше {@code wait}. Ожидание блокирующее — поток спит на
     * {@link CompletableFuture}, а не опрашивает статус в цикле.
     *
     * @return {@code true}, если задание завершено
     */
    public boolean await(Duration wait) {
        if (isFinished()) return true;
        try {
            done.get(Math.max(0L, wait.toMillis()), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return isFinished();
        } catch (ExecutionException e) {
            return isFinished();
        }
    }

    /** Полное состояние — ответ {@code get_job_status}. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = summary();
        Instant end = finishedAt;
        m.put("elapsedMs", Duration.between(startedAt, end != null ? end : clock.instant()).toMillis());
        m.put("steps", steps.stream().map(JobStep::toMap).toList());
        m.put("result", result());
        m.put("error", error);
        m.put("cancelRequested", isCancelRequested());
        String reason = cancelReason;
        if (reason != null) m.put("cancelReason", reason);
        String hint = stuckCancelHint();
        if (hint != null) m.put("cancelHint", hint);
        String timeoutNote = timeoutNote();
        if (timeoutNote != null) m.put("timeoutNote", timeoutNote);
        String late = lateNote;
        if (late != null) m.put("lateNote", late);
        if (isHung()) {
            m.put("hungFor", Duration.between(timedOutAt, clock.instant()).toSeconds());
            String stage = currentStep;
            m.put("stage", stage != null ? stage : "стадия не опубликована");
            m.put("stack", stackSnapshot());
        }
        return m;
    }

    /** Снимок стека потока тела: где именно оно стоит. Пусто, если потока нет. */
    private List<String> stackSnapshot() {
        Thread t = bodyThread;
        if (t == null) return List.of();
        StackTraceElement[] frames = t.getStackTrace();
        return java.util.Arrays.stream(frames).limit(STACK_FRAMES).map(StackTraceElement::toString).toList();
    }

    /** Штатный обработчик синхронно ждёт SWT в потоке именно этого задания.
     * Несколько операций могут ждать один UI-поток, поэтому ID окна отсюда не выводится. */
    public boolean waitingForSyncQuestion() {
        Thread worker = bodyThread;
        if (worker == null) return false;
        boolean question = false;
        boolean syncExec = false;
        for (var frame : worker.getStackTrace()) {
            if (frame.getClassName().equals("com._1c.g5.v8.dt.internal.platform.services.ui.infobases.sync.InfobaseSynchonizationQuestionHandler")
                    && frame.getMethodName().equals("handleQuestion")) question = true;
            if (frame.getClassName().equals("org.eclipse.swt.widgets.Display")
                    && frame.getMethodName().equals("syncExec")) syncExec = true;
        }
        return question && syncExec && worker == bodyThread;
    }

    /** Краткое состояние — строка {@code list_jobs}. */
    public Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobId", id);
        m.put("tool", tool);
        m.put("title", title);
        m.put("status", status().name());
        m.put("startedAt", startedAt.toString());
        Instant end = finishedAt;
        m.put("finishedAt", end == null ? null : end.toString());
        m.put("currentStep", currentStep);
        return m;
    }

    // ---- жизненный цикл: вызывает только McpJobs ----

    void limit(Duration value) { limit = value; }

    void lateNote(String value) { lateNote = value; }

    void attach(IProgressMonitor m) {
        bodyThread = Thread.currentThread();
        monitor = m;
        if (cancelReason != null) m.setCanceled(true);
    }

    /**
     * Привязывает отмену ещё не начатого исполнения, которую вернул {@link JobLauncher#launch}.
     * Если отмену уже запросили ({@link #requestCancel}), а монитор пока не подключён — значит,
     * исполнение ещё не началось, и отменять его нужно этим способом прямо сейчас.
     */
    void bind(Runnable c) {
        canceller = c;
        if (monitor == null && cancelReason != null) c.run();
    }

    void requestCancel(String reason) {
        if (isFinished()) return;
        if (cancelRequestedAt == null) cancelRequestedAt = clock.instant();
        if (cancelReason == null) cancelReason = reason;
        if (McpJobs.TIMEOUT_REASON.equals(reason) && timedOutAt == null) timedOutAt = clock.instant();
        IProgressMonitor m = monitor;
        if (m != null) {
            m.setCanceled(true);
        } else {
            Runnable c = canceller;
            if (c != null) c.run();
        }
    }

    String cancelReason() { return cancelReason; }

    String identity() { return identity; }

    void identity(String value) { identity = value; }

    String lockKey() { return lockKey; }

    void lockKey(String value) { lockKey = value; }

    List<String> failedStepNames() {
        return steps.stream().filter(s -> s.status() == StepStatus.FAILED).map(JobStep::name).toList();
    }

    /**
     * Первый вызов побеждает — {@code execute()} и {@code notStarted} могут вызвать это одновременно.
     * Отвязывает {@code canceller} и {@code monitor}: иначе процесс держит замыкание Eclipse Job
     * (а через него — тело задания и его захваченные объекты) всё время хранения завершённого
     * задания в реестре ({@link McpJobs#FINISHED_TTL}).
     */
    void finish(JobStatus finalStatus, String errorMessage) {
        if (!finishing.compareAndSet(false, true)) return;
        // Монитор сейчас будет отвязан: отмена из Progress view иначе исчезла бы из ответа о завершённом задании.
        IProgressMonitor m = monitor;
        if (cancelReason == null && m != null && m.isCanceled()) cancelReason = "monitor";
        error = errorMessage;
        currentStep = null;
        canceller = null;
        monitor = null;
        bodyThread = null;
        finishedAt = clock.instant();
        status = finalStatus;
        done.complete(null);
    }

    JobContext context() {
        return new JobContext() {
            @Override
            public IProgressMonitor monitor() {
                IProgressMonitor m = monitor;
                return m != null ? m : new NullProgressMonitor();
            }

            @Override
            public <T> T step(String name, StepAction<T> action) throws Exception {
                if (monitor().isCanceled()) {
                    steps.add(new JobStep(name, StepStatus.SKIPPED, 0L, "задание отменено"));
                    throw new OperationCanceledException();
                }
                currentStep = name;
                long t0 = System.nanoTime();
                try {
                    T value = action.run();
                    steps.add(new JobStep(name, StepStatus.OK, millisSince(t0), null));
                    return value;
                } catch (Exception | LinkageError e) {
                    steps.add(new JobStep(name, StepStatus.FAILED, millisSince(t0), McpJobs.describe(e)));
                    throw e;
                } finally {
                    currentStep = null;
                }
            }

            @Override
            public void record(String name, StepStatus stepStatus, String message) {
                steps.add(new JobStep(name, stepStatus, 0L, message));
            }

            @Override
            public void put(String key, Object value) {
                synchronized (result) {
                    result.put(key, value);
                }
            }
        };
    }

    private static long millisSince(long t0) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
    }
}
