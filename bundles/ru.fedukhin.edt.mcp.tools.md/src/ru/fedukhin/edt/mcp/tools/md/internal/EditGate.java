package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.wiring.ServiceAccess;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.ecore.EObject;
import org.osgi.framework.Bundle;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;

/**
 * Гейт редактируемости: запись в объект на поддержке отказывает до открытия пишущей транзакции и
 * до первого байта в файл (находка A12). Только проверки: параметры проекта и настройки поддержки
 * гейт не меняет.
 *
 * <p>Решение идёт от EDT: {@code IModelEditingSupport.canEdit/canDelete} в режиме {@code DIRECT},
 * внутри read-транзакции. Порядок: сначала резолв цели, затем суждение, иначе опечатка в имени
 * выглядела бы запретом.
 *
 * <table>
 * <tr><td>проект расширения</td><td>разрешить: своей поставки на поддержке у него нет</td></tr>
 * <tr><td>сервиса нет (старая ветка EDT)</td><td>разрешить с предупреждением</td></tr>
 * <tr><td>файл не сопоставился с объектом</td><td>разрешить с предупреждением</td></tr>
 * <tr><td>FQN не найден</td><td>разрешить молча: инструмент сам ответит «не найден»</td></tr>
 * <tr><td>сбой чтения модели до нахождения объекта</td><td>разрешить с предупреждением</td></tr>
 * <tr><td>объект найден, запрет, сбой выбора вложенного элемента или сбой проверки</td><td>отказ</td></tr>
 * <tr><td>API сервиса есть, но сервис не поднялся или вызов упал</td><td>отказ на найденном объекте</td></tr>
 * </table>
 *
 * <p>Методы возвращают текст предупреждения или {@code null}; предупреждение также уходит в
 * {@link ToolWarnings} и попадает в ответ инструмента.
 */
public final class EditGate {

    /** Ответ EDT о правах на объект; сбой проверки выражается исключением. */
    public interface EditingPolicy {
        boolean canEdit(EObject object);

        boolean canDelete(EObject object);
    }

    /** Найти верхний объект цели в read-транзакции и там же вынести суждение; {@code null} на входе: не найден. */
    @FunctionalInterface
    public interface TargetResolver {
        Verdict withTarget(IProject project, EditTarget target, Function<EObject, Verdict> check);
    }

    /** Итог суждения. {@code refusal} задан только у запрета. */
    public record Verdict(boolean found, String refusal) {
        static final Verdict ALLOWED = new Verdict(true, null);
        static final Verdict NOT_FOUND = new Verdict(false, null);
    }

    private enum Action { EDIT, DELETE }

    private final TargetResolver resolver;
    private final Supplier<EditingPolicy> policy;
    private final Predicate<IProject> extensionProject;

    /** Test seam и общий конструктор. */
    public EditGate(TargetResolver resolver, Supplier<EditingPolicy> policy, Predicate<IProject> extensionProject) {
        this.resolver = resolver;
        this.policy = policy;
        this.extensionProject = extensionProject;
    }

    /** Гейт над данным менеджером модели. */
    public static EditGate forModel(IBmModelManager models) {
        return new EditGate(modelResolver(models), ReflectiveEditingPolicy::fromPlatform,
            EditGate::isExtensionProject);
    }

    /** Гейт для бандлов и инструментов без инъекции менеджера модели. */
    public static EditGate fromPlatform() {
        return new EditGate(bmResolver(() -> ServiceAccess.get(IBmModelManager.class)),
            ReflectiveEditingPolicy::fromPlatform, EditGate::isExtensionProject);
    }

    /** Поиск цели в read-транзакции модели проекта. */
    public static TargetResolver modelResolver(IBmModelManager models) {
        return bmResolver(() -> models);
    }

    private static TargetResolver bmResolver(Supplier<IBmModelManager> models) {
        return (project, target, check) -> models.get().executeReadOnlyTask(project,
            (IBmSingleNamespaceTask<Verdict>) txn -> {
                IBmObject top = txn.getTopObjectByFqn(target.topFqn());
                return check.apply(top);
            });
    }

    private static boolean isExtensionProject(IProject project) {
        return ServiceAccess.get(IV8ProjectManager.class).getProject(project) instanceof IExtensionProject;
    }

    /** Файл не сопоставился с объектом: запись разрешена с предупреждением. */
    public String requireEditable(IProject project, IFile file) throws ToolException {
        EditTarget target = EditTarget.ofFile(file);
        String path = String.valueOf(file.getFullPath());
        if (target == null) {
            return skipped(project, "файл '" + path + "' не сопоставлен с объектом метаданных, "
                + "редактируемость не проверена");
        }
        return check(project, target, Action.EDIT, "объект '" + target.displayName() + "' не найден в модели "
            + "для файла '" + path + "', редактируемость не проверена");
    }

    /** FQN верхнего объекта; ненайденный FQN не считается запретом. */
    public String requireEditable(IProject project, String fqn) throws ToolException {
        return check(project, EditTarget.ofFqn(fqn), Action.EDIT, null);
    }

    /** Уже резолвленный объект; вызывать внутри read-транзакции. */
    public String requireEditable(IProject project, EObject object) throws ToolException {
        return checkResolved(project, object, Action.EDIT);
    }

    /** FQN верхнего объекта; ненайденный FQN не считается запретом. */
    public String requireDeletable(IProject project, String fqn) throws ToolException {
        return check(project, EditTarget.ofFqn(fqn), Action.DELETE, null);
    }

    /** Уже резолвленный объект; вызывать внутри read-транзакции. */
    public String requireDeletable(IProject project, EObject object) throws ToolException {
        return checkResolved(project, object, Action.DELETE);
    }

    private String checkResolved(IProject project, EObject object, Action action) throws ToolException {
        if (inExtension(project)) {
            return null;
        }
        String name = object == null ? "null" : object.eClass() == null ? object.toString() : object.eClass().getName();
        EditingPolicy current;
        try {
            current = lookupPolicy();
        } catch (RuntimeException | LinkageError e) {
            return warn(unavailable(e));
        }
        Verdict verdict = judge(object, current, action, name);
        if (verdict.refusal() != null) {
            throw new ToolException(verdict.refusal());
        }
        return verdict.found() ? null : warn("объект не резолвлен, редактируемость не проверена");
    }

    private String check(IProject project, EditTarget target, Action action, String notFoundWarning)
            throws ToolException {
        if (inExtension(project)) {
            return null;
        }
        EditingPolicy current;
        try {
            current = lookupPolicy();
        } catch (RuntimeException | LinkageError e) {
            return warn(unavailable(e));
        }
        Verdict verdict;
        try {
            verdict = resolver.withTarget(project, target, top -> judgeTarget(top, target, current, action));
        } catch (RuntimeException | LinkageError e) {
            return warn("модель не ответила на '" + target.displayName() + "' (" + e
                + "), редактируемость не проверена");
        }
        if (verdict.refusal() != null) {
            throw new ToolException(verdict.refusal());
        }
        return verdict.found() || notFoundWarning == null ? null : warn(notFoundWarning);
    }

    /** Верхний объект найден, значит права важны: сбой выбора вложенного элемента не разрешает запись. */
    private static Verdict judgeTarget(EObject top, EditTarget target, EditingPolicy policy, Action action) {
        EObject object;
        try {
            object = target.pick(top);
        } catch (RuntimeException | LinkageError e) {
            return new Verdict(true, "не удалось проверить редактируемость объекта '" + target.displayName() + "' ("
                + e + "). Ничего не записано");
        }
        return judge(object, policy, action, target.displayName());
    }

    private static Verdict judge(EObject object, EditingPolicy policy, Action action, String name) {
        if (object == null || object.eIsProxy()) {
            return Verdict.NOT_FOUND;
        }
        boolean allowed;
        try {
            allowed = action == Action.EDIT ? policy.canEdit(object) : policy.canDelete(object);
        } catch (RuntimeException | LinkageError e) {
            // Объект есть, а права неизвестны: писать вслепую нельзя.
            return new Verdict(true, "не удалось проверить редактируемость объекта '" + name + "' (" + e
                + "). Ничего не записано");
        }
        if (allowed) {
            return Verdict.ALLOWED;
        }
        return new Verdict(true, action == Action.EDIT
            ? "объект '" + name + "' на поддержке, не редактируется (EDT: canEdit=false). Ничего не записано: "
                + "разрешите изменение в настройках поддержки или внесите правку расширением"
            : "объект '" + name + "' на поддержке, удалять нельзя (EDT: canDelete=false). Ничего не удалено");
    }

    private EditingPolicy lookupPolicy() {
        EditingPolicy current = policy.get();
        if (current == null) {
            throw new IllegalStateException("сервис не найден");
        }
        return current;
    }

    private static String unavailable(Throwable e) {
        return "сервис EDT IModelEditingSupport недоступен (" + e + "), редактируемость не проверена";
    }

    private boolean inExtension(IProject project) {
        try {
            return extensionProject.test(project);
        } catch (RuntimeException | LinkageError e) {
            // Вид проекта неизвестен: решит сам сервис EDT, это строже, чем пропуск.
            return false;
        }
    }

    private String skipped(IProject project, String warning) {
        return inExtension(project) ? null : warn(warning);
    }

    private static String warn(String warning) {
        ToolWarnings.add(warning);
        return warning;
    }

    /**
     * Доступ к {@code IModelEditingSupport} рефлексией: сервис не зарегистрирован в OSGi и берётся из
     * инжектора {@code V8CorePlugin}, а на старых ветках EDT его может не быть. Источник приёма:
     * {@code keyfire/edt-bridge} (Apache-2.0), {@code FormWriteGateway.coreService}, код написан заново
     * на рефлексии, см. {@code NOTICE}.
     */
    public static final class ReflectiveEditingPolicy implements EditingPolicy {

        private static final String CORE_BUNDLE = "com._1c.g5.v8.dt.core";
        private static final String CORE_PLUGIN = "com._1c.g5.v8.dt.internal.core.V8CorePlugin";
        private static final String SUPPORT = "com._1c.g5.v8.dt.core.model.IModelEditingSupport";
        private static final String MODE = "com._1c.g5.v8.dt.core.model.EditingMode";

        private final Object service;
        private final Method canEdit;
        private final Method canDelete;
        private final Object direct;

        private ReflectiveEditingPolicy(Object service, Method canEdit, Method canDelete, Object direct) {
            this.service = service;
            this.canEdit = canEdit;
            this.canDelete = canDelete;
            this.direct = direct;
        }

        /** Загрузка класса по имени: бандл ядра в EDT, подстановка в тесте. */
        @FunctionalInterface
        public interface ClassSource {
            Class<?> load(String name) throws ClassNotFoundException;
        }

        /** Политика живого EDT; сервиса нет: {@link IllegalStateException} с причиной. */
        public static EditingPolicy fromPlatform() {
            Bundle bundle = Platform.getBundle(CORE_BUNDLE);
            if (bundle == null) {
                throw new IllegalStateException("нет бандла " + CORE_BUNDLE);
            }
            return fromClasses(bundle::loadClass);
        }

        /**
         * Различает два исхода. Нет API на этой ветке EDT: {@link IllegalStateException}, гейт разрешает
         * запись с предупреждением. API есть, но сервис не отдан или вызов упал по иной причине: политика,
         * которая на каждый вопрос бросает, и гейт откажет на найденном объекте, а не выключится молча.
         *
         * <p>{@code getInstance} вызывается рефлексией через объявленный тип {@code getInjector}: каст к
         * {@code Injector} нашего бандла упал бы при другой сборке Guice у ядра и выключил бы гейт.
         */
        public static EditingPolicy fromClasses(ClassSource classes) {
            Class<?> support;
            Class<?> mode;
            Method getDefault;
            Method getInjector;
            Method getInstance;
            try {
                support = classes.load(SUPPORT);
                mode = classes.load(MODE);
                Class<?> plugin = classes.load(CORE_PLUGIN);
                getDefault = plugin.getMethod("getDefault");
                getInjector = plugin.getMethod("getInjector");
                getInstance = getInjector.getReturnType().getMethod("getInstance", Class.class);
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
                throw new IllegalStateException(e.toString(), e);
            }
            Object service;
            try {
                Object injector = getInjector.invoke(getDefault.invoke(null));
                service = getInstance.invoke(injector, support);
            } catch (InvocationTargetException e) {
                if (isMissingBinding(e.getCause())) {
                    throw new IllegalStateException(String.valueOf(e.getCause()), e.getCause());
                }
                return failing(e.getCause());
            } catch (IllegalAccessException | RuntimeException | LinkageError e) {
                return failing(e);
            }
            if (service == null) {
                return failing(new IllegalStateException("инжектор вернул null"));
            }
            try {
                return wrap(service, support, mode);
            } catch (ReflectiveOperationException | IllegalArgumentException e) {
                throw new IllegalStateException(e.toString(), e);
            }
        }

        /** Сравнение по имени: класс исключения может прийти из другой сборки Guice. */
        private static boolean isMissingBinding(Throwable cause) {
            return cause != null && "com.google.inject.ConfigurationException".equals(cause.getClass().getName());
        }

        private static EditingPolicy failing(Throwable cause) {
            String reason = "сервис IModelEditingSupport найден, но не отвечает: " + cause;
            return new EditingPolicy() {
                @Override
                public boolean canEdit(EObject object) {
                    throw new IllegalStateException(reason, cause);
                }

                @Override
                public boolean canDelete(EObject object) {
                    throw new IllegalStateException(reason, cause);
                }
            };
        }

        /** Привязка к интерфейсу и перечислению сервиса; нет метода или значения: нет сервиса. */
        @SuppressWarnings({"unchecked", "rawtypes"})
        public static EditingPolicy wrap(Object service, Class<?> support, Class<?> mode)
                throws ReflectiveOperationException {
            return new ReflectiveEditingPolicy(service,
                support.getMethod("canEdit", EObject.class, mode),
                support.getMethod("canDelete", EObject.class, mode),
                Enum.valueOf((Class) mode, "DIRECT"));
        }

        @Override
        public boolean canEdit(EObject object) {
            return ask(canEdit, object);
        }

        @Override
        public boolean canDelete(EObject object) {
            return ask(canDelete, object);
        }

        private boolean ask(Method method, EObject object) {
            try {
                return (Boolean) method.invoke(service, object, direct);
            } catch (InvocationTargetException e) {
                throw new IllegalStateException(String.valueOf(e.getCause()), e.getCause());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e.toString(), e);
            }
        }
    }
}
