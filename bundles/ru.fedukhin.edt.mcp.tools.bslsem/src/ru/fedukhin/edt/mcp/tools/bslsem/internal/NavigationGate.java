package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.wiring.ServiceAccess;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Общий предел параллельного чтения индекса. Место освобождает только завершившийся обработчик. */
public final class NavigationGate {
    private static final Semaphore SLOTS = new Semaphore(2);

    private NavigationGate() { }

    public static Map<String, Object> partial(String reason) {
        return Map.of("complete", false, "countIsLowerBound", true, "reason", reason);
    }

    public static Map<String, Object> run(IProject project, String tool, Callable<Map<String, Object>> action) throws ToolException {
        try {
            return Bounded.call(() -> {
                if (!SLOTS.tryAcquire()) return partial("busy");
                try {
                    if (!ready(project)) return partial("indexNotReady");
                    return action.call();
                } finally {
                    SLOTS.release();
                }
            }, Instant.now().plusSeconds(30), tool);
        } catch (Bounded.TimedOut timeout) {
            return partial("timeout");
        } catch (ToolException known) {
            throw known;
        } catch (Exception | LinkageError failure) {
            throw new ToolException("Сервис навигации EDT недоступен (" + failure.getClass().getSimpleName() + ")", failure);
        }
    }

    public static boolean ready(IProject project) throws ToolException, InterruptedException {
        if (!IProjectReadiness.find().status(project.getName()).modelSynced()) return false;
        var provider = ServiceAccess.get(IDerivedDataManagerProvider.class);
        var manager = provider == null ? null : provider.get(project);
        return manager != null && manager.waitAllComputations(1000);
    }
}
