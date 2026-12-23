package ru.fedukhin.edt.mcp.core.privacy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;

/**
 * Обезличивание одного ответа по общей настройке. Обходим копию JSON, в том числе
 * неизменяемые коллекции, вложенные результаты заданий и предупреждения EDT.
 * Аргументы, исходники и объекты, которые инструмент оставляет у себя, не меняются.
 */
public final class ProtectedResult {
    // У ID и контрольных сумм цифровые фрагменты могут выглядеть как ИНН. Одного имени поля
    // недостаточно для исключения из проверки: в нём тоже могут оказаться ФИО или email.
    private static final Set<String> TECHNICAL = Set.of(
        "id", "uuid", "previewToken", "hash", "sha256", "diskSha256", "signature", "version", "serverVersion",
        "runtimeInstallation", "metadataUuid", "type", "metadata", "tool", "status");
    private static final Pattern TECHNICAL_TOKEN = Pattern.compile("[A-Za-z0-9_.+/=-]++");
    private static final Pattern METADATA_PATH = Pattern.compile(
        "(?U)[\\p{L}_]\\w*+(?:\\.[\\p{L}_]\\w*+)++");
    private static final Pattern FILE_PATH = Pattern.compile("(?:[A-Za-z]:)?[\\w.()-]*+[\\\\/][\\w.()~/\\\\-]++",
        Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern ORGANIZATION = Pattern.compile(
        "организаци|юр(?:идическ(?:ое|ие))?лиц|organization|organisation|company|legalentity");
    private static final Pattern PARTY = Pattern.compile(
        "контрагент|партнер|поставщик|покупател|заказчик|грузо(?:тправител|получател)|плательщик"
        + "|counterparty|supplier|customer|businesspartner");
    private static final Pattern PERSON = Pattern.compile(
        "физ(?:ическ(?:ое|ие))?лиц|сотрудник|работник|контактн(?:ое|ые)лиц"
        + "|пользовател|представител|получател|водител|клиент|individual|employee|fullname|firstname"
        + "|lastname|surname|patronymic|birthdate|dateofbirth|passport|phonenumber|accountnumber");
    private static final Set<String> AMOUNTS = Set.of(
        "amount", "total", "totalamount", "quantity", "count", "price", "sum", "сумма", "суммадокумента",
        "суммаоперации", "суммандс", "количество", "количествострок", "цена", "итого", "всего", "остаток");
    private static final Set<String> DATES = Set.of(
        "date", "documentdate", "period", "дата", "датадокумента", "датаоперации", "период");
    // Счётчик сущностей не идентифицирует отдельную запись. Учитываем только целые значения.
    private static final Pattern ENTITY_COUNT = Pattern.compile(
        "(?:количество|число)(?:контрагентов|организаций|партнеров|клиентов|сотрудников|пользователей"
        + "|физлиц|физическихлиц|юридическихлиц|покупателей|поставщиков)"
        + "|(?:customer|supplier|counterparty|organization|partner|person|user|employee|company|client)count");
    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d++(?:[ \\u00a0\\u202f]\\d{3})*+(?:[.,]\\d++)?");
    private static final Pattern DATE = Pattern.compile(
        "(?:\\d{4}-\\d{2}-\\d{2}|\\d{2}\\.\\d{2}\\.\\d{4})(?:[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d++)?Z?)?|\\d{14}");

    private final Supplier<PiiCatalog> catalogSupplier;
    private final AuditLog audit;
    private Pseudonymizer pseudo;
    private PiiCatalog catalog;
    private int count;
    private boolean sourceRedacted;
    private Sensitivity highest = Sensitivity.NONE;

    /** Если хранилище недоступно, вместо псевдонимов остаются маски без значений. */
    public ProtectedResult() {
        this(() -> PiiCatalog.builder().build(), null, null);
    }

    ProtectedResult(Supplier<PiiCatalog> catalogSupplier, Pseudonymizer pseudo, AuditLog audit) {
        this.catalogSupplier = catalogSupplier;
        this.pseudo = pseudo;
        this.audit = audit;
    }

    public JsonNode redact(IMcpTool tool, Map<String, Object> args, JsonNode copy) {
        String name = tool.name();
        String expression = "evaluate".equals(name) && args.get("expression") instanceof String s ? s : null;
        JsonNode result = visit(copy, name, "", expression, Sensitivity.NONE);
        if (sourceRedacted && result instanceof ObjectNode page) {
            page.put("sourceRedacted", true);
            String notice = "В копии исходного текста скрыты данные. Не переносите маски в исходники.";
            if (!page.hasNonNull("warning")) page.put("warning", notice);
            else if (page.path("warning").isTextual()) page.put("warning", page.path("warning").asText() + " | " + notice);
        }
        if (count > 0 && audit != null) {
            // Для общей политики источник не участвует в принятии решения.
            String key = tool.returnsInfobaseData() ? tool.privacyInfobaseKey(args) : null;
            audit.record(name, key == null ? "-" : key, highest, name, count);
        }
        return result;
    }

    private JsonNode visit(JsonNode node, String tool, String key, String expression, Sensitivity field) {
        if (node == null || node.isNull()) return node;
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                array.set(i, visit(array.get(i), tool, key, expression, field));
            }
        } else if (node instanceof ObjectNode object) {
            int before = count;
            visitFields(object, tool, key, expression, field);
            // Счётчик вложенной страницы не должен включать маски самого задания.
            if ("query_event_log".equals(tool) && (key.isEmpty() || object.path("events").isArray())
                    || "get_job_status".equals(tool) && object.has("maskedCount") && object.path("events").isArray()) {
                object.put("maskedCount", count - before);
            }
        } else if (field.isSensitive() && !node.isBoolean()) {
            return token(field, node);
        } else if (node.isTextual() && !isTechnical(tool, key, node.textValue())) {
            String original = node.textValue();
            boolean source = SourceText.applies(tool, key);
            String masked = source ? SourceText.mask(original) : PersonalText.mask(original);
            return maskedText(node, masked, source);
        }
        return node;
    }

    /** Одна изменённая строка считается один раз, даже если сработали несколько правил. */
    private JsonNode maskedText(JsonNode node, String masked, boolean source) {
        if (node.textValue().equals(masked)) return node;
        if (source) sourceRedacted = true;
        hit(Sensitivity.PERSONAL);
        return TextNode.valueOf(masked);
    }

    private static boolean isTechnical(String tool, String key, String text) {
        if (TECHNICAL.contains(key) || key.endsWith("Id")) return TECHNICAL_TOKEN.matcher(text).matches();
        return ("path".equals(key) || key.endsWith("Path") || key.endsWith("Dir") || "location".equals(key)
            || "files".equals(key) || "search_code".equals(tool) && "matches".equals(key))
            && FILE_PATH.matcher(text).matches();
    }

    private void visitFields(ObjectNode object, String tool, String key, String expression, Sensitivity field) {
        if ("check_list_markers".equals(tool)) {
            protectMarkerNames(object, "objectsNotFound");
            protectMarkerNames(object, "objectsUnsupported");
        }
        // Задание может быть завершено ещё до включения защиты. Учитываем инструмент-источник.
        String origin = "get_job_status".equals(tool) && object.has("jobId") ? object.path("tool").asText(tool) : tool;
        Sensitivity value = valueSensitivity(object, tool, expression);
        boolean event = object.has("dataPresentation") || object.has("data") &&
            ("events".equals(key) || "query_event_log".equals(tool) || object.has("event") || object.has("metadata"));
        // Поля data и dataPresentation необязательны. В старом задании может не быть имени инструмента.
        boolean journalRow = "events".equals(key) && ("query_event_log".equals(tool)
            || "get_job_status".equals(tool) && (event || object.has("event") && object.has("date")));
        Sensitivity metadata = event ? objectType(object.path("metadata").asText("")) : Sensitivity.NONE;
        boolean catalogEntries = "get_pii_catalog".equals(tool) && ("objects".equals(key) || "attributes".equals(key));
        for (var entry : object.properties()) {
            String k = entry.getKey();
            JsonNode child = entry.getValue();
            if (catalogEntries && isCategory(child)) continue;
            if (journalRow && "comment".equals(k) && child.isTextual() && !field.isSensitive()) {
                String masked = PersonalText.mask(EventCommentText.mask(child.textValue()));
                object.set(k, maskedText(child, masked, false));
                continue;
            }
            if (event && "data".equals(k)) {
                object.set(k, visitEventData(child, metadata));
                continue;
            }
            if ("dataPresentation".equals(k)) {
                object.set(k, visitEventScalar(child, metadata, object.path("data").path("type").asText("")));
                continue;
            }
            if (isIndicator(k, child, field)) continue;

            Sensitivity kind = identity(k);
            if (field.ordinal() > kind.ordinal()) kind = field;
            if ("value".equals(k)) {
                if (value.ordinal() > kind.ordinal()) kind = value;
                if (!kind.isSensitive() && isDebugAmount(object, expression, child)) continue;
            }
            String source = "result".equals(k) ? origin : tool;
            object.set(k, visit(child, source, k, expression, kind));
        }
    }

    /**
     * В списках отсутствующих объектов допустимы только пути метаданных. MarkerReader дублирует
     * весь список в предупреждении через String.join. Заменяем его целиком, поскольку сами
     * значения тоже могут содержать запятые, точки, кавычки и другие произвольные символы.
     */
    private void protectMarkerNames(ObjectNode object, String key) {
        if (!(object.get(key) instanceof ArrayNode names) || names.isEmpty()) return;
        var original = new StringJoiner(", ");
        var protectedNames = new StringJoiner(", ");
        boolean changed = false;
        for (int i = 0; i < names.size(); i++) {
            JsonNode name = names.get(i);
            original.add(name.asText());
            if (name.isTextual() && !METADATA_PATH.matcher(name.textValue()).matches()) {
                names.set(i, token(Sensitivity.PERSONAL, name));
                changed = true;
            }
            protectedNames.add(names.get(i).asText());
        }
        String warning = object.path("warning").textValue();
        if (changed && warning != null && original.length() > 0) {
            object.put("warning", warning.replace(original.toString(), protectedNames.toString()));
        }
    }

    /** Значение ЖР существует независимо от необязательного dataPresentation. */
    private JsonNode visitEventData(JsonNode node, Sensitivity metadata) {
        if (!(node instanceof ObjectNode data)) return visitEventScalar(node, metadata, "");
        String type = data.path("type").asText("");
        for (var entry : data.properties()) {
            String k = entry.getKey();
            JsonNode child = entry.getValue();
            data.set(k, "value".equals(k) ? visitEventScalar(child, metadata, type)
                : visit(child, "query_event_log", k, null, identity(k)));
        }
        return data;
    }

    private JsonNode visitEventScalar(JsonNode child, Sensitivity metadata, String type) {
        if (!metadata.isSensitive() && isEventPrimitive(child, type)) return child;
        Sensitivity kind = metadata.isSensitive() ? metadata : Sensitivity.PERSONAL;
        return visit(child, "query_event_log", "value", null, kind);
    }

    private static boolean isEventPrimitive(JsonNode child, String type) {
        if (child.isBoolean() || child.isNumber()) return true;
        String s = child.asText("");
        return switch (type) {
            case "N", "Number", "Число" -> NUMBER.matcher(s).matches();
            case "D", "Date", "Дата" -> DATE.matcher(s).matches();
            case "B", "Boolean", "Булево" -> "0".equals(s) || "1".equals(s)
                || "true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)
                || "Истина".equalsIgnoreCase(s) || "Ложь".equalsIgnoreCase(s);
            default -> false;
        };
    }

    private static boolean isCategory(JsonNode node) {
        for (Sensitivity category : Sensitivity.values()) {
            if (category.name().equals(node.textValue())) return true;
        }
        return false;
    }

    /** Внутри объекта контрагента раскрываем только показатели ожидаемого формата. */
    private static boolean isIndicator(String key, JsonNode value, Sensitivity parent) {
        if (parent.fullHide()) return false;
        String name = normalize(key);
        if (AMOUNTS.contains(name)) return isNumber(value);
        if (isEntityCount(name, value)) return true;
        // Поле date внутри Дата_Рождения остаётся персональным даже в объекте организации.
        return parent != Sensitivity.PERSONAL && DATES.contains(name) && DATE.matcher(value.asText("")).matches();
    }

    /** Десять цифр в целой части суммы не означают ИНН. Имена и тип проверены до вызова. */
    private static boolean isDebugAmount(ObjectNode object, String expression, JsonNode value) {
        String type = object.path("type").asText("");
        if (!"Число".equalsIgnoreCase(type) && !"Number".equalsIgnoreCase(type)) return false;
        String name = expression == null ? object.path("name").asText("") : expression;
        String field = normalize(lastField(name));
        return isEntityCount(field, value) || AMOUNTS.contains(field) && isNumber(value);
    }

    private static boolean isEntityCount(String name, JsonNode value) {
        return ENTITY_COUNT.matcher(name).matches() && (value.isIntegralNumber()
            || value.isTextual() && !value.textValue().isBlank() && value.textValue().chars().allMatch(Character::isDigit));
    }

    private static String lastField(String name) {
        String last = name.substring(name.lastIndexOf('.') + 1).strip();
        return last.endsWith("()") ? last.substring(0, last.length() - 2) : last;
    }

    private static boolean isNumber(JsonNode node) {
        return node.isNumber() || node.isTextual() && NUMBER.matcher(node.textValue()).matches();
    }

    /** В отладчике нет гарантии, что строковое представление объекта распознаётся по тексту. */
    private Sensitivity valueSensitivity(ObjectNode object, String tool, String expression) {
        if (!object.hasNonNull("value")) return Sensitivity.NONE;
        boolean variable = "get_variables".equals(tool) || "evaluate".equals(tool) || "set_variable".equals(tool);
        if (!variable && !object.has("type")) return Sensitivity.NONE;
        String type = object.path("type").asText("");
        Sensitivity kind = objectType(type);
        if (variable && !kind.isSensitive() && isDebugAmount(object, expression, object.path("value"))
                && !identity(object.path("name").asText("")).fullHide()) {
            return Sensitivity.NONE;
        }
        if (!kind.isSensitive()) kind = identity(object.path("name").asText(""));
        if (!variable || kind.isSensitive()) return kind;
        boolean text = PrivacyRedactor.mayBeFreeText(type);
        if (expression != null) {
            // Сохраняем границы идентификаторов и литералов при разборе выражения.
            kind = PrivacyRedactor.classifyExpression(expression.replace("_", ""), text);
            if (!kind.isSensitive()) kind = identity(lastField(expression));
        }
        if (!kind.isSensitive() && text) kind = Sensitivity.PERSONAL;
        return kind;
    }

    private Sensitivity objectType(String type) {
        if (type.isEmpty()) return Sensitivity.NONE;
        String full = BslTypeNames.objectFullName(type).orElse(type);
        if (catalog == null) {
            try {
                catalog = catalogSupplier.get();
            } catch (RuntimeException unavailable) {
                catalog = PiiCatalog.builder().build();
            }
        }
        Sensitivity kind = catalog.forObject(full);
        return kind.isSensitive() ? kind : identity(full);
    }

    private static String normalize(String key) {
        return key.toLowerCase(Locale.ROOT).replace('ё', 'е').replace("_", "").replace(" ", "");
    }

    private static Sensitivity identity(String key) {
        String name = normalize(key);
        return switch (name) {
            case "user", "username", "userid", "useruuid", "login", "computer", "person", "personid",
                 "phone", "mobile", "address", "fio", "snils", "имя", "логин", "ответственный",
                 "telegram", "телеграм", "telegramusername", "telegramid", "telegramhandle",
                 "госномер", "государственныйномер", "регистрационныйзнак", "номертс",
                 "foreignsessionerrors" -> Sensitivity.PERSONAL;
            case "inn", "kpp", "ogrn", "okpo", "taxid", "vatid", "partner", "clientname", "банковскийсчет",
                 "номердокумента", "номердоговора", "номерзаказа", "documentnumber", "ordernumber",
                 "contractnumber", "invoicenumber" -> Sensitivity.COUNTERPARTY;
            case "org", "orgid", "orgname", "фирма", "компания", "банк", "наименованиебанка",
                 "наименованиекомпании" -> Sensitivity.ORGANIZATION;
            default -> {
                Sensitivity s = AttributeNameDictionary.classify(name);
                if (s.isSensitive()) yield s;
                if (ORGANIZATION.matcher(name).find()) yield Sensitivity.ORGANIZATION;
                if (PARTY.matcher(name).find()) yield Sensitivity.COUNTERPARTY;
                if (PERSON.matcher(name).find()) yield Sensitivity.PERSONAL;
                yield Sensitivity.NONE;
            }
        };
    }

    private JsonNode token(Sensitivity kind, JsonNode node) {
        String value = node.asText();
        if (value.isEmpty()) return node;
        hit(kind);
        if (pseudo != null) {
            try {
                return TextNode.valueOf(pseudo.token(kind, value));
            } catch (RuntimeException unavailable) {
                // На следующем запросе попробуем снова. Операция уже выполнена.
                pseudo = null;
            }
        }
        return TextNode.valueOf("[скрыто]");
    }

    private void hit(Sensitivity s) {
        count++;
        if (s.ordinal() > highest.ordinal()) highest = s;
    }
}
