package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import jakarta.inject.Inject;
import java.util.Set;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Редактирование атрибутов метаданных по метамодели EDT.
 *
 * <p>Специализированные операции и совместимые псевдонимы:
 * <ul>
 *   <li>Any MdObject: synonym (String), comment (String).</li>
 *   <li>CommonModule additionally: server, client, externalConnection, global, privileged,
 *       serverCallsAllowed / serverCall (boolean — aliases).</li>
 *   <li>InformationRegister additionally: writeMode (String: Independent / RecorderSubordinate).</li>
 *   <li>Catalog/Document/Report/DataProcessor/InformationRegister/AccumulationRegister
 *       additionally: {@code defaultForm} — value-EObject формы. Маппится в kind-specific
 *       свойство (DefaultObjectForm/DefaultForm/DefaultRecordForm/DefaultListForm). Резолв FQN
 *       формы делает {@link ru.fedukhin.edt.mcp.tools.md.SetMdPropertyTool}.</li>
 *   <li>Attribute/Dimension/Resource: synonym (String), comment (String);
 *       type — только через add_attribute/rename_attribute.</li>
 * </ul>
 *
 * <p>Spike 4 amendment: synonym пишется в {@code EMap<String,String>} с ключом = languageCode
 * (получается из {@link IV8Project#getDefaultLanguage()} с fallback на "ru"). LocalString-типа
 * как такового в EDT не существует — {@code MdObject.getSynonym()} возвращает
 * {@code EMap<String, String>} напрямую.
 *
 * <p>Адаптации API (verified via javap на CommonModule.class):
 * <ul>
 *   <li>"client" → {@code setClientManagedApplication(boolean)}</li>
 *   <li>"serverCallsAllowed" → {@code setServerCall(boolean)} (не setServerCallsAllowed)</li>
 * </ul>
 */
public final class PropertyAccessor {

    private static final Set<String> EXTENSION_ROOT_PROPERTIES = Set.of("vendor", "version", "synonym", "namePrefix",
            "configurationExtensionPurpose", "configurationExtensionCompatibilityMode", "keepMappingToExtendedConfigurationObjectsByIDs");
    private static final Set<String> COMMON_MD_PROPS = Set.of("synonym", "comment");
    private static final Set<String> COMMON_MODULE_FLAGS =
            Set.of("server", "client", "externalConnection", "global", "privileged",
                   "serverCallsAllowed", "serverCall", "clientManagedApplication", "clientOrdinaryApplication",
                   "returnValuesReuse");
    private static final Set<String> ATTRIBUTE_PROPS = Set.of("synonym", "comment", "type");
    /** InformationRegister-only properties (BUG-07). */
    private static final Set<String> INFORMATION_REGISTER_PROPS = Set.of("writeMode");
    /** Kinds whose objects support a "default form" (BUG-07 follow-up). */
    private static final Set<String> DEFAULT_FORM_KINDS =
            Set.of("Catalog", "Document", "Report", "DataProcessor",
                   "InformationRegister", "AccumulationRegister",
                   "ChartOfCharacteristicTypes", "ChartOfAccounts", "ChartOfCalculationTypes",
                   "BusinessProcess", "Task", "ExchangePlan");

    private final IV8ProjectManager projectManager;

    private final IMdAdoptedPropertyAccess adopted;
    private final IMdPropertyTypeProvider propertyTypes;

    public PropertyAccessor(IV8ProjectManager projectManager) {
        this(projectManager, null, null);
    }

    @Inject
    public PropertyAccessor(IV8ProjectManager projectManager,
            IMdAdoptedPropertyAccess adopted,
            IMdPropertyTypeProvider propertyTypes) {
        this.adopted = adopted;
        this.propertyTypes = propertyTypes;
        this.projectManager = projectManager;
    }

    /**
     * Устанавливает свойство {@code property} на объект {@code target}.
     *
     * @param target   MdObject или дочерний attribute/dimension/resource
     * @param kind     строковый kind ("Catalog", "CommonModule", "Attribute", "Dimension", "Resource", ...)
     * @param project  Eclipse-проект (нужен для определения языка при записи synonym)
     * @param property имя свойства метамодели или псевдоним
     * @param value    новое значение (String или Boolean)
     * @throws ToolException если свойство недоступно для записи, тип значения неверный,
     *                       или свойство "type" запрошено напрямую
     */
    public void set(EObject target, String kind, IProject project,
                    String property, Object value) throws ToolException {
        boolean isAttribute = "Attribute".equals(kind)
                || "Dimension".equals(kind)
                || "Resource".equals(kind);
        Set<String> allowed = isAttribute ? ATTRIBUTE_PROPS : COMMON_MD_PROPS;

        boolean isCommonModule = "CommonModule".equals(kind);
        boolean isInformationRegister = "InformationRegister".equals(kind);
        boolean isDefaultForm = "defaultForm".equals(property) && DEFAULT_FORM_KINDS.contains(kind);
        boolean isBusinessProcessTask = "task".equals(property) && "BusinessProcess".equals(kind);
        var adoptedObject = target instanceof MdObject md
                && md.getObjectBelonging() == ObjectBelonging.ADOPTED;
        // Эти два FQN разрешает SetMdPropertyTool, comment хранится в самом расширении.
        if (adoptedObject && !isDefaultForm && !isBusinessProcessTask && !isOwnExtensionProperty(target, property)) {
            setAdopted(target, project, property, value);
            return;
        }
        if (!allowed.contains(property)
                && !(isCommonModule && COMMON_MODULE_FLAGS.contains(property))
                && !(isInformationRegister && INFORMATION_REGISTER_PROPS.contains(property))
                && !isDefaultForm
                && !isBusinessProcessTask) {
            var feature = target.eClass() == null ? null : target.eClass().getEStructuralFeature(property);
            if (MdScalarProperty.localized(feature)) {
                @SuppressWarnings("unchecked")
                EMap<String, String> map = (EMap<String, String>) target.eGet(feature);
                setLocalized(map, project, value);
                return;
            }
            Object converted = MdScalarProperty.convert(target, feature, property, value);
            target.eSet(feature, converted);
            return;
        }
        try {
            switch (property) {
                case "comment":
                    invoke(target, "setComment", String.class, requireString(value, property));
                    break;
                case "synonym":
                    setSynonym(target, project, value);
                    break;
                case "type":
                    throw new ToolException(
                            "'type' is set via add_attribute/rename_attribute, not set_md_property");
                case "clientManagedApplication":
                case "client":
                    // Spike adaptation: CommonModule.setClientManagedApplication(boolean)
                    invoke(target, "setClientManagedApplication", boolean.class,
                            requireBoolean(value, property));
                    break;
                case "serverCall":
                case "serverCallsAllowed":
                    // Both names map to CommonModule.setServerCall(boolean). "serverCall"
                    // is the 1C-side property name; "serverCallsAllowed" kept for compat.
                    invoke(target, "setServerCall", boolean.class, requireBoolean(value, property));
                    break;
                case "writeMode":
                    // BUG-07: InformationRegister write mode (Independent / RecorderSubordinate).
                    setWriteMode(target, requireString(value, property));
                    break;
                case "defaultForm":
                    // BUG-07: kind-specific default form. value must be the form EObject
                    // already resolved (SetMdPropertyTool does the FQN lookup).
                    if (!(value instanceof EObject formObj)) {
                        throw new ToolException("'defaultForm' expects a resolved form EObject; "
                                + "callers must resolve the FQN before invoking the accessor");
                    }
                    setDefaultForm(target, kind, formObj);
                    break;
                case "task":
                    // 1.20.x: задача бизнес-процесса. value — уже отрезолвленный Task-EObject
                    // (SetMdPropertyTool делает FQN lookup); без задачи БП несёт error
                    // MdValidationChecker «Не выбрана задача бизнес-процесса».
                    if (!(value instanceof EObject taskObj)) {
                        throw new ToolException("'task' expects a resolved Task EObject; "
                                + "callers must resolve the FQN before invoking the accessor");
                    }
                    invoke(target, "setTask",
                            com._1c.g5.v8.dt.metadata.mdclass.Task.class, taskObj);
                    break;
                case "returnValuesReuse":
                    ReturnValuesReuse reuse = ReturnValuesReuse.get(requireString(value, property));
                    if (reuse == null) throw new ToolException("returnValuesReuse: " + ReturnValuesReuse.VALUES);
                    ((CommonModule) target).setReturnValuesReuse(reuse);
                    break;
                case "clientOrdinaryApplication":
                    ((CommonModule) target).setClientOrdinaryApplication(requireBoolean(value, property));
                    break;
                case "server":
                case "externalConnection":
                case "global":
                case "privileged":
                    String setter = "set" + Character.toUpperCase(property.charAt(0))
                            + property.substring(1);
                    invoke(target, setter, boolean.class, requireBoolean(value, property));
                    break;
                default:
                    throw new ToolException(
                            "property '" + property + "' is not whitelisted for kind " + kind);
            }
        } catch (ToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolException("failed to set " + property + ": " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private void setSynonym(EObject target, IProject project, Object value) throws ToolException {
        EMap<String, String> map;
        try {
            map = (EMap<String, String>) target.getClass().getMethod("getSynonym").invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new ToolException(
                    "target does not expose getSynonym(): " + target.getClass().getSimpleName());
        }
        if (map == null) {
            throw new ToolException(
                    "getSynonym() returned null on " + target.getClass().getSimpleName());
        }
        setLocalized(map, project, value);
    }

    private void setLocalized(EMap<String, String> map, IProject project, Object value) throws ToolException {
        if (value instanceof Map<?, ?> translations) {
            for (var entry : translations.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.isBlank() || !(entry.getValue() instanceof String)) {
                    throw new ToolException("synonym: ожидаются пары код языка — строка");
                }
            }
            translations.forEach((key, text) -> map.put((String) key, (String) text));
            return;
        }
        String text = requireString(value, "synonym");
        String langCode = "ru";
        if (project != null && projectManager != null) {
            try {
                IV8Project v8 = projectManager.getProject(project);
                if (v8 != null) {
                    Language lang = v8.getDefaultLanguage();
                    if (lang != null && lang.getLanguageCode() != null) {
                        langCode = lang.getLanguageCode();
                    }
                }
            } catch (com._1c.g5.v8.bm.core.BmDeadlockDetectedException deadlock) {
                throw deadlock;
            } catch (Throwable t) {
                // keep "ru" fallback
            }
        }
        map.put(langCode, text);
    }

    /** Версия, поставщик и представление в списке расширений относятся к самому расширению. */
    public static boolean isOwnExtensionProperty(EObject target, String property) {
        return "comment".equals(property) || (target instanceof Configuration
                && EXTENSION_ROOT_PROPERTIES.contains(property));
    }

    private void setAdopted(EObject target, IProject project, String property, Object value) throws ToolException {
        String canonical = switch (property) {
            case "client" -> "clientManagedApplication";
            case "serverCallsAllowed" -> "serverCall";
            default -> property;
        };
        var feature = target.eClass() == null ? null : target.eClass().getEStructuralFeature(canonical);
        boolean localized = MdScalarProperty.localized(feature);
        Object converted = localized ? null : MdScalarProperty.convert(target, feature, canonical, value);
        IV8Project v8 = projectManager == null ? null : projectManager.getProject(project);
        if (adopted == null || propertyTypes == null || v8 == null) {
            throw new ToolException("EDT не может определить состояние заимствованного свойства " + property);
        }
        var version = v8.getVersion();
        var type = propertyTypes.getPropertyType(target, feature, version);
        boolean extensible = type == MdPropertyType.EXTENSIBLE || (
                propertyTypes.hasPropertyType(target, feature, version, MdPropertyType.EXTENSIBLE)
                && adopted.hasPropertyState(target, feature, MdPropertyState.EXTENDED));
        if (!extensible) {
            throw new ToolException("Свойство " + property + " не переопределяется расширением в его текущем состоянии EDT: " + type);
        }
        if (localized) {
            @SuppressWarnings("unchecked")
            EMap<String, String> map = (EMap<String, String>) target.eGet(feature);
            setLocalized(map, project, value);
            adopted.setPropertyState(target, feature, MdPropertyState.EXTENDED);
        } else {
            adopted.setValue(target, feature, MdPropertyType.EXTENSIBLE, converted);
        }
    }

    /**
     * Sets {@code InformationRegister.writeMode} (BUG-07). The mdclass enum
     * {@code RegisterWriteMode} is resolved reflectively, so this class keeps no
     * compile-time dependency on the concrete enum type.
     */
    private static void setWriteMode(EObject target, String value) throws ToolException {
        try {
            Class<?> enumClass = Class.forName("com._1c.g5.v8.dt.metadata.mdclass.RegisterWriteMode");
            Object literal = enumClass.getMethod("get", String.class).invoke(null, value);
            if (literal == null) {
                literal = enumClass.getMethod("getByName", String.class).invoke(null, value);
            }
            if (literal == null) {
                throw new ToolException("unknown writeMode '" + value
                        + "'; expected 'Independent' or 'RecorderSubordinate'");
            }
            target.getClass().getMethod("setWriteMode", enumClass).invoke(target, literal);
        } catch (ToolException e) {
            throw e;
        } catch (ReflectiveOperationException e) {
            if (e.getCause() instanceof Error error) throw error;
            throw new ToolException("failed to set writeMode: " + e.getMessage());
        }
    }

    /**
     * Sets a kind-specific "default form" property (BUG-07). The mdclass property name
     * depends on the owner kind: {@code Catalog}/{@code Document} → {@code DefaultObjectForm};
     * {@code Report}/{@code DataProcessor} → {@code DefaultForm}; {@code InformationRegister}
     * → {@code DefaultRecordForm}; {@code AccumulationRegister} → {@code DefaultListForm}.
     * Resolution is reflective so this class stays independent of the concrete mdclass
     * interfaces.
     */
    static void setDefaultForm(EObject target, String kind, EObject formObj) throws ToolException {
        String prop = switch (kind) {
            case "Catalog", "Document",
                 "ChartOfCharacteristicTypes", "ChartOfAccounts", "ChartOfCalculationTypes",
                 "BusinessProcess", "Task", "ExchangePlan"          -> "DefaultObjectForm";
            case "Report", "DataProcessor"                          -> "DefaultForm";
            case "InformationRegister"                              -> "DefaultRecordForm";
            case "AccumulationRegister"                             -> "DefaultListForm";
            default -> throw new ToolException(
                    "kind '" + kind + "' has no default-form property");
        };
        for (java.lang.reflect.Method m : target.getClass().getMethods()) {
            if (m.getName().equals("set" + prop) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].isInstance(formObj)) {
                try {
                    m.invoke(target, formObj);
                    return;
                } catch (ReflectiveOperationException e) {
                    if (e.getCause() instanceof Error error) throw error;
                    throw new ToolException("failed to set " + prop + ": " + e.getMessage());
                }
            }
        }
        throw new ToolException("setter set" + prop + "() not found on "
                + target.getClass().getSimpleName()
                + " for the form's runtime type "
                + formObj.getClass().getSimpleName());
    }

    private static String requireString(Object v, String prop) throws ToolException {
        if (!(v instanceof String)) {
            throw new ToolException("property '" + prop + "' expects String, got "
                    + (v == null ? "null" : v.getClass().getSimpleName()));
        }
        return (String) v;
    }

    private static boolean requireBoolean(Object v, String prop) throws ToolException {
        if (v instanceof Boolean flag) return flag;
        if (v instanceof String text) {
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
        }
        throw new ToolException("property '" + prop + "' expects true or false");
    }

    /**
     * Отсутствие метода и сбой самого сеттера разные случаи: сбой сеттера идёт наружу с настоящей причиной.
     * {@code BmDeadlockDetectedException} (это {@link Error}) обязан дойти до контекста редактирования: он откатывает и
     * повторяет задачу сам. Перехваченный, он превращался в отказ «setComment missing on class» при параллельной нагрузке.
     */
    private static void invoke(EObject obj, String method, Class<?> paramType, Object value) throws ToolException {
        java.lang.reflect.Method setter;
        try {
            setter = obj.getClass().getMethod(method, paramType);
        } catch (NoSuchMethodException e) {
            throw new ToolException(method + " is missing on " + obj.getClass().getSimpleName(), e);
        }
        try {
            setter.invoke(obj, value);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new ToolException(method + " failed on " + obj.getClass().getSimpleName() + ": " + cause, cause);
        } catch (IllegalAccessException e) {
            throw new ToolException(method + " is not accessible on " + obj.getClass().getSimpleName(), e);
        }
    }
}
