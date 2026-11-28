package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Явные переопределения поверх штатного контекста общего модуля. */
public record CommonModuleOptions(Map<String, Boolean> context, ReturnValuesReuse reuse) {
    private static final List<String> FLAGS = List.of("server", "clientManagedApplication",
            "clientOrdinaryApplication", "externalConnection", "serverCall");
    public static final CommonModuleOptions EMPTY = new CommonModuleOptions(Map.of(), null);

    public static Map<String, Object> contextSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        FLAGS.forEach(name -> properties.put(name, Map.of("type", "boolean")));
        return Map.of("type", "object", "properties", properties, "additionalProperties", false);
    }

    public static CommonModuleOptions parse(String kind, Map<String, Object> args) throws ToolException {
        if (!"CommonModule".equals(kind)) throw new ToolException("context и returnValuesReuse допустимы только для CommonModule");
        Map<String, Boolean> flags = new LinkedHashMap<>();
        if (args.containsKey("context")) {
            if (!(args.get("context") instanceof Map<?, ?> values)) throw new ToolException("context должен быть объектом");
            for (var entry : values.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !FLAGS.contains(key)
                        || !(entry.getValue() instanceof Boolean value)) {
                    throw new ToolException("context: ожидается логическое значение одного из флагов " + FLAGS);
                }
                flags.put(key, value);
            }
        }
        ReturnValuesReuse reuse = null;
        if (args.containsKey("returnValuesReuse")) {
            if (!(args.get("returnValuesReuse") instanceof String value) || (reuse = ReturnValuesReuse.get(value)) == null) {
                throw new ToolException("returnValuesReuse: " + ReturnValuesReuse.VALUES);
            }
        }
        return new CommonModuleOptions(Map.copyOf(flags), reuse);
    }

    void apply(CommonModule module) throws ToolException {
        context.forEach((name, value) -> module.eSet(module.eClass().getEStructuralFeature(name), value));
        if (!module.isServer() && !module.isClientManagedApplication()
                && !module.isClientOrdinaryApplication() && !module.isExternalConnection()) {
            throw new ToolException("CommonModule: нужен хотя бы один контекст исполнения (сервер, клиент или внешнее соединение)");
        }
        if (reuse != null) module.setReturnValuesReuse(reuse);
    }
}
