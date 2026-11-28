package ru.fedukhin.edt.mcp.tools.md.internal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Преобразование между значениями JSON и скалярными атрибутами метамодели. */
public final class MdScalarProperty {
    private static final Set<String> RESERVED = Set.of("name", "uuid", "objectBelonging", "extendedConfigurationObject", "password");
    private MdScalarProperty() { }

    static Object convert(EObject object, EStructuralFeature feature, String name, Object value) throws ToolException {
        if (!(feature instanceof EAttribute attribute) || !supported(attribute) || RESERVED.contains(name)
                || !attribute.isChangeable() || attribute.isDerived() || attribute.isTransient() || attribute.isID()) {
            throw new ToolException("Свойство '" + name + "' недоступно для записи скалярного значения");
        }
        if ("ScheduledJob".equals(object.eClass().getName()) && "methodName".equals(name)) {
            String[] parts = value instanceof String s ? s.split("\\.", -1) : new String[0];
            if (parts.length != 3 || !"CommonModule".equals(parts[0])
                    || !MdNames.isValid(parts[1]) || !MdNames.isValid(parts[2])) {
                throw new ToolException("methodName: ожидается CommonModule.Модуль.Метод");
            }
        }
        if (!attribute.isMany()) return convertOne(attribute, value);
        if (!(value instanceof List<?> list) || list.size() < attribute.getLowerBound()
                || (attribute.getUpperBound() >= 0 && list.size() > attribute.getUpperBound())) {
            throw new ToolException(name + ": требуется список допустимой длины");
        }
        List<Object> converted = new ArrayList<>(list.size());
        for (Object item : list) converted.add(convertOne(attribute, item));
        if (attribute.isUnique() && new HashSet<>(converted).size() != converted.size()) {
            throw new ToolException(name + ": повторяющиеся значения");
        }
        return converted;
    }

    static boolean localized(EStructuralFeature feature) {
        return feature instanceof org.eclipse.emf.ecore.EReference ref && ref.isContainment() && ref.isMany()
                && ref.isChangeable() && !ref.isDerived() && !ref.isTransient()
                && "LocalStringMapEntry".equals(ref.getEReferenceType().getName());
    }

    private static boolean supported(EAttribute attribute) {
        EDataType type = attribute.getEAttributeType();
        Class<?> c = type.getInstanceClass();
        return type instanceof EEnum || c == String.class || c == boolean.class || c == Boolean.class
                || c == int.class || c == Integer.class || c == long.class || c == Long.class;
    }

    private static Object convertOne(EAttribute attribute, Object value) throws ToolException {
        EDataType type = attribute.getEAttributeType();
        Class<?> c = type.getInstanceClass();
        if (type instanceof EEnum enumeration && value instanceof String literal) {
            var entry = enumeration.getEEnumLiteralByLiteral(literal);
            if (entry != null) return entry.getInstance();
        } else if (c == String.class && value instanceof String) {
            return value;
        } else if (c == boolean.class || c == Boolean.class) {
            if (value instanceof Boolean) return value;
            if ("true".equals(value) || "false".equals(value)) return Boolean.valueOf((String) value);
        } else if (value instanceof Number number && (c == int.class || c == Integer.class || c == long.class || c == Long.class)) {
            try {
                BigDecimal n = new BigDecimal(number.toString());
                if (c == long.class || c == Long.class) return n.longValueExact();
                return n.intValueExact();
            } catch (ArithmeticException | NumberFormatException e) {
                throw new ToolException(attribute.getName() + ": ожидается целое число в диапазоне " + type.getName());
            }
        }
        throw new ToolException(attribute.getName() + ": значение не соответствует " + type.getName());
    }

    public static Map<String, Object> read(EObject obj) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (obj.eClass() == null) return out;
        for (var attr : obj.eClass().getEAllAttributes()) {
            if (!supported(attr) || attr.isTransient() || attr.isDerived() || RESERVED.contains(attr.getName())) continue;
            Object v = obj.eGet(attr);
            if (v instanceof List<?> list) v = list.stream().map(MdScalarProperty::toJson).toList();
            if (v != null) out.put(attr.getName(), toJson(v));
        }
        for (var ref : obj.eClass().getEAllReferences()) {
            if (localized(ref) && obj.eIsSet(ref) && obj.eGet(ref) instanceof org.eclipse.emf.common.util.EMap<?, ?> map) {
                out.put(ref.getName(), new LinkedHashMap<>(map.map()));
            }
        }
        return out;
    }

    private static Object toJson(Object value) {
        return value instanceof Enumerator e ? e.getLiteral() : value;
    }
}
