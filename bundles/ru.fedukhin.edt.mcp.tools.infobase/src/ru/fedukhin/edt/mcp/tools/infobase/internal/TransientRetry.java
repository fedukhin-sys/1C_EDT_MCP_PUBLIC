package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.util.concurrent.Callable;
import java.util.function.Predicate;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployErrorClassifier.DeployErrorKind;

/**
 * Один повтор после транзитного сбоя EDT. Вид сбоя определяет {@link DeployErrorClassifier} по всей
 * цепочке причин, поэтому предикаты видят и {@code IStatus}, вложенный в исключение, и сообщение
 * внутри {@code ToolException}.
 *
 * <p>Пауза перед повтором — блокирующий {@code Thread.sleep}, не цикл. Прерывание потока
 * сохраняется и отменяет повтор: исходный сбой поднимается как есть.
 */
public final class TransientRetry {

    /** Пауза перед повтором. */
    public static final long DELAY_MS = 1_000L;

    /** «ИБ уже подключена»: первое обращение к базе в свежем сеансе EDT переводит её в connected и падает. */
    public static final Predicate<Throwable> ALREADY_CONNECTED = kindIs(DeployErrorKind.ALREADY_CONNECTED);

    /** Каталог {@code ib-sync/flows} исчез во время операции: гонка двух EDT, делящих один каталог. */
    public static final Predicate<Throwable> FLOW_RACE = kindIs(DeployErrorKind.FLOW_RACE);

    private TransientRetry() { }

    private static Predicate<Throwable> kindIs(DeployErrorKind kind) {
        return t -> t != null && DeployErrorClassifier.classify(null, t).kind() == kind;
    }

    /** Выполняет {@code action}; если сбой подходит под {@code transientFailure} — один повтор после паузы. */
    public static <T> T once(Callable<T> action, Predicate<Throwable> transientFailure) throws Exception {
        return once(action, transientFailure, DELAY_MS);
    }

    /** То же с заданной паузой (тесты). Второй сбой поднимается как есть. */
    public static <T> T once(Callable<T> action, Predicate<Throwable> transientFailure, long delayMs)
            throws Exception {
        try {
            return action.call();
        } catch (Exception first) {
            if (!transientFailure.test(first)) {
                throw first;
            }
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw first;
            }
            return action.call();
        }
    }
}
