package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.designer.ssh.client.DesignerClientException;
import com._1c.g5.designer.ssh.client.IDesignerSession;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IDesignerSessionThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ILaunchableRuntimeComponent;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeVersionRequiredException;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionArguments;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionException;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Операция в сеансе агента конкретной базы с учётными данными EDT. */
public final class AgentSession {
    private AgentSession() { }

    @FunctionalInterface
    public interface Operation<T> {
        T apply(IDesignerSession session) throws DesignerClientException;
    }

    static <T> T withSession(ThickClientOps.Launcher launcher, RuntimeExecutionArguments args,
                      InfobaseReference ref, String name, Operation<T> operation) throws ToolException, RuntimeExecutionException {
        var result = new java.util.concurrent.atomic.AtomicReference<T>();
        Operation<Void> capture = session -> {
            result.set(operation.apply(session));
            return null;
        };
        if (inExistingSession(launcher, args, ref, name, capture)) return result.get();
        if (!(launcher.launcher() instanceof IDesignerSessionThickClientLauncher designer)) {
            throw new ToolException("Платформа не поддерживает сеанс конфигуратора для расширения " + name);
        }
        // Пакетная загрузка CFE закрывает сеанс EDT. Открываем его для той же базы и учётной записи.
        try {
            designer.openDesignerSession(launcher.component(), ref, null, args);
        } catch (RuntimeVersionRequiredException e) {
            throw new ToolException("Версия платформы не поддерживает настройку расширения " + name, e);
        }
        try (OwnedSession session = () -> designer.closeDesignerSession(launcher.component(), ref, args)) {
            if (!inExistingSession(launcher, args, ref, name, capture)) {
                throw new ToolException("EDT не открыла сеанс для проверки флагов расширения " + name);
            }
        }
        return result.get();
    }

    @FunctionalInterface
    private interface OwnedSession extends AutoCloseable {
        @Override void close() throws RuntimeExecutionException;
    }

    private static boolean inExistingSession(ThickClientOps.Launcher launcher, RuntimeExecutionArguments args,
                                                  InfobaseReference ref, String name, Operation<Void> operation)
            throws ToolException, RuntimeExecutionException {
        // EDT не экспортирует интерфейс обратного вызова. Загружаем его из бандла исполнителя.
        try {
            Class<?> type = launcher.launcher().getClass();
            Field field = supportField(type);
            field.setAccessible(true);
            Object support = field.get(launcher.launcher());
            Class<?> action = field.getType().getClassLoader().loadClass(
                "com._1c.g5.v8.dt.internal.platform.services.core.runtimes.execution.DesignerSessionOperationSupport$IConnectionAction");
            Method exec = field.getType().getMethod("execInExistingDesignerSession", String.class,
                ILaunchableRuntimeComponent.class, InfobaseReference.class, RuntimeExecutionArguments.class, action);
            Class<?> connection = action.getClassLoader().loadClass(
                "com._1c.g5.v8.dt.internal.platform.services.core.runtimes.execution.DesignerAgentConnection");
            Method session = connection.getMethod("getSession");
            Object callback = Proxy.newProxyInstance(action.getClassLoader(), new Class<?>[] {action},
                (proxy, method, params) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "AgentSession";
                            case "hashCode" -> System.identityHashCode(proxy);
                            default -> proxy == params[0];
                        };
                    }
                    operation.apply((IDesignerSession) session.invoke(params[0]));
                    return null;
                });
            return Boolean.TRUE.equals(exec.invoke(support, "Настройки расширения " + name,
                    launcher.component(), ref, args, callback));
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeExecutionException failure) throw failure;
            if (e.getCause() instanceof org.eclipse.core.runtime.OperationCanceledException cancel) throw cancel;
            throw new ToolException("Агент не подтвердил флаги расширения " + name + " ("
                + e.getCause().getClass().getSimpleName() + ")");
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new ToolException("Эта версия EDT не предоставляет сеанс для настройки расширения " + name
                + " (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Снимок пула EDT по конкретной ИБ. Не вызывает use() и не ждёт окончания операции агента. */
    static java.nio.file.Path existingLog(ThickClientOps.Launcher launcher, InfobaseReference ref) throws ToolException {
        try {
            Field support = supportField(launcher.launcher().getClass());
            support.setAccessible(true);
            Field pool = support.getType().getDeclaredField("designerSessionPool");
            pool.setAccessible(true);
            Object instance = pool.get(support.get(launcher.launcher()));
            var connections = (java.util.Collection<?>) pool.getType().getMethod("find", InfobaseReference.class)
                .invoke(instance, ref);
            if (connections.isEmpty()) return null;
            if (connections.size() > 1) throw new ToolException("У этой базы несколько активных агентов EDT");
            Object connection = connections.iterator().next();
            Field log = connection.getClass().getDeclaredField("agentLog");
            log.setAccessible(true);
            return log.get(connection) instanceof java.io.File file ? file.toPath() : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new ToolException("Не удалось получить журнал агента в этой версии EDT (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static Field supportField(Class<?> type) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if ("designerSessionOperationSupport".equals(field.getName())) return field;
            }
        }
        throw new NoSuchFieldException("designerSessionOperationSupport");
    }

}
