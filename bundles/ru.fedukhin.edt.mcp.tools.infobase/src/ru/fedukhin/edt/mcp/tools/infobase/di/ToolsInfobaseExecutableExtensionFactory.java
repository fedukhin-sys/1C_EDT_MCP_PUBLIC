package ru.fedukhin.edt.mcp.tools.infobase.di;

import com._1c.g5.wiring.AbstractGuiceAwareExecutableExtensionFactory;
import com.google.inject.Guice;
import com.google.inject.Injector;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;

public class ToolsInfobaseExecutableExtensionFactory extends AbstractGuiceAwareExecutableExtensionFactory {

    /**
     * Cached statically so all infobase tools share the SAME singletons
     * ({@link ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2} and others). Without this, Eclipse's
     * executable extension factory creates a fresh injector per {@code <tool>} declaration
     * and {@code @Singleton} only scopes within one injector.
     */
    private static volatile Injector injector;

    @Override protected Bundle getBundle() {
        return FrameworkUtil.getBundle(ToolsInfobaseExecutableExtensionFactory.class);
    }

    @Override protected Injector getInjector() {
        Injector local = injector;
        if (local == null) {
            synchronized (ToolsInfobaseExecutableExtensionFactory.class) {
                local = injector;
                if (local == null) {
                    local = Guice.createInjector(new ToolsInfobaseModule(McpCorePlugin.getPlugin()));
                    injector = local;
                }
            }
        }
        return local;
    }
}
