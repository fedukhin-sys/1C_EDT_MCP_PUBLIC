package ru.fedukhin.edt.mcp.tools.client.internal;

import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAccessType;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallationManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.MatchingRuntimeNotFound;
import com._1c.g5.v8.dt.platform.services.model.AppArch;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.version.Version;
import java.util.List;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Выбор установки для клиента и сервера отладки по версии из списка ИБ. */
public final class InfobaseVersions {
    private InfobaseVersions() {}

    public static IResolvableRuntimeInstallation resolve(InfobaseReference ref,
            IResolvableRuntimeInstallationManager manager, List<String> components)
            throws ToolException, MatchingRuntimeNotFound {
        String value = ref.getVersion();
        if (value == null || value.isBlank()) value = ref.getDefaultVersion();
        if (value == null || value.isBlank()) throw new ToolException("infobase has no platform version set");
        value = value.trim();
        if (value.matches("[0-9]+([.][0-9]+){3}")) {
            return manager.resolveByFullVersion(ClientLauncher.RUNTIME_TYPE_ID, value, components, AppArch.AUTO);
        }
        Version version;
        try {
            version = Version.parseVersion(value);
        } catch (RuntimeException e) {
            throw new ToolException("invalid infobase version: '" + value + "'", e);
        }
        return manager.resolveByVersionAndInfobase(ClientLauncher.RUNTIME_TYPE_ID, version, ref,
                InfobaseAccessType.CLIENT_LAUNCH, components);
    }
}
