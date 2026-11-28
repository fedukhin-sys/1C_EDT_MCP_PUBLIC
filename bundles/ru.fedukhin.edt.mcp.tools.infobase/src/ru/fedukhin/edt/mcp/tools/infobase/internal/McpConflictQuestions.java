package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchonizationQuestionHandler;
import com._1c.g5.designer.ssh.client.IQuestionHandler;
import com.google.inject.Injector;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.eclipse.core.runtime.Platform;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.core.jobs.StepStatus;

/** Обработчик только синхронного вопроса агента из текущего потока деплоя MCP. */
public final class McpConflictQuestions implements IInfobaseSynchonizationQuestionHandler {
    public enum Policy {
        FAIL, RETRY, DYNAMIC, ASK;

        public static Policy parse(Object value) throws ToolException {
            if (value == null) return FAIL;
            if (value instanceof String text) {
                for (Policy policy : values()) if (policy.name().equalsIgnoreCase(text)) return policy;
            }
            throw new ToolException("onExclusiveConflict must be fail, retry, dynamic or ask");
        }
    }

    private static final class Operation {
        final JobContext job;
        final Policy policy;
        int attempts;

        Operation(JobContext job, Policy policy) { this.job = job; this.policy = policy; }
    }

    private static final ThreadLocal<Operation> ACTIVE = new ThreadLocal<>();
    private static final String CORE = "com._1c.g5.v8.dt.platform.services.core";
    private static final String INTERNAL = "com._1c.g5.v8.dt.internal.platform.services.core.";
    private static Binding activeBinding;
    private static int users;

    private record Binding(IQuestionHandler dispatcher, VarHandle field, McpConflictQuestions wrapper) {
        void restore() {
            field.compareAndSet(dispatcher, wrapper, wrapper.delegate);
        }
    }

    private final IInfobaseSynchonizationQuestionHandler delegate;

    public McpConflictQuestions(IInfobaseSynchonizationQuestionHandler delegate) { this.delegate = delegate; }

    public interface Scope extends AutoCloseable {
        @Override void close();
    }

    /** Вне тела deploy() и в чужих потоках всегда остаётся штатный обработчик EDT. */
    public static Scope enter(JobContext job, Policy policy) throws ToolException {
        if (policy == Policy.ASK) return operation(job, policy);
        acquire();
        Scope operation = operation(job, policy);
        return () -> {
            try { operation.close(); } finally { release(); }
        };
    }

    public static Scope operation(JobContext job, Policy policy) {
        Operation previous = ACTIVE.get();
        ACTIVE.set(new Operation(job, policy));
        return () -> { if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous); };
    }

    /** Peaberry сохраняет ранее выбранный UI-сервис. Ставим обёртку непосредственно
     * в штатный диспетчер на время вызова агента, сохраняя исходный прокси EDT. */
    private static synchronized void acquire() throws ToolException {
        if (activeBinding == null) {
            try {
                var bundle = Platform.getBundle(CORE);
                if (bundle == null) throw new IllegalStateException("Отсутствует " + CORE);
                var pluginType = bundle.loadClass(INTERNAL + "PlatformServicesCore");
                var plugin = pluginType.getMethod("getDefault").invoke(null);
                var getter = pluginType.getDeclaredMethod("getInjector");
                if (plugin == null || getter.getReturnType() != Injector.class || !getter.trySetAccessible()) {
                    throw new IllegalStateException("Недоступен injector EDT");
                }
                var dispatcher = ((Injector) getter.invoke(plugin)).getInstance(IQuestionHandler.class);
                var type = bundle.loadClass(INTERNAL + "infobases.sync.DelegatingQuestionHandler");
                if (dispatcher.getClass() != type) throw new IllegalStateException("Неизвестный диспетчер EDT");
                var field = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                    .findVarHandle(type, "delegate", IInfobaseSynchonizationQuestionHandler.class);
                var previous = (IInfobaseSynchonizationQuestionHandler) field.getVolatile(dispatcher);
                if (previous == null) throw new IllegalStateException("EDT ещё не назначила обработчик");
                var binding = new Binding(dispatcher, field, new McpConflictQuestions(previous));
                if (!field.compareAndSet(dispatcher, previous, binding.wrapper())) {
                    throw new IllegalStateException("EDT сменила обработчик во время установки");
                }
                activeBinding = binding;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                throw new ToolException("В этой EDT недоступна автоматическая обработка конфликта. "
                    + "Для штатного диалога укажите onExclusiveConflict=ask. " + e.getClass().getSimpleName(), e);
            }
        }
        users++;
    }

    private static synchronized void release() {
        if (--users == 0) {
            activeBinding.restore();
            activeBinding = null;
        }
    }

    @Override public Optional<InfobaseSynchonizationQuestionAnswer> handleQuestion(IInfobaseSynchonizationQuestionContext question) {
        Operation op = ACTIVE.get();
        if (op == null || question == null || op.policy == Policy.ASK) return delegate.handleQuestion(question);
        String message = question.getMessage() == null ? "" : question.getMessage();
        String lower = message.toLowerCase(Locale.ROOT);
        if (!(lower.contains("монопольн") || lower.contains("исключительный доступ") || lower.contains("exclusive access")
                || lower.contains("исключительной блокировки информационной базы") || lower.contains("exclusive lock")
                || lower.contains("активные сеансы") || lower.contains("active sessions"))) {
            return delegate.handleQuestion(question);
        }
        var answers = question.getAnswers();
        if (answers == null) return delegate.handleQuestion(question);
        Set<String> wanted = Set.of();
        if (!op.job.monitor().isCanceled()) {
            if (op.policy == Policy.RETRY && op.attempts < 2) wanted = Set.of("повторить", "retry");
            if (op.policy == Policy.DYNAMIC && op.attempts == 0) {
                wanted = Set.of("обновить динамически", "динамическое обновление", "update dynamically", "dynamic update");
            }
        }
        final Set<String> requested = wanted;
        var selected = answers.stream().filter(a -> requested.contains(label(a))).findFirst()
            .or(() -> answers.stream().filter(a -> Set.of("отмена", "отменить", "cancel").contains(label(a))).findFirst());
        if (selected.isEmpty()) return delegate.handleQuestion(question);
        op.attempts++;
        op.job.record("exclusive-conflict", StepStatus.WARNING, "Конфликт монопольного доступа к информационной базе — " + selected.get().getLabel());
        return selected;
    }

    private static String label(InfobaseSynchonizationQuestionAnswer answer) {
        return answer.getLabel() == null ? "" : answer.getLabel().replace("&", "").strip().toLowerCase(Locale.ROOT);
    }
}
