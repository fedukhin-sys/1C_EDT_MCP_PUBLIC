/*
 * Идея и расстояние редактирования для подсказки близкого имени взяты из класса
 * io.github.keyfire.edtbridge.core.ArgumentNames проекта edt-bridge
 * (Copyright 2026 edt-bridge contributors), лицензия Apache License 2.0:
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Изменения: тексты отказа на русском, проверка по схеме inputSchema (Map), приведение типов
 * по схеме и экранирование чужого ввода в тексте отказа. См. запись в файле NOTICE.
 */
package ru.fedukhin.edt.mcp.core.internal.protocol;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Страж аргументов вызова инструмента: источник истины — {@code inputSchema} самого инструмента.
 *
 * <p>Имя, которого нет в {@code properties}, раньше молча отбрасывалось, и клиент читал ответ
 * как выполненное: {@code validat=true} вместо {@code validate} давало «успех» без проверки.
 * Теперь вызов отклоняется до {@code tool.call} с подсказкой близкого имени.
 *
 * <p>Типы приводятся по схеме в копии аргументов: {@code "false"} для boolean становится
 * {@code false}, {@code "5"} для integer — {@code 5}; дробь для integer ({@code 5.5}) и
 * нераспознанная строка отклоняются, а не режутся молча. Пустая строка — переданное значение,
 * а не «аргумент не передан».
 *
 * <p>Схема без {@code properties} или с {@code additionalProperties:true} не проверяется.
 * Составные корни ({@code oneOf}/{@code anyOf}) проверяются по {@code properties} корня.
 */
public final class ArgumentGuard {

    /** Ниже этой длины имени прощается одна правка, иначе две. */
    private static final int SHORT_NAME = 5;
    /** Предел длины чужого ввода в тексте отказа. */
    private static final int ECHO_LIMIT = 64;

    private ArgumentGuard() { }

    /** Проверяет имена аргументов по схеме; бросает {@link ToolException} на неизвестное. */
    public static void check(Map<String, Object> schema, Map<String, Object> args) throws ToolException {
        check(schema, args, null);
    }

    /**
     * То же, но с подсказкой инструмента для известных неверных имён: {@code hint} получает
     * неизвестное имя и возвращает фиксированный текст (рабочий путь) либо {@code null}.
     */
    public static void check(Map<String, Object> schema, Map<String, Object> args,
                             Function<String, String> hint) throws ToolException {
        Map<String, Object> props = checkedProperties(schema);
        if (props == null || args == null) return;
        List<String> unknown = new ArrayList<>();
        for (String name : args.keySet()) {
            if (!props.containsKey(name)) unknown.add(name);
        }
        if (unknown.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        sb.append(unknown.size() == 1 ? "неизвестный аргумент " : "неизвестные аргументы ");
        for (int i = 0; i < unknown.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('\'').append(echo(unknown.get(i))).append('\'');
            String near = nearest(unknown.get(i), props.keySet());
            if (near != null) sb.append(", возможно '").append(near).append('\'');
        }
        sb.append("; допустимые: ").append(listing(props.keySet()));
        if (hint != null) {
            for (String name : unknown) {
                String text = hint.apply(name);
                if (text != null && !text.isEmpty()) sb.append(". ").append(text);
            }
        }
        sb.append(". Ничего не выполнено: неизвестный аргумент раньше отбрасывался молча.");
        throw new ToolException(sb.toString());
    }

    /**
     * Проверяет имена и возвращает копию аргументов с приведёнными по схеме типами.
     * Исходная карта не меняется.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> prepare(Map<String, Object> schema, Map<String, Object> args)
            throws ToolException {
        return prepare(schema, args, null);
    }

    /** То же, с подсказками инструмента к неизвестным именам. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> prepare(Map<String, Object> schema, Map<String, Object> args,
                                              Function<String, String> hint) throws ToolException {
        if (args == null) return Collections.emptyMap();
        check(schema, args, hint);
        Map<String, Object> props = checkedProperties(schema);
        if (props == null) return args;
        Map<String, Object> copy = new LinkedHashMap<>(args);
        for (Map.Entry<String, Object> e : copy.entrySet()) {
            Object value = e.getValue();
            if (value == null) continue;
            Object def = props.get(e.getKey());
            if (!(def instanceof Map)) continue;
            Object type = ((Map<String, Object>) def).get("type");
            if (!(type instanceof String)) continue;
            e.setValue(coerce(e.getKey(), (String) type, value));
        }
        return copy;
    }

    /** {@code properties} схемы, если её нужно проверять, иначе {@code null}. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> checkedProperties(Map<String, Object> schema) {
        if (schema == null) return null;
        if (Boolean.TRUE.equals(schema.get("additionalProperties"))) return null;
        Object props = schema.get("properties");
        if (!(props instanceof Map)) return null;
        return (Map<String, Object>) props;
    }

    private static Object coerce(String name, String type, Object value) throws ToolException {
        switch (type) {
            case "boolean": return toBoolean(name, value);
            case "integer": return toInteger(name, value);
            case "number": return toNumber(name, value);
            case "string":
                return (value instanceof Number || value instanceof Boolean) ? String.valueOf(value) : value;
            default: return value;
        }
    }

    private static Object toBoolean(String name, Object value) throws ToolException {
        if (value instanceof Boolean) return value;
        if (value instanceof String) {
            String s = ((String) value).trim().toLowerCase(Locale.ROOT);
            if (s.equals("true")) return Boolean.TRUE;
            if (s.equals("false")) return Boolean.FALSE;
        }
        throw mismatch(name, "boolean (true или false)", value);
    }

    private static Object toInteger(String name, Object value) throws ToolException {
        if (value instanceof Integer || value instanceof Long) return value;
        if (value instanceof Short || value instanceof Byte) return ((Number) value).intValue();
        BigDecimal dec = null;
        if (value instanceof BigInteger) {
            dec = new BigDecimal((BigInteger) value);
        } else if (value instanceof BigDecimal) {
            dec = (BigDecimal) value;
        } else if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d)) dec = BigDecimal.valueOf(d);
        } else if (value instanceof String) {
            try {
                dec = new BigDecimal(((String) value).trim());
            } catch (NumberFormatException ignored) {
                dec = null;
            }
        }
        if (dec != null) {
            try {
                long l = dec.longValueExact();
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) return Integer.valueOf((int) l);
                return Long.valueOf(l);
            } catch (ArithmeticException notWhole) {
                // дробь или вне диапазона long: отказ ниже
            }
        }
        throw mismatch(name, "целое число (integer)", value);
    }

    private static Object toNumber(String name, Object value) throws ToolException {
        if (value instanceof Number) return value;
        if (value instanceof String) {
            try {
                double d = Double.parseDouble(((String) value).trim());
                if (!Double.isNaN(d) && !Double.isInfinite(d)) return d;
            } catch (NumberFormatException ignored) {
                // отказ ниже
            }
        }
        throw mismatch(name, "число (number)", value);
    }

    private static ToolException mismatch(String name, String expected, Object value) {
        String got = value instanceof String ? "строка '" + echo((String) value) + "'"
            : value instanceof Boolean ? "логическое значение"
            : value instanceof Number ? "число " + echo(String.valueOf(value))
            : "значение другого типа";
        return new ToolException("аргумент '" + echo(name) + "' должен быть " + expected + ", получено: " + got
            + ". Ничего не выполнено.");
    }

    /** Чужой ввод в тексте отказа: без управляющих символов, с пределом длины. */
    static String echo(String raw) {
        if (raw == null) return "null";
        StringBuilder sb = new StringBuilder();
        int n = Math.min(raw.length(), ECHO_LIMIT);
        for (int i = 0; i < n; i++) {
            char c = raw.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? '?' : c);
        }
        if (raw.length() > ECHO_LIMIT) sb.append("...");
        return sb.toString();
    }

    private static String listing(Collection<String> names) {
        if (names.isEmpty()) return "(нет)";
        List<String> sorted = new ArrayList<>(names);
        sorted.sort(String::compareTo);
        return String.join(", ", sorted);
    }

    /** Ближайшее объявленное имя или {@code null}. */
    static String nearest(String name, Collection<String> declared) {
        String wanted = normalized(name);
        for (String c : declared) {
            if (normalized(c).equals(wanted)) return c;
        }
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        int forgiven = 0;
        for (String c : declared) {
            String plain = normalized(c);
            int d = distance(wanted, plain);
            if (d < bestDistance) {
                bestDistance = d;
                best = c;
                forgiven = Math.min(wanted.length(), plain.length()) < SHORT_NAME ? 1 : 2;
            }
        }
        return bestDistance <= forgiven ? best : null;
    }

    /** Регистр и знаки между словами смысла не несут. */
    private static String normalized(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isLetterOrDigit(c)) sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /** Расстояние Левенштейна. */
    private static int distance(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) previous[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int sub = previous[j - 1] + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(sub, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }
}
