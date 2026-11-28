package ru.fedukhin.edt.mcp.core.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

/**
 * Блокирующий вызов с абсолютным сроком: зависшая платформа не держит инструмент навсегда.
 *
 * <p>Работа идёт в отдельном потоке-демоне с именем операции, вызывающий спит на {@link FutureTask#get} без
 * холостого цикла. Срок считается от входа в вызов. Два исхода отказа различаются текстом и признаком
 * {@link TimedOut#started()}: «не начато, ничего не тронуто» (можно повторять) и «начато, исход неизвестен»
 * (вслепую не повторять). По истечении срока рабочий поток прерывается, но работа, не слушающая прерывание,
 * продолжится: поэтому отказ про начатую работу прямо говорит, что её исход неизвестен.
 *
 * <p>Флаг прерывания вызывающего потока снимается на время запуска и восстанавливается после: иначе
 * {@code tryLock} и ожидания на уже прерванном потоке читались бы как «срок вышел». Прерывание во время ожидания
 * приходит {@link InterruptedException}, а не отказом по сроку.
 */
public final class Bounded {

    private static final int NEW = 0;
    private static final int STARTED = 1;
    private static final int ABANDONED = 2;

    private Bounded() { }

    /** Срок вышел. {@link #started()} различает «ничего не тронуто» и «исход неизвестен». */
    public static final class TimedOut extends Exception {
        private static final long serialVersionUID = 1L;

        private final boolean started;

        TimedOut(String what, boolean started) {
            super(started
                ? what + ": не уложилась в срок, исход неизвестен: операция была начата и могла выполниться "
                    + "частично или целиком. Вслепую не повторять: сначала проверьте текущее состояние"
                : what + ": срок вышел до начала, ничего не тронуто; операцию можно повторить");
            this.started = started;
        }

        /** {@code true}: работа начата и её исход неизвестен. */
        public boolean started() { return started; }
    }

    /** Вызов с предельным сроком по системным часам. */
    public static <T> T call(Callable<T> work, Instant deadline, String what) throws Exception {
        return call(work, deadline, what, Clock.systemUTC());
    }

    /**
     * @param what название операции для сообщения и имени потока
     * @return результат работы
     * @throws TimedOut срок вышел
     * @throws InterruptedException вызывающий прерван во время ожидания (флаг восстановлен)
     * @throws Exception исключение самой работы, без обёртки
     */
    public static <T> T call(Callable<T> work, Instant deadline, String what, Clock clock) throws Exception {
        boolean wasInterrupted = Thread.interrupted();
        try {
            if (!clock.instant().isBefore(deadline)) throw new TimedOut(what, false);
            // NEW -> STARTED (рабочий поток) или NEW -> ABANDONED (вызывающий по сроку): выигрывает ровно один,
            // поэтому «не начато» верно всегда, а брошенная работа не стартует позже.
            AtomicInteger state = new AtomicInteger(NEW);
            FutureTask<T> task = new FutureTask<>(() -> {
                if (!clock.instant().isBefore(deadline) || !state.compareAndSet(NEW, STARTED)) {
                    throw new TimedOut(what, false);
                }
                return work.call();
            });
            Thread worker = new Thread(task, "edt-mcp-bounded-" + what.replaceAll("(?U)\\s+", "-"));
            worker.setDaemon(true);
            worker.start();
            long millis = Math.max(1L, Duration.between(clock.instant(), deadline).toMillis());
            try {
                return task.get(millis, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Прерывание может немедленно разбудить рабочий поток. Сначала закрываем ему вход в work.
                boolean started = !state.compareAndSet(NEW, ABANDONED);
                task.cancel(true);
                throw new TimedOut(what, started);
            } catch (InterruptedException e) {
                state.compareAndSet(NEW, ABANDONED);
                task.cancel(true);
                wasInterrupted = true;
                throw e;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception ex) throw ex;
                if (cause instanceof Error err) throw err;
                throw e;
            }
        } finally {
            if (wasInterrupted) Thread.currentThread().interrupt();
        }
    }

    /**
     * Монитор со сроком: {@code isCanceled()} становится истиной по истечении {@code limit}. Для операций Eclipse,
     * которые сами слушают монитор ({@code refreshLocal}, создание проекта): работа остаётся в потоке вызова и
     * прерывается штатно, {@code OperationCanceledException} называет предел.
     */
    public static IProgressMonitor deadlineMonitor(Duration limit) {
        long deadline = System.currentTimeMillis() + limit.toMillis();
        return new NullProgressMonitor() {
            @Override public boolean isCanceled() {
                return super.isCanceled() || System.currentTimeMillis() > deadline;
            }
        };
    }
}
