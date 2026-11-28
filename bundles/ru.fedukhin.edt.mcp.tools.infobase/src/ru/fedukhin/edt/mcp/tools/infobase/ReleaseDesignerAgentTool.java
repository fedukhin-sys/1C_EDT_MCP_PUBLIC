package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import jakarta.inject.Inject;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.eclipse.core.runtime.NullProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseLockKey;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SchemaBuilder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ToolArgs;

/** Закрывает принадлежащий EDT сеанс агента конфигуратора для указанной базы. */
public final class ReleaseDesignerAgentTool implements IMcpTool {

    @Override public boolean destructive() { return true; }
    private final InfobaseRegistry registry;
    private final IInfobaseAssociationManager associations;
    private final ThickClientOps ops;

    @Inject
    public ReleaseDesignerAgentTool(InfobaseRegistry registry, IInfobaseAssociationManager associations, ThickClientOps ops) {
        this.registry = registry;
        this.associations = associations;
        this.ops = ops;
    }

    @Override public String name() { return "release_designer_agent"; }
    @Override public String description() { return "Release the EDT Designer agent session for the registered infobase."; }
    @Override public Map<String, Object> inputSchema() {
        return SchemaBuilder.object().string("infobase", "Registered infobase name", true).build();
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String name = ToolArgs.required(args, "infobase");
        var ref = registry.findByName(name).orElseThrow(() -> new ToolException("база не найдена: " + name));
        try (var lock = InterProcessLock.acquire(InfobaseLockKey.of(ref), name() + " pid=" + ProcessHandle.current().pid(),
                Duration.ofSeconds(10))) {
            var project = associations.getAssociation(ref).map(IInfobaseAssociation::getProject)
                .orElseThrow(() -> new ToolException("у базы нет связанного проекта в EDT: " + name));
            String error = ops.releaseDesignerSession(project, ref, new NullProgressMonitor());
            if (error != null) throw new ToolException(error);
            return Map.of("infobase", name, "released", true);
        } catch (com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException | IOException
                | ru.fedukhin.edt.mcp.core.ipc.LockTimeoutException e) {
            throw new ToolException("не удалось освободить агент конфигуратора: " + e.getMessage(), e);
        }
    }
}
