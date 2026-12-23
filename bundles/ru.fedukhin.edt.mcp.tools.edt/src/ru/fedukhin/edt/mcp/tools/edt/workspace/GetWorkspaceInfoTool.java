package ru.fedukhin.edt.mcp.tools.edt.workspace;

import com._1c.g5.v8.dt.platform.IRuntime;
import com._1c.g5.v8.dt.platform.IRuntimeRegistry;
import com._1c.g5.v8.dt.platform.version.Version;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.privacy.AlwaysHidePersonalData;

public class GetWorkspaceInfoTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final IRuntimeRegistry runtimeRegistry;
    private final java.util.function.IntSupplier portSupplier;

    @Inject
    public GetWorkspaceInfoTool(IRuntimeRegistry runtimeRegistry,
                                ru.fedukhin.edt.mcp.core.state.IServerStateBus bus) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), runtimeRegistry,
             () -> {
                 ru.fedukhin.edt.mcp.core.state.ServerState s = bus.current();
                 return s == null ? 0 : s.port();
             });
    }

    /** Test seam — pass an explicit root supplier. */
    public GetWorkspaceInfoTool(Supplier<IWorkspaceRoot> rootSupplier, IRuntimeRegistry runtimeRegistry) {
        this(rootSupplier, runtimeRegistry, () -> 0);
    }

    /** Test seam — явный источник порта вместо шины состояния сервера. */
    public GetWorkspaceInfoTool(Supplier<IWorkspaceRoot> rootSupplier, IRuntimeRegistry runtimeRegistry,
                                java.util.function.IntSupplier portSupplier) {
        this.rootSupplier = rootSupplier;
        this.runtimeRegistry = runtimeRegistry;
        this.portSupplier = portSupplier;
    }

    @Override public String name() { return "get_workspace_info"; }
    @Override public String description() { return "Get workspace root path, project counts and readiness, active synchronization, and registered 1C runtime versions"; }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<String, Object>());
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        IWorkspaceRoot root = rootSupplier.get();
        IProject[] projects = root.getProjects();
        int openCount = 0;
        // Имена открытых проектов нужны сессии, чтобы убедиться, что она попала
        // в ту инстанцию EDT: при нескольких инстанциях workspace у каждой свой.
        List<String> projectNames = new ArrayList<>();
        for (IProject p : projects) {
            if (p.isOpen()) {
                openCount++;
                projectNames.add(p.getName());
            }
        }
        // Build version list and compute max version in a single pass.
        // Max version is null when the registry is empty (no installed runtimes).
        List<String> versions = new ArrayList<>();
        Version maxVersion = null;
        for (IRuntime r : runtimeRegistry.getRuntimes()) {
            Version v = r.getVersion();
            versions.add(v.toString());
            if (maxVersion == null || v.compareTo(maxVersion) > 0) {
                maxVersion = v;
            }
        }

        IPath loc = root.getLocation();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", loc == null ? null : loc.toString());
        out.put("projectCount", projects.length);
        out.put("openProjectCount", openCount);
        out.put("runtimeVersions", versions);
        out.put("defaultRuntimeVersion", maxVersion == null ? null : maxVersion.toString());
        out.put("projects", projectNames);
        IProjectReadiness readiness = name -> IProjectReadiness.find().status(name);
        var states = new LinkedHashMap<String, Object>();
        Boolean active = false;
        for (String name : projectNames) {
            var state = readiness.describe(name);
            states.put(name, state);
            if (Boolean.TRUE.equals(state.get("flowActive"))) active = true;
            else if (state.get("flowActive") == null && !Boolean.TRUE.equals(active)) active = null;
        }
        out.put("projectReadiness", states);
        out.put("syncFlowActive", active);
        out.put("port", portSupplier.getAsInt());
        out.put("pid", ProcessHandle.current().pid());
        out.put("alwaysHidePersonalData", AlwaysHidePersonalData.isEnabled());
        var core = org.osgi.framework.FrameworkUtil.getBundle(IMcpTool.class);
        out.put("serverVersion", core == null ? "0.0.0.unknown" : core.getVersion().toString());
        var context = core == null ? null : core.getBundleContext();
        var bundles = new ArrayList<Map<String, Object>>();
        if (context != null) {
            for (var bundle : context.getBundles()) {
                String name = bundle.getSymbolicName();
                if (name != null && name.startsWith("ru.fedukhin.edt.mcp.")) {
                    bundles.add(Map.of("name", name, "version", bundle.getVersion().toString(),
                        "state", bundleState(bundle.getState())));
                }
            }
            bundles.sort(java.util.Comparator.comparing(row -> row.get("name").toString()));
        }
        out.put("bundles", bundles);
        return out;
    }

    private static String bundleState(int state) {
        return switch (state) {
            case org.osgi.framework.Bundle.ACTIVE -> "ACTIVE";
            case org.osgi.framework.Bundle.STARTING -> "STARTING";
            case org.osgi.framework.Bundle.STOPPING -> "STOPPING";
            case org.osgi.framework.Bundle.INSTALLED -> "INSTALLED";
            case org.osgi.framework.Bundle.RESOLVED -> "RESOLVED";
            case org.osgi.framework.Bundle.UNINSTALLED -> "UNINSTALLED";
            default -> "UNKNOWN";
        };
    }
}
