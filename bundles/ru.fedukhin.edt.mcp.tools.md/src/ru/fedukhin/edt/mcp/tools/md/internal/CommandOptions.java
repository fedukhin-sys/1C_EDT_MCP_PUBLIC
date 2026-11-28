package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.CommandGroupCategory;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.mcore.CommandParameterUseMode;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.resource.MdTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import java.util.List;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Свойства общей команды. Ссылки разрешаются до добавления команды в конфигурацию. */
public record CommandOptions(String group, String parameterType, ParsedType parsed, CommandParameterUseMode mode) {
    private static final java.util.Set<String> REFERENCE_KINDS = java.util.Set.of("Catalog", "Document", "Enum",
            "ChartOfAccounts", "ChartOfCalculationTypes", "ChartOfCharacteristicTypes", "ExchangePlan", "Task", "BusinessProcess");

    public static CommandOptions parse(String kind, String group, String parameterType, String useMode) throws ToolException {
        if (group == null && parameterType == null && useMode == null) return null;
        if (!"CommonCommand".equals(kind)) throw new ToolException("Параметры команды допустимы только для CommonCommand");
        var mode = useMode == null ? null : CommandParameterUseMode.get(useMode);
        if (useMode != null && mode == null) throw new ToolException("parameterUseMode: ожидается Single или Multiple");
        var parsed = parameterType == null ? null : new TypeStringParser().parseOne(parameterType);
        if (parsed != null && parsed.kind() == ParsedType.Kind.REF
                && !REFERENCE_KINDS.contains(parsed.refKind())) throw new ToolException("У вида нет ссылочного типа: " + parameterType);
        return new CommandOptions(group, parameterType, parsed, mode);
    }

    void apply(CommonCommand command, IBmTransaction txn, IV8Project project) throws ToolException {
        if (group != null || parsed != null) {
            CommandGroup selected = group(group == null ? "FormCommandBarImportant" : group, txn, project);
            var category = selected instanceof StandardCommandGroup standard ? standard.getCategory()
                    : ((com._1c.g5.v8.dt.metadata.mdclass.CommandGroup) selected).getCategory();
            if (parsed != null && category != CommandGroupCategory.FORM_COMMAND_BAR
                    && category != CommandGroupCategory.FORM_NAVIGATION_PANEL) {
                throw new ToolException("Для команды с параметром нужна группа формы, например FormCommandBarImportant");
            }
            command.setGroup(selected);
        }
        if (mode != null) command.setParameterUseMode(mode);
        if (parsed != null) {
            var description = AttributeFactory.buildTypeDescription(List.of(parsed));
            TypeItem item;
            if (parsed.kind() == ParsedType.Kind.REF) {
                var target = txn.getTopObjectByFqn(parsed.refKind() + "." + parsed.refName());
                item = target instanceof com._1c.g5.v8.dt.metadata.mdclass.Enum enumeration
                        ? MdTypeUtil.newRefTypeDescription(enumeration).getTypes().get(0)
                        : target instanceof MdObject md ? MdTypeUtil.getRefType(md) : null;
            } else {
                String name = parameterType.split("\\(", 2)[0];
                var value = platformObject(name, McorePackage.Literals.TYPE_ITEM, project);
                item = value instanceof TypeItem type ? type : null;
            }
            if (item == null) throw new ToolException("Не найден тип параметра команды: " + parameterType);
            description.getTypes().add(item);
            command.setCommandParameterType(description);
        }
    }

    static CommandGroup group(String name, IBmTransaction txn, IV8Project project) throws ToolException {
        EObject value = name.startsWith("CommandGroup.") ? txn.getTopObjectByFqn(name)
                : platformObject(name, McorePackage.Literals.COMMAND_GROUP, project);
        if (value instanceof CommandGroup group) return group;
        throw new ToolException("Не найдена группа команд: " + name);
    }

    private static EObject platformObject(String name, EClass type, IV8Project project) throws ToolException {
        if (project == null) throw new ToolException("Недоступна версия проекта для разрешения " + name);
        var provider = IEObjectProvider.Registry.INSTANCE.get(type, project.getVersion());
        var description = provider == null ? null : provider.getEObjectDescription(name);
        if (description == null) return null;
        var object = description.getEObjectOrProxy();
        if (!object.eIsProxy()) return object;
        var model = project.getAdapter(IBmModel.class);
        if (model == null) throw new ToolException("Недоступна модель проекта для разрешения " + name);
        var resolved = EcoreUtil.resolve(object, model.getEngine().getResourceSet());
        return resolved.eIsProxy() ? null : resolved;
    }
}
