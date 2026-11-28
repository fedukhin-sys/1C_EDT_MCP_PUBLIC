package ru.fedukhin.edt.mcp.tools.bslsem.di;

import com._1c.g5.wiring.AbstractGuiceAwareExecutableExtensionFactory;
import com.google.inject.Guice;
import com.google.inject.Injector;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;

/** Один injector для всех объявлений бандла в plugin.xml. */
public final class ToolsBslsemExecutableExtensionFactory extends AbstractGuiceAwareExecutableExtensionFactory {
    private static final class Holder {
        static final Injector INSTANCE = Guice.createInjector(new ToolsBslsemModule(McpCorePlugin.getPlugin()));
    }
    @Override protected Bundle getBundle() { return FrameworkUtil.getBundle(getClass()); }
    @Override protected Injector getInjector() { return Holder.INSTANCE; }
}
