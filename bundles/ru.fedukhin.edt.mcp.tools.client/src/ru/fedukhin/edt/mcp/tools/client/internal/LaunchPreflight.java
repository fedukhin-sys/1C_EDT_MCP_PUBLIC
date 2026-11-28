package ru.fedukhin.edt.mcp.tools.client.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtApplicationState;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncStateProbe;
import ru.fedukhin.edt.mcp.tools.infobase.internal.UpdateStateRule;

/**
 * Что сделает запуск launch-конфигурации ещё до запуска: какой проект и какую базу она назовёт и обновит ли EDT
 * базу сама. Запуск по конфигурации ({@code RuntimeClientLaunchDelegate}) обновляет базу без вопросов, если
 * {@code getUpdateState} приложения не {@code UPDATED}, а атрибута «без обновления» у конфигурации нет.
 *
 * <p>Ничего не пишет: состояние берёт {@link EdtApplicationState} (то же, что {@code get_infobase_sync_state}).
 * Что не удалось узнать — не исключение, а {@link Target#updateError()}: решает вызывающий (неизвестность не
 * отказывает, а предупреждает).
 */
public class LaunchPreflight {

    /**
     * @param projectName проект из {@code ATTR_PROJECT_NAME}; {@code null} — не задан
     * @param infobase база конфигурации; {@code null} — не определена
     * @param webClient конфигурация запускает веб-клиент: процесса 1С у такого запуска нет
     * @param updateState имя константы {@code ApplicationUpdateState} первого проекта, который запуск обновит
     *     (иначе {@code UPDATED}); {@code null} — узнать не удалось
     * @param updateError почему не удалось узнать состояние; {@code null}, если оно получено
     * @param stateProject проект, чьё состояние в {@code updateState} или чьё состояние не удалось узнать
     */
    public record Target(String projectName, InfobaseReference infobase, boolean webClient, String updateState,
                         String updateError, String stateProject) { }

    /** Проект рабочей области по имени; {@code null} — нет или закрыт. */
    @FunctionalInterface
    public interface ProjectResolver {
        IProject open(String name);
    }

    /** Проекты расширений основного проекта; бросает, если список не получить. */
    @FunctionalInterface
    public interface ExtensionLister {
        List<IProject> of(IProject configuration) throws Exception;
    }

    /** Состояние обновления приложения базы для проекта. */
    @FunctionalInterface
    public interface StateReader {
        EdtApplicationState.Result read(IProject project, InfobaseReference infobase);
    }

    private final InfobaseLookup lookup;
    private final ProjectResolver resolver;
    private final ExtensionLister extensions;
    private final StateReader reader;

    @Inject
    public LaunchPreflight(InfobaseLookup lookup, IV8ProjectManager projects) {
        this(lookup, LaunchPreflight::workspaceProject, extensionLister(projects), LaunchPreflight::stateOf);
    }

    /** Все три чтения подставные (тесты). */
    public LaunchPreflight(InfobaseLookup lookup, ProjectResolver resolver, ExtensionLister extensions,
                           StateReader reader) {
        this.lookup = lookup;
        this.resolver = resolver;
        this.extensions = extensions;
        this.reader = reader;
    }

    public Target inspect(ILaunchConfiguration configuration) {
        String project = null;
        String applicationId = "";
        boolean web = false;
        try {
            project = emptyToNull(configuration.getAttribute(LaunchConfigService.ATTR_PROJECT_NAME, ""));
            applicationId = configuration.getAttribute(LaunchConfigService.ATTR_APPLICATION_ID, "");
            web = !configuration.getAttribute(LaunchConfigService.ATTR_CLIENT_AUTO_SELECT, false)
                && "web".equals(ru.fedukhin.edt.mcp.tools.client.ListLaunchConfigurationsTool.mapClientType(
                    configuration.getAttribute(LaunchConfigService.ATTR_CLIENT_TYPE, "")));
        } catch (CoreException e) {
            return new Target(project, null, web, null, "не прочитать атрибуты конфигурации: " + e.getMessage(),
                project);
        }
        InfobaseReference infobase = infobaseOf(applicationId);
        if (project == null) return new Target(null, infobase, web, null, "в конфигурации не задан проект", null);
        if (infobase == null) {
            return new Target(project, null, web, null, "базу конфигурации (ATTR_APPLICATION_ID) не определить",
                project);
        }
        IProject main = resolver.open(project);
        if (main == null) {
            return new Target(project, infobase, web, null, "проект " + project + " не открыт в рабочей области",
                project);
        }
        // Запуск обновляет основной проект и его расширения: любой не UPDATED или неизвестный - итог не UPDATED.
        List<IProject> all = new ArrayList<>();
        all.add(main);
        try {
            all.addAll(extensions.of(main));
        } catch (Exception | LinkageError e) {
            return new Target(project, infobase, web, null,
                "не получить список расширений проекта " + project + ": " + McpJobs.describe(e), project);
        }
        for (IProject candidate : all) {
            EdtApplicationState.Result state;
            try {
                state = reader.read(candidate, infobase);
                // EDT может вернуть UPDATED по старой модели до импорта внешней правки.
                if (state != null && UpdateStateRule.UPDATED.equals(state.state())
                        && !candidate.getFolder("src").isSynchronized(IResource.DEPTH_INFINITE)) {
                    return new Target(project, infobase, web, null,
                        "Файлы src проекта " + candidate.getName() + " изменены вне EDT. "
                        + "Обновите проект и повторите проверку.", candidate.getName());
                }
            } catch (RuntimeException | LinkageError e) {
                state = new EdtApplicationState.Result(null, McpJobs.describe(e));
            }
            if (state == null || state.state() == null) {
                String why = state == null ? "нет ответа" : state.error();
                return new Target(project, infobase, web, null,
                    "состояние проекта " + candidate.getName() + ": " + why, candidate.getName());
            }
            if (!UpdateStateRule.UPDATED.equals(state.state())) {
                return new Target(project, infobase, web, state.state(), null, candidate.getName());
            }
        }
        return new Target(project, infobase, web, UpdateStateRule.UPDATED, null, project);
    }

    private InfobaseReference infobaseOf(String applicationId) {
        if (applicationId == null || applicationId.isEmpty()) return null;
        try {
            Optional<InfobaseReference> ref = lookup.findByUuid(UUID.fromString(applicationId));
            return ref.orElse(null);
        } catch (IllegalArgumentException e) {
            return null;   // приложение другого рода, не база
        }
    }

    private static IProject workspaceProject(String name) {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        return project.exists() && project.isOpen() ? project : null;
    }

    private static ExtensionLister extensionLister(IV8ProjectManager projects) {
        return configuration -> {
            try {
                return new ArrayList<>(com._1c.g5.v8.dt.core.platform.IDependentProject.getDependent(configuration,
                    projects.getProjects(IExtensionProject.class)));
            } catch (LinkageError e) {
                return SyncStateProbe.dependentOf(configuration, projects.getProjects(IExtensionProject.class));
            }
        };
    }

    private static EdtApplicationState.Result stateOf(IProject project, InfobaseReference infobase) {
        try {
            return EdtApplicationState.queryOwn(project, infobase);
        } catch (RuntimeException | LinkageError e) {
            return new EdtApplicationState.Result(null, "состояние приложения не получить: " + McpJobs.describe(e));
        }
    }

    private static String emptyToNull(String text) {
        return text == null || text.isEmpty() ? null : text;
    }
}
