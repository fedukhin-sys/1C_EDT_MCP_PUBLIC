package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegisterType;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.DefaultDataLockControlMode;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.Report;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import java.util.UUID;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import org.eclipse.emf.ecore.EStructuralFeature;
import jakarta.inject.Inject;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Создаёт top-object MdObject выбранного kind в проекте.
 *
 * <p>Применённые Spike-amendments (см. {@code docs/superpowers/notes/2026-05-15-spike-stage-5.md}):
 * <ul>
 *   <li>Spike 6: {@code getTopObjectByFqn(String)} / {@code attachTopObject(IBmObject, String)} —
 *       без namespace параметра. Транзакция уже namespace-scoped.</li>
 *   <li>Spike 8: Configuration root через литерал {@code "Configuration"}; fallback через
 *       {@link IConfigurationProvider}+{@code toTransactionObject} если null.</li>
 *   <li>Spike 3: FQN литералом {@code "<kind>.<name>"} — {@code ITopObjectFqnGenerator} не используется.</li>
 *   <li>Spike 2 Order A: containment первый, потом {@code attachTopObject}.</li>
 * </ul>
 *
 * <p>Делает всю работу в одной BM read-write транзакции:
 *  1. находит Configuration root;
 *  2. проверяет, что top-object с таким FQN не существует (иначе ToolException);
 *  3. создаёт EObject штатным инициализатором EDT;
 *  4. задаёт имя и явно переданные свойства;
 *  5. добавляет в EList Configuration по containerFeature из {@link MdObjectRegistry};
 *  6. вызывает {@code txn.attachTopObject(obj, fqn)}.
 */
public final class MdObjectFactory {

    private final BmPersistentExecutor   executor;
    private final IConfigurationProvider cfgProvider;
    private final MdObjectRegistry       registry;

    private final IV8ProjectManager projects;

    public MdObjectFactory(BmPersistentExecutor executor,
                           IConfigurationProvider cfgProvider,
                           MdObjectRegistry registry) {
        this(executor, cfgProvider, registry, null);
    }

    @Inject
    public MdObjectFactory(BmPersistentExecutor executor, IConfigurationProvider cfgProvider,
                           MdObjectRegistry registry, IV8ProjectManager projects) {
        this.projects = projects;
        this.executor = executor;
        this.cfgProvider = cfgProvider;
        this.registry = registry;
    }

    /**
     * Создаёт MdObject и возвращает его FQN.
     *
     * @throws ToolException — unknown kind / non-creatable kind / duplicate name
     */
    public String create(IProject project, String kindName, String name,
                         String synonym, String comment) throws ToolException {
        return create(project, kindName, name, synonym, comment, null);
    }

    public String create(IProject project, String kindName, String name, String synonym, String comment,
                         java.util.UUID uuid) throws ToolException {
        return create(project, kindName, name, synonym, comment, uuid, CommonModuleOptions.EMPTY);
    }

    public String create(IProject project, String kindName, String name, String synonym, String comment,
                         UUID uuid, CommonModuleOptions options) throws ToolException {
        return create(project, kindName, name, synonym, comment, uuid, options, null);
    }

    public String create(IProject project, String kindName, String name, String synonym, String comment,
                         UUID uuid, CommonModuleOptions options, CommandOptions commandOptions) throws ToolException {
        MdObjectKind kind = registry.get(kindName);
        if (kind == null) {
            throw new ToolException("md object kind '" + kindName + "' is not supported");
        }
        MdNames.requireValid(name);
        if (kind.containerFeatureName() == null) {
            throw new ToolException("md object kind '" + kindName + "' is not creatable (root or virtual)");
        }
        String fqn = kindName + "." + name;
        // Новый объект дописывается в коллекцию корня: судит корень конфигурации.
        executor.requireEditable(project, "Configuration");
        IV8Project v8Project = projects == null ? null : projects.getProject(project);
        if (projects != null && v8Project == null) throw new ToolException("EDT ещё не зарегистрировал проект " + project.getName());
        NativeDefaults nativeFactory = v8Project == null ? null : resolveFactory(v8Project);
        EClass type = (EClass) MdClassPackage.eINSTANCE.getEClassifier(kindName);
        Throwable[] err = new Throwable[1];
        executor.execute(project, "MCP create " + fqn, (IBmSingleNamespaceTask<Void>) txn -> {
            try {
                if (txn.getTopObjectByFqn(fqn) != null) {
                    throw new ToolException("name '" + name + "' already exists in project '"
                            + project.getName() + "' for kind " + kindName);
                }
                Configuration cfg = MdObjectLocator.configuration(txn, project, cfgProvider);
                MdObject obj = nativeFactory == null
                        ? createFallback(type) : nativeFactory.create(type);
                if (obj == null) throw new ToolException("Фабрика EDT не создала " + kindName);
                obj.setName(name);
                if (uuid != null) obj.setUuid(uuid);
                else if (obj.getUuid() == null) obj.setUuid(UUID.randomUUID());
                if (comment != null) obj.setComment(comment);
                if (synonym != null && !synonym.isEmpty()) {
                    Language language = cfg.getDefaultLanguage();
                    String code = language == null ? null : language.getLanguageCode();
                    obj.getSynonym().put(code == null || code.isEmpty() ? "ru" : code, synonym);
                }
                if (obj instanceof CommonModule module) options.apply(module);
                if (obj instanceof com._1c.g5.v8.dt.metadata.mdclass.CommonCommand command) {
                    if (commandOptions != null) commandOptions.apply(command, txn, v8Project);
                    if (v8Project != null && command.getGroup() == null) {
                        command.setGroup(CommandOptions.group("ActionsPanelTools", txn, v8Project));
                    }
                }
                EStructuralFeature lock = type.getEStructuralFeature("dataLockControlMode");
                DefaultDataLockControlMode mode = cfg.getDataLockControlMode();
                // Смешанный режим допускает оба значения: выбор зависит от вида объекта.
                if (lock != null && (mode == DefaultDataLockControlMode.MANAGED || mode == DefaultDataLockControlMode.AUTOMATIC)) {
                    obj.eSet(lock, mode);
                }
                addToContainer(cfg, kind.containerFeatureName(), obj);
                txn.attachTopObject((IBmObject) obj, fqn);
                if (nativeFactory != null) nativeFactory.fillDefaultReferences(obj);
                return null;
            } catch (ToolException e) {
                err[0] = e;
                return null;
            }
        });
        if (err[0] instanceof ToolException) throw (ToolException) err[0];
        return fqn;
    }

    /** Изолирует API инициализаторов, которое отличается между версиями EDT. */
    private interface NativeDefaults {
        MdObject create(EClass type);
        void fillDefaultReferences(MdObject object);
    }

    private static NativeDefaults resolveFactory(IV8Project project) {
        try {
            NativeDefaults defaults = NativeFactory.forProject(project);
            if (defaults == null) ToolWarnings.add("Сервис фабрики EDT недоступен, применены базовые значения EMF.");
            return defaults;
        } catch (NoClassDefFoundError | NoSuchMethodException | NoSuchMethodError | com.google.inject.ConfigurationException unavailable) {
            ToolWarnings.add("Фабрика EDT недоступна (" + unavailable.getClass().getSimpleName()
                    + "), применены базовые значения EMF.");
            return null;
        }
    }

    private record NativeFactory(IModelObjectFactory factory, IV8Project project) implements NativeDefaults {
        static NativeDefaults forProject(IV8Project project) throws NoSuchMethodException {
            var provider = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(URI.createURI("object.mdo"));
            if (provider == null) return null;
            IModelObjectFactory factory = provider.get(IModelObjectFactory.class);
            if (factory == null) return null;
            IModelObjectFactory.class.getMethod("create", EClass.class, IV8Project.class);
            IModelObjectFactory.class.getMethod("fillDefaultReferences", EObject.class);
            return new NativeFactory(factory, project);
        }

        @Override public MdObject create(EClass type) { return factory.create(type, project); }
        @Override public void fillDefaultReferences(MdObject object) { factory.fillDefaultReferences(object); }
    }

    private static MdObject createFallback(EClass type) {
        MdObject obj = (MdObject) MdClassFactory.eINSTANCE.create(type);
        if (obj instanceof CommonModule module) {
            module.setServer(true);
            module.setReturnValuesReuse(ReturnValuesReuse.DONT_USE);
        } else if (obj instanceof DataProcessor processor) {
            processor.setUseStandardCommands(true);
        } else if (obj instanceof Report report) {
            report.setUseStandardCommands(true);
        } else if (obj instanceof AccumulationRegister register) {
            register.setRegisterType(AccumulationRegisterType.TURNOVERS);
            register.setDataLockControlMode(DefaultDataLockControlMode.MANAGED);
        } else if (obj instanceof ExchangePlan plan) {
            plan.setThisNode(UUID.randomUUID());
        }
        return obj;
    }

    @SuppressWarnings("unchecked")
    private static void addToContainer(Configuration cfg, String accessor, EObject obj) {
        try {
            Object list = cfg.getClass().getMethod(accessor).invoke(cfg);
            ((List<EObject>) list).add(obj);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("missing accessor " + accessor + " on Configuration", e);
        }
    }
}
