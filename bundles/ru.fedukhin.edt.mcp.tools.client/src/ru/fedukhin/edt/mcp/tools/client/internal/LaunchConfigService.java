package ru.fedukhin.edt.mcp.tools.client.internal;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessSettings;
import com._1c.g5.v8.dt.platform.services.model.InfobaseAccess;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Перечисление и запуск launch-конфигураций 1С-клиента через Eclipse Debug Framework —
 * тем же путём, что кнопка запуска/отладки в EDT ({@code RuntimeClientLaunchDelegate}
 * из {@code com._1c.g5.v8.dt.launching.core} сам строит аргументы запуска из атрибутов
 * конфигурации, включая учётные данные и версию платформы).
 *
 * <p>Ключи атрибутов — строковые литералы: это формат хранения {@code .launch}-файлов,
 * который стабильнее compile-зависимости от {@code launching.core} в условиях
 * dual-version (EDT 2023.x / 2026.x). Значения сверены с
 * {@code ILaunchConfigurationAttributes} ветки 2026.x.
 */
public class LaunchConfigService {

    /** {@code ILaunchConfigurationTypes.RUNTIME_CLIENT} — тип «Клиент 1С:Предприятия». */
    public static final String RUNTIME_CLIENT_TYPE_ID = "com._1c.g5.v8.dt.launching.core.RuntimeClient";

    public static final String ATTR_PROJECT_NAME =
        "com._1c.g5.v8.dt.debug.core.ATTR_PROJECT_NAME";
    public static final String ATTR_APPLICATION_ID =
        "com._1c.g5.v8.dt.debug.core.ATTR_APPLICATION_ID";
    public static final String ATTR_RUNTIME_INSTALLATION =
        "com._1c.g5.v8.dt.debug.core.ATTR_RUNTIME_INSTALLATION";
    public static final String ATTR_STARTUP_OPTION =
        "com._1c.g5.v8.dt.launching.core.ATTR_STARTUP_OPTION";
    public static final String ATTR_CLIENT_TYPE =
        "com._1c.g5.v8.dt.launching.core.ATTR_CLIENT_TYPE";
    public static final String ATTR_CLIENT_AUTO_SELECT =
        "com._1c.g5.v8.dt.launching.core.ATTR_CLIENT_AUTO_SELECT";
    public static final String ATTR_LAUNCH_USER_NAME =
        "com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_USER_NAME";
    public static final String ATTR_LAUNCH_USER_PASSWORD =
        "com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_USER_PASSWORD";
    public static final String ATTR_USE_INFOBASE_ACCESS =
        "com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS";
    public static final String ATTR_OS_INFOBASE_ACCESS =
        "com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_OS_INFOBASE_ACCESS";

    private final ILaunchManager launchManager;

    private final IInfobaseAccessManager accessManager;

    public LaunchConfigService(ILaunchManager launchManager) {
        this(launchManager, null);
    }

    @Inject
    public LaunchConfigService(ILaunchManager launchManager, IInfobaseAccessManager accessManager) {
        this.launchManager = launchManager;
        this.accessManager = accessManager;
    }

    /** Имя для сопоставления с журналом выбранной базы. Запуск выполняет сам профиль EDT. */
    public String diagnosticUser(ILaunchConfiguration profile, InfobaseReference ref) throws CoreException {
        if (!profile.getAttribute(ATTR_USE_INFOBASE_ACCESS, true)) {
            return profile.getAttribute(ATTR_OS_INFOBASE_ACCESS, false) ? null
                : profile.getAttribute(ATTR_LAUNCH_USER_NAME, "");
        }
        if (accessManager == null) return null;
        try {
            var settings = accessManager.resolveSettings(ref);
            if (settings != null && settings != IInfobaseAccessSettings.NOT_DEFINED
                    && settings.access() == InfobaseAccess.INFOBASE) return settings.userName();
        } catch (CoreException e) {
            // Без сохранённых настроек оставляем сопоставление сеанса неопределённым.
        }
        return null;
    }

    /** Все конфигурации типа {@link #RUNTIME_CLIENT_TYPE_ID} из workspace. */
    public List<ILaunchConfiguration> list() throws ToolException {
        ILaunchConfigurationType type = launchManager.getLaunchConfigurationType(RUNTIME_CLIENT_TYPE_ID);
        if (type == null) {
            throw new ToolException("launch configuration type '" + RUNTIME_CLIENT_TYPE_ID
                + "' is not registered — EDT launching bundle is missing?");
        }
        try {
            return List.of(launchManager.getLaunchConfigurations(type));
        } catch (CoreException e) {
            throw new ToolException("cannot read launch configurations: " + e.getMessage(), e);
        }
    }

    /** Конфигурация по точному имени; промах — ошибка со списком доступных имён. */
    public ILaunchConfiguration findByName(String name) throws ToolException {
        List<ILaunchConfiguration> all = list();
        for (ILaunchConfiguration cfg : all) {
            if (cfg.getName().equals(name)) {
                return cfg;
            }
        }
        List<String> names = new ArrayList<>();
        for (ILaunchConfiguration cfg : all) {
            names.add(cfg.getName());
        }
        throw new ToolException("launch configuration '" + name + "' not found; available: " + names);
    }

    /** Старт через профиль EDT. Отмену самой EDT различаем от запроса отмены задания MCP. */
    public record Attempt(ILaunch launch, boolean monitorCanceled) {}

    public Attempt launch(ILaunchConfiguration configuration, String mode,
                          org.eclipse.core.runtime.IProgressMonitor jobMonitor) throws ToolException {
        class LaunchMonitor extends NullProgressMonitor {
            boolean cancelledByEdt() { return super.isCanceled(); }

            @Override public boolean isCanceled() {
                return super.isCanceled() || jobMonitor.isCanceled();
            }
        }
        var monitor = new LaunchMonitor();
        try {
            if (monitor.isCanceled()) throw new org.eclipse.core.runtime.OperationCanceledException();
            return new Attempt(configuration.launch(mode, monitor), monitor.cancelledByEdt());
        } catch (org.eclipse.core.runtime.OperationCanceledException e) {
            throw e;
        } catch (CoreException | RuntimeException e) {
            throw new ToolException("Не удалось запустить профиль '" + configuration.getName() + "': " + e.getMessage(), e);
        }
    }
}
