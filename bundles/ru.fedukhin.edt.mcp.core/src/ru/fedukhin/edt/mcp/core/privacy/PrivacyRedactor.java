package ru.fedukhin.edt.mcp.core.privacy;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Централизованный обезличиватель. Structure-aware для известных инструментов,
 * с fail-closed content-regex по остальным строкам.
 */
public final class PrivacyRedactor implements IPrivacyFilter {

    /** {@code Х["ФИО"]} читается как {@code Х.ФИО}. */
    private static final Pattern INDEX_LITERAL = Pattern.compile("\\[\\s*\"([^\"]*)\"\\s*\\]");
    private static final Pattern STRING_LITERAL = Pattern.compile("\"[^\"]*\"");
    private static final Pattern IDENTIFIER = Pattern.compile("(?U)[\\p{L}_][\\p{L}\\p{N}_]*");

    /** Подтверждённые нестроки, в нижнем регистре. */
    private static final Set<String> CONFIRMED_NON_STRING = Set.of("число", "number", "дата", "date", "булево",
        "boolean", "неопределено", "undefined", "null", "тип", "type");

    private final Supplier<PiiCatalog> catalogSupplier;
    private final Pseudonymizer pseudo;
    private final InfobaseFlagStore flags;
    private final AuditLog audit;

    public PrivacyRedactor(Supplier<PiiCatalog> catalogSupplier, Pseudonymizer pseudo,
                           InfobaseFlagStore flags, AuditLog audit) {
        this.catalogSupplier = catalogSupplier;
        this.pseudo = pseudo;
        this.flags = flags;
        this.audit = audit;
    }

    @Override
    public ProtectedResult newProtectedResult() {
        return new ProtectedResult(catalogSupplier, pseudo, audit);
    }

    @Override
    public Object redact(String toolName, String infobaseKey, Object result) {
        return redact(toolName, infobaseKey, result, null);
    }

    @Override
    public Object redact(String toolName, String infobaseKey, Object result, Map<String, Object> args) {
        // per-infobase флаг: если база явно объявлена без реальных ПДн — не трогаем
        if (infobaseKey != null && !flags.containsRealPersonalData(infobaseKey)) {
            return result;
        }
        PiiCatalog cat = catalogSupplier.get();
        Tally tally = new Tally();
        Object out = switch (toolName) {
            case "get_variables" -> redactVarList(result, cat, infobaseKey, tally);
            case "evaluate" -> redactEvaluate(result, cat, infobaseKey, args, tally);
            case "query_event_log" -> redactEventLog(result, cat, tally);
            case "run_tests", "run_test_method" -> redactTestRun(result, infobaseKey, tally);
            default -> deepRegex(result, tally); // get_stack, состояние отладки и прочие — только regex-сеть
        };
        if (tally.count() > 0) {
            audit.record(toolName, infobaseKey == null ? "-" : infobaseKey,
                         tally.maxSensitivity(), toolName, tally.count());
        }
        return out;
    }

    /**
     * Текст журнала и вывод 1cv8 в отказе инструмента: только regex-сеть. Это чаще всего текст
     * компилятора и авторов кода, и скрытая причина падения подтолкнула бы снять флаг всей базы.
     */
    @Override
    public String redactFreeText(String toolName, String infobaseKey, String text) {
        if (text == null || text.isEmpty()) return text;
        if (infobaseKey != null && !flags.containsRealPersonalData(infobaseKey)) return text;
        String masked = ContentPatterns.maskInline(text);
        if (!masked.equals(text)) {
            audit.record(toolName, infobaseKey == null ? "-" : infobaseKey, Sensitivity.PERSONAL, toolName, 1);
        }
        return masked;
    }

    /** Без ключа псевдонимов нет: закрыто всё, кроме базы, явно объявленной без ПДн (там маскировать нечего). */
    @Override
    public String unavailableReason(String infobaseKey) {
        if (infobaseKey != null && !flags.containsRealPersonalData(infobaseKey)) return null;
        try {
            pseudo.requireKey();
            return null;
        } catch (RuntimeException e) {
            return "Инструмент не выполнен, данные базы не выданы: нет ключа обезличивания в хранилище секретов "
                + "Eclipse (" + e.getMessage() + "). На первом запуске EDT хранилище инициализируется фоном. "
                + "Повторите вызов через минуту; если отказ повторяется, проверьте Window > Preferences > General > "
                + "Security > Secure Storage. Для тестовой базы без ПДн: set_infobase_pii_flag "
                + "containsRealPersonalData=false.";
        }
    }

    /** Что клиенту сделать, чтобы увидеть значение: флаг снимается вызовом {@code set_infobase_pii_flag}. */
    private static String hint(String infobaseKey, String what) {
        return what + ": база может содержать реальные ПДн. Если это тестовая база без ПДн, снимите флаг:"
            + " set_infobase_pii_flag infobase=" + (infobaseKey == null ? "<имя базы>" : "\"" + infobaseKey + "\"")
            + " containsRealPersonalData=false";
    }

    // ---- get_variables: List<{name,type,value}> ----
    @SuppressWarnings("unchecked")
    private Object redactVarList(Object result, PiiCatalog cat, String infobaseKey, Tally c) {
        if (!(result instanceof List<?> list)) return deepRegex(result, c);
        for (Object o : list) {
            if (o instanceof Map) redactValueField((Map<String, Object>) o, cat, infobaseKey, null, c);
        }
        return result;
    }

    // ---- evaluate: {ok,value,type} ----
    @SuppressWarnings("unchecked")
    private Object redactEvaluate(Object result, PiiCatalog cat, String infobaseKey, Map<String, Object> args, Tally c) {
        if (!(result instanceof Map<?, ?> m)) return deepRegex(result, c);
        if (Boolean.TRUE.equals(m.get("ok"))) {
            String expression = args != null && args.get("expression") instanceof String e ? e : null;
            redactValueField((Map<String, Object>) m, cat, infobaseKey, expression, c);
        } else {
            maskStringField((Map<String, Object>) m, "error", c); // fail-closed: regex по сообщению ошибки
        }
        return result;
    }

    // ---- run_tests, run_test_method: {passed,failed,tests:[{name,status,message}],warning,foreignSessionErrors} ----
    /**
     * Сообщения тестов — текст авторов тестов и компилятора, он нужен для диагностики и идёт через
     * regex-сеть. Ошибки чужих сеансов могут нести значения, а подробно нужны редко: скрываются,
     * пока база не объявлена без ПДн.
     */
    @SuppressWarnings("unchecked")
    private Object redactTestRun(Object result, String infobaseKey, Tally c) {
        if (!(result instanceof Map<?, ?> map)) return deepRegex(result, c);
        Map<String, Object> m = (Map<String, Object>) map;
        boolean hidden = m.get("foreignSessionErrors") instanceof String s && !s.isEmpty();
        if (hidden) {
            m.put("foreignSessionErrors", pseudo.token(Sensitivity.PERSONAL, (String) m.get("foreignSessionErrors")));
            c.hit(Sensitivity.PERSONAL);
        }
        Map<Object, Object> out = (Map<Object, Object>) deepRegex(result, c);
        if (hidden) out.put("maskedBecause", hint(infobaseKey, "текст ошибок других сеансов скрыт"));
        return out;
    }

    /**
     * Счётчик фактов обезличивания вместе с самой строгой встреченной категорией.
     *
     * <p>Раньше в журнал всегда писалось {@code PERSONAL}, из-за чего запись о сокрытии
     * спец-категории или биометрии выглядела как обычная псевдонимизация ФИО — журнал
     * обезличивания врал о том, что именно скрывалось.
     */
    private static final class Tally {
        private int count;
        private Sensitivity max = Sensitivity.NONE;

        /** @param s категория; {@code NONE} — сработала только content-regex-сеть */
        void hit(Sensitivity s) {
            count++;
            // ordinal растёт от NONE к SPECIAL — см. javadoc Sensitivity.
            if (s.ordinal() > max.ordinal()) max = s;
        }

        int count() { return count; }

        /** Самая строгая категория; если сработал только regex — считаем ПДн (fail-closed). */
        Sensitivity maxSensitivity() {
            return max == Sensitivity.NONE ? Sensitivity.PERSONAL : max;
        }
    }

    /**
     * Обезличивает поле "value" по соседнему "type"/"name" и выражению {@code evaluate}. Значение,
     * которое ни один слой не классифицировал, скрывается как ПДн (fail-closed): значение из
     * {@code Стр = Сотрудник.ФИО} ни по имени, ни по regex не опознать. Открытыми остаются только
     * подтверждённые нестроки и ссылки, опознанные слоем 1.
     */
    private void redactValueField(Map<String, Object> m, PiiCatalog cat, String infobaseKey, String expression, Tally c) {
        Object valObj = m.get("value");
        if (!(valObj instanceof String value) || value.isEmpty()) return;
        String type = m.get("type") instanceof String t ? t : null;
        String name = m.get("name") instanceof String n ? n : null;

        boolean text = mayBeFreeText(type);
        Sensitivity s = classify(type, name, cat);
        if (!s.isSensitive()) s = classifyExpression(expression, text);
        if (s.isSensitive()) {
            m.put("value", pseudo.token(s, value));
            c.hit(s);
            m.put("maskedBecause", hint(infobaseKey, "значение отнесено к ПДн по типу или имени"));
        } else if (text) {
            m.put("value", pseudo.token(Sensitivity.PERSONAL, value));
            c.hit(Sensitivity.PERSONAL);
            m.put("maskedBecause", hint(infobaseKey, "значение не классифицировано"));
        } else {
            String masked = ContentPatterns.maskInline(value);
            if (!masked.equals(value)) { m.put("value", masked); c.hit(Sensitivity.NONE); }
        }
    }

    /**
     * Запрет по умолчанию: имя типа присылает сервер отладки, полный список имён не подтверждён,
     * поэтому незнакомое имя считается свободным текстом. Тип, опознанный как объект метаданных,
     * остаётся на слое 1.
     */
    static boolean mayBeFreeText(String type) {
        if (type == null) return true;
        String name = type.strip().toLowerCase(Locale.ROOT);
        return !CONFIRMED_NON_STRING.contains(name) && BslTypeNames.objectFullName(type.strip()).isEmpty();
    }

    /**
     * Класс по выражению: последний идентификатор идёт как имя ({@code Сотрудник.ФИО} → {@code ФИО}).
     * Строка берёт самый строгий класс из всех идентификаторов: {@code Сотрудник.Диагноз.Наименование}
     * обязан скрыться целиком. Нестрока — только последний: {@code МассивТелефонов.Количество()} это число.
     */
    static Sensitivity classifyExpression(String expression, boolean text) {
        if (expression == null) return Sensitivity.NONE;
        String code = INDEX_LITERAL.matcher(expression).replaceAll(".$1");
        Matcher id = IDENTIFIER.matcher(STRING_LITERAL.matcher(code).replaceAll(" "));
        Sensitivity last = Sensitivity.NONE;
        Sensitivity strictest = Sensitivity.NONE;
        while (id.find()) {
            last = AttributeNameDictionary.classify(id.group());
            if (last.ordinal() > strictest.ordinal()) strictest = last;
        }
        return text ? strictest : last;
    }

    private Sensitivity classify(String type, String name, PiiCatalog cat) {
        // слой 1: каталог по объекту ссылочного типа
        if (type != null) {
            var full = BslTypeNames.objectFullName(type);
            if (full.isPresent()) {
                Sensitivity s = cat.forObject(full.get());
                if (s.isSensitive()) return s;
            }
        }
        // слой 2: словарь имён
        return AttributeNameDictionary.classify(name);
    }

    // ---- query_event_log: {..., events:[{user,comment,metadata,dataPresentation,data:{type,value}, ...}]} ----
    @SuppressWarnings("unchecked")
    private Object redactEventLog(Object result, PiiCatalog cat, Tally c) {
        if (!(result instanceof Map<?, ?> map)) return deepRegex(result, c);
        Object events = ((Map<String, Object>) map).get("events");
        if (events instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> ev = (Map<String, Object>) o;
                // user — всегда физлицо
                if (ev.get("user") instanceof String u && !u.isEmpty()) {
                    ev.put("user", pseudo.token(Sensitivity.PERSONAL, u)); c.hit(Sensitivity.PERSONAL);
                }
                // dataPresentation / data.value — по объекту metadata
                Sensitivity meta = ev.get("metadata") instanceof String md
                        ? cat.forObject(md) : Sensitivity.NONE;
                if (meta.isSensitive()) {
                    if (ev.get("dataPresentation") instanceof String dp && !dp.isEmpty()) {
                        ev.put("dataPresentation", pseudo.token(meta, dp)); c.hit(meta);
                    }
                    if (ev.get("data") instanceof Map dm && dm.get("value") instanceof String dv) {
                        dm.put("value", pseudo.token(meta, dv)); c.hit(meta);
                    }
                }
                // comment / computer / event / server и прочие строки — regex-сеть
                maskStringField(ev, "comment", c);
                maskStringField(ev, "computer", c);
                maskStringField(ev, "event", c);
                maskStringField(ev, "server", c);
                if (!meta.isSensitive()) {
                    maskStringField(ev, "dataPresentation", c);
                    // объекта нет в каталоге, но в data.value лежат представления ссылок,
                    // ФИО и телефоны из ЖР — fail-closed прогоняем regex-сеть
                    if (ev.get("data") instanceof Map<?, ?> dm) {
                        maskStringField((Map<String, Object>) dm, "value", c);
                    }
                }
            }
        }
        Map<String, Object> response = new java.util.LinkedHashMap<>((Map<String, Object>) map);
        response.put("maskedCount", c.count());
        return response;
    }

    private void maskStringField(Map<String, Object> m, String key, Tally c) {
        if (m.get(key) instanceof String s && !s.isEmpty()) {
            String masked = ContentPatterns.maskInline(s);
            if (!masked.equals(s)) { m.put(key, masked); c.hit(Sensitivity.NONE); }
        }
    }

    // ---- fail-closed рекурсивная regex-сеть для любых форм ----
    @SuppressWarnings("unchecked")
    private Object deepRegex(Object node, Tally c) {
        if (node instanceof String s) {
            String masked = ContentPatterns.maskInline(s);
            if (!masked.equals(s)) c.hit(Sensitivity.NONE);
            return masked;
        }
        if (node instanceof List<?> list) {
            List<Object> copy = new java.util.ArrayList<>(list.size());
            for (Object o : list) copy.add(deepRegex(o, c));
            return copy;
        }
        if (node instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) copy.put(e.getKey(), deepRegex(e.getValue(), c));
            return copy;
        }
        return node;
    }
}
