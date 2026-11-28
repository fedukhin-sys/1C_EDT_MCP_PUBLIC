package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationSettings;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import com._1c.g5.wiring.ServiceAccess;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;

/**
 * Контекст связей проекта с базами: в какой git-ветке проект сейчас (T80, A16).
 *
 * <p>EDT хранит связи баз с проектом по контекстам: у проекта под git каждая ветка ведёт свою привязку
 * ({@code AssociationData.properties} в каталоге контекста), у проекта без git есть только контекст по
 * умолчанию. Запись «основной базы» с пустым контекстом ушла бы в контекст по умолчанию, а не в ветку, на
 * которой стоит проект, и деплой пошёл бы в базу не той ветки. Правильный контекст даёт только
 * {@code IInfobaseAssociationContextProvider.get(project)}: короткое имя ветки не годится, ключ контекста
 * это полный ref. Рабочий git-репозиторий только читается.
 *
 * <p>Совместимость с EDT 2023.x: провайдера контекстов там может не быть, поэтому он берётся рефлексией по имени
 * класса. Нет класса или метода: ветки без контекстов, берётся пустой контекст без предупреждений. Провайдер есть,
 * но сервис не поднялся или ответил ошибкой: ветка проекта неизвестна, это {@link Current#problem()}, и
 * вызывающий либо отказывает (запись связи), либо предупреждает (чтение).
 */
public class BranchContext {

    /** Интерфейс провайдера контекстов связей (есть на 2026.x). */
    static final String PROVIDER = "com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider";

    /** Источник контекста проекта; исключение означает «ветку определить не удалось». */
    @FunctionalInterface
    public interface Source {
        InfobaseAssociationContext get(IProject project) throws Exception;
    }

    /**
     * Контекст проекта сейчас.
     *
     * @param context контекст для API связей; пустой, если ветки нет или она неизвестна
     * @param problem почему ветку определить не удалось ({@code null}, если всё в порядке)
     * @param note почему на этой ветке EDT контекстов нет (провайдера нет); не проблема, только пояснение
     */
    public record Current(InfobaseAssociationContext context, String problem, String note) {

        /** Контекст без пояснения. */
        public Current(InfobaseAssociationContext context, String problem) {
            this(context, problem, null);
        }

        /**
         * Проект стоит на ветке со своим контекстом связей. {@code getContext} вызывается под защитой от
         * {@link LinkageError}: на старой ветке EDT метода может не быть, тогда ветки нет.
         */
        public boolean hasBranch() {
            return context != null && keyOf(context::getContext).isPresent();
        }

        /** Ключ контекста для ответа инструмента: полный ref ветки или {@code default}. */
        public String label() {
            return context == null ? "default" : keyOf(context::getContext).orElse("default");
        }

        /** Ключ контекста; нет метода в этой версии EDT ({@link LinkageError}) - ключа нет. */
        public static Optional<String> keyOf(Supplier<Optional<String>> getContext) {
            try {
                Optional<String> key = getContext.get();
                return key == null ? Optional.empty() : key;
            } catch (LinkageError e) {
                return Optional.empty();
            }
        }
    }

    private final Function<Consumer<String>, Source> sourceSupplier;
    private Source source;
    private boolean sourceResolved;
    /** Почему провайдера контекстов нет (старая ветка EDT); {@code null}, если он есть. */
    private String absentReason;

    /** Боевой экземпляр: провайдер контекстов платформы, найденный при первом обращении. */
    @Inject
    public BranchContext() {
        this(BranchContext::platformSource);
    }

    private BranchContext(Function<Consumer<String>, Source> sourceSupplier) {
        this.sourceSupplier = sourceSupplier;
    }

    /** Источник задан явно (тесты). */
    public static BranchContext of(Source source) {
        return new BranchContext(onAbsent -> source);
    }

    /** Ветки не поддерживаются: всегда контекст по умолчанию (старая ветка EDT, тесты). */
    public static BranchContext none() {
        return new BranchContext(onAbsent -> null);
    }

    /** Общий боевой экземпляр для статических проверок ({@link InfobaseGuard}). */
    public static BranchContext platform() {
        return PlatformHolder.INSTANCE;
    }

    private static final class PlatformHolder {
        static final BranchContext INSTANCE = new BranchContext();
    }

    /** Контекст проекта сейчас; не бросает. */
    public Current current(IProject project) {
        Source s = source();
        if (s == null) {
            return new Current(InfobaseAssociationContext.empty(), null, absentReason());
        }
        try {
            InfobaseAssociationContext context = s.get(project);
            if (context == null) {
                return new Current(InfobaseAssociationContext.empty(),
                    "провайдер контекстов связей не вернул контекст проекта '" + name(project) + "'");
            }
            return new Current(context, null);
        } catch (Exception | LinkageError e) {
            return new Current(InfobaseAssociationContext.empty(),
                "не удалось определить git-ветку проекта '" + name(project) + "' (контекст связей с базами): " + e);
        }
    }

    private static String name(IProject project) {
        return project == null ? "?" : project.getName();
    }

    private synchronized Source source() {
        if (!sourceResolved) {
            source = sourceSupplier.apply(reason -> absentReason = reason);
            sourceResolved = true;
        }
        return source;
    }

    private synchronized String absentReason() {
        return absentReason;
    }

    /**
     * Параметры связи для контекста ветки: {@code associate} без контекста пишет в контекст по умолчанию, а
     * {@code setDefaultInfobase} в контекст ветки не нашёл бы свою базу. Нет ветки: как раньше. Нет перегрузки с
     * контекстом (старая ветка EDT): прежние параметры и предупреждение вызова.
     */
    public static InfobaseAssociationSettings settings(Current current) {
        if (!current.hasBranch()) {
            return InfobaseAssociationSettings.notSynchronized();
        }
        try {
            return InfobaseAssociationSettings.notSynchronized(current.context());
        } catch (LinkageError e) {
            ToolWarnings.add("связь записана без контекста ветки: в этой версии EDT нет параметров связи с контекстом (" + e + ")");
            return InfobaseAssociationSettings.notSynchronized();
        }
    }

    /** Загрузка класса по имени: загрузчик бандла в EDT, подстановка в тесте. */
    @FunctionalInterface
    public interface ClassLookup {
        Class<?> load(String name) throws ClassNotFoundException;
    }

    /** Получение управляемого сервиса по его типу; сервиса нет - исключение или {@code null}. */
    @FunctionalInterface
    public interface ServiceLookup {
        Object get(Class<?> type);
    }

    /** Провайдер задан поиском класса и сервиса (тесты старой и новой ветки EDT). */
    public static BranchContext reflective(ClassLookup classes, ServiceLookup services) {
        return new BranchContext(onAbsent -> reflectiveSource(classes, services, onAbsent));
    }

    /** Провайдер платформы. */
    @SuppressWarnings("unchecked")
    static Source platformSource(Consumer<String> onAbsent) {
        return reflectiveSource(name -> Class.forName(name), type -> ServiceAccess.get((Class<Object>) type), onAbsent);
    }

    /**
     * Провайдер рефлексией. Нет класса или метода ({@code null}): на этой ветке EDT контекстов нет, причина уходит в
     * {@code onAbsent} и показывается как пояснение. Сервис берётся при каждом вызове: он управляемый, поднимается
     * позже запуска плагина.
     */
    static Source reflectiveSource(ClassLookup classes, ServiceLookup services, Consumer<String> onAbsent) {
        Class<?> type;
        Method get;
        try {
            type = classes.load(PROVIDER);
            get = type.getMethod("get", IProject.class);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            onAbsent.accept("провайдера контекстов связей (git-ветка) на этой ветке EDT нет: " + e);
            return null;
        }
        return project -> {
            Object service;
            try {
                service = services.get(type);
            } catch (RuntimeException | LinkageError e) {
                throw new IllegalStateException("сервис контекстов связей недоступен: " + e, e);
            }
            if (service == null) {
                throw new IllegalStateException("сервис контекстов связей не найден");
            }
            try {
                return (InfobaseAssociationContext) get.invoke(service, project);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception exception) {
                    throw exception;
                }
                throw e;
            }
        };
    }
}
