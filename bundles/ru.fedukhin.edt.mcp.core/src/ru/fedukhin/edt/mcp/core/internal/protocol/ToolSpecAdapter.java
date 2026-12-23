package ru.fedukhin.edt.mcp.core.internal.protocol;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.InfobaseTextToolException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.core.privacy.AlwaysHidePersonalData;
import ru.fedukhin.edt.mcp.core.privacy.ContentPatterns;
import ru.fedukhin.edt.mcp.core.privacy.IPrivacyFilter;
import ru.fedukhin.edt.mcp.core.privacy.PersonalText;
import ru.fedukhin.edt.mcp.core.privacy.ProtectedResult;

public class ToolSpecAdapter {

    private static final ILog LOG = Platform.getLog(ToolSpecAdapter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final IPrivacyFilter privacyFilter;

    public ToolSpecAdapter(IPrivacyFilter privacyFilter) {
        this.privacyFilter = privacyFilter;
    }

    /** Прогоняет результат через слой обезличивания, если инструмент возвращает данные ИБ. */
    public Object applyPrivacy(IMcpTool tool, Map<String, Object> args, Object result) {
        if (tool.returnsInfobaseData() && privacyFilter != null) {
            return privacyFilter.redact(tool.name(), tool.privacyInfobaseKey(args), result, args);
        }
        return result;
    }

    /** Fail-closed: инструмент с данными базы не запускается, если обезличить ответ нечем. */
    private String privacyRefusal(IMcpTool tool, Map<String, Object> args) {
        if (!tool.returnsInfobaseData() || privacyFilter == null) return null;
        return privacyFilter.unavailableReason(tool.privacyInfobaseKey(args));
    }

    /**
     * Маскирует текст ошибки инструмента, возвращающего данные ИБ: BM/EMF/debug-движок
     * вкладывают в message фрагменты значений базы, а ветка catch идёт мимо applyPrivacy.
     * Structure-aware слой тут неприменим (текст свободный) — только content-regex.
     */
    static String maskError(IMcpTool tool, String message) {
        if (!tool.returnsInfobaseData() || message == null) return message;
        return ContentPatterns.maskInline(message);
    }

    /**
     * Текст отказа клиенту. Известный текст базы ({@link InfobaseTextToolException}) проходит
     * через фильтр и попадает в журнал обезличивания, остальное — через {@link #maskError}.
     */
    private String describeForClient(IMcpTool tool, Map<String, Object> args, ToolException te) {
        if (!(te instanceof InfobaseTextToolException ite)) {
            return maskError(tool, describe(te));
        }
        return maskError(tool, EdtErrorChain.maskSecrets(ite.render(text -> {
            if (!tool.returnsInfobaseData()) return text;
            return privacyFilter == null ? "[текст базы скрыт]"
                : privacyFilter.redactFreeText(tool.name(), tool.privacyInfobaseKey(args), text);
        })));
    }

    private static McpSchema.CallToolResult errorResult(String toolName, String message) {
        String refusal = OutputGuard.refusal(toolName, message);
        return McpSchema.CallToolResult.builder()
            .content(List.of(new McpSchema.TextContent(refusal == null ? message : refusal))).isError(true).build();
    }

    public SyncToolSpecification adapt(IMcpTool tool) {
        McpSchema.Tool toolMeta = McpSchema.Tool.builder()
            .name(tool.name())
            .description(tool.description())
            .annotations(new McpSchema.ToolAnnotations(null, tool.readOnly(), tool.destructive(), null, null, null))
            .inputSchema(toJsonSchema(tool.inputSchema()))
            .build();

        return SyncToolSpecification.builder()
            .tool(toolMeta)
            .callHandler((McpSyncServerExchange exch, McpSchema.CallToolRequest req) ->
                invoke(tool, req.arguments()))
            .build();
    }

    /** Выполняет вызов инструмента и собирает ответ MCP; сбой инструмента уходит ответом с isError. */
    public McpSchema.CallToolResult invoke(IMcpTool tool, Map<String, Object> rawArgs) {
        boolean strict = AlwaysHidePersonalData.isEnabled();
        // Клиент вправе не прислать arguments вовсе; инструменты без обязательных
        // аргументов на null падали NPE вместо честной работы.
        Map<String, Object> rawOrEmpty = rawArgs != null ? rawArgs : Map.of();
        Map<String, Object> checkedArgs = rawOrEmpty;
        try {
            // Схема инструмента — источник истины: неизвестное имя отклоняется, а не теряется молча,
            // типы приводятся в копии, поэтому инструмент и privacyInfobaseKey видят уже верный тип.
            try {
                checkedArgs = ArgumentGuard.prepare(tool.inputSchema(), rawOrEmpty, tool::unknownArgumentHint);
            } catch (ToolException invalidArgument) {
                // Здесь ещё нет диагностики EDT. Оставляем имена, ожидаемые типы и подсказки схемы.
                String message = describe(invalidArgument);
                return errorResult(tool.name(), strict || AlwaysHidePersonalData.isEnabled()
                    ? PersonalText.mask(message) : maskError(tool, message));
            }
            if (!strict) {
                String refusal = privacyRefusal(tool, checkedArgs);
                if (refusal != null) return errorResult(tool.name(), refusal);
            }
            Object result = callCollectingWarnings(tool, checkedArgs);
            String json = null;
            if (!strict && !AlwaysHidePersonalData.isEnabled()) {
                json = MAPPER.writeValueAsString(applyPrivacy(tool, checkedArgs, result));
            }
            // Режим мог измениться во время операции или сериализации. Сохраняем итог записи
            // и защищаем тот же ответ, не запуская инструмент повторно.
            if (json == null || AlwaysHidePersonalData.isEnabled()) {
                ProtectedResult protection = privacyFilter == null ? new ProtectedResult() : privacyFilter.newProtectedResult();
                json = MAPPER.writeValueAsString(protection.redact(tool, checkedArgs, MAPPER.valueToTree(result)));
            }
            String sizeRefusal = OutputGuard.refusal(tool.name(), json);
            if (sizeRefusal != null) return errorResult(tool.name(), sizeRefusal);
            return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(json)))
                .isError(false)
                .build();
        } catch (ToolException te) {
            String message = strict || AlwaysHidePersonalData.isEnabled()
                ? protectedDescription(te) : describeForClient(tool, checkedArgs, te);
            String sizeRefusal = OutputGuard.refusal(tool.name(), message);
            if (sizeRefusal != null) return errorResult(tool.name(), sizeRefusal);
            var result = McpSchema.CallToolResult.builder();
            if (te instanceof InfobaseTextToolException diagnosed && diagnosed.diagnosis() != null) {
                result.structuredContent(Map.of("diagnosis", diagnosed.diagnosis(), "message", message));
                message = "diagnosis=" + diagnosed.diagnosis() + ". " + message;
            }
            return result.content(List.of(new McpSchema.TextContent(message))).isError(true).build();
        } catch (Throwable t) {
            // Ловим Throwable, а не RuntimeException: дрейф API EDT между версиями даёт
            // NoSuchMethodError/NoClassDefFoundError — это Error, и он рвал бы SSE-сессию
            // целиком вместо ошибки одного вызова.
            // Прерывание проглатывать нельзя — восстанавливаем флаг для вызывающего.
            if (t instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (strict || AlwaysHidePersonalData.isEnabled()) {
                return errorResult(tool.name(), "internal error: " + protectedDescription(t));
            }
            LOG.log(Status.error("MCP tool '" + tool.name() + "' threw", t));
            return errorResult(tool.name(), "internal error: " + maskError(tool, describe(t)));
        }
    }

    /** Сохраняем код и техническую часть ошибки, включая причину внутри исключения EDT. */
    private static String protectedDescription(Throwable error) {
        String message = describe(error);
        for (Throwable cause : EdtErrorChain.causes(error)) {
            if (cause instanceof InfobaseTextToolException marked && !marked.getMessage().isEmpty()) {
                String safe = marked.render(PersonalText::mask);
                message = message.replace(EdtErrorChain.maskSecrets(marked.getMessage()), safe);
            }
        }
        return PersonalText.mask(message);
    }

    /**
     * Вызов инструмента со сбором {@link ToolWarnings}: глубокий код (гейт редактируемости под
     * редактором метаданных) не видит собираемого ответа. Предупреждение дописывается к полю
     * {@code warning}, как делают сами инструменты. Ответ не {@code Map} оборачивается в
     * {@code {result, warning}}, чтобы предупреждение не пропало: форма меняется только при его
     * наличии. Отказ ({@code ToolException}) полем не располагает, собранное при нём отбрасывается:
     * записи не было. Сбор привязан к потоку вызова, см. {@link ToolWarnings}.
     */
    private static Object callCollectingWarnings(IMcpTool tool, Map<String, Object> args) throws ToolException {
        ToolWarnings.begin();
        Object result;
        try {
            result = tool.call(args);
        } catch (ToolException | RuntimeException | Error e) {
            ToolWarnings.end();
            throw e;
        }
        List<String> warnings = ToolWarnings.end();
        if (warnings.isEmpty()) {
            return result;
        }
        Map<Object, Object> out = new java.util.LinkedHashMap<>();
        if (result instanceof Map<?, ?> map) {
            out.putAll(map);
        } else {
            out.put("result", result);
        }
        for (String warning : warnings) {
            out.merge("warning", warning, (a, b) -> a + " | " + b);
        }
        return out;
    }

    /**
     * Builds a human-readable message for a thrown {@code Throwable}. {@code getMessage()}
     * is often {@code null} on BM/EMF-wrapped exceptions — in that case walk the cause
     * chain and, as a last resort, fall back to the class name so the MCP client never
     * sees a bare {@code "null"}.
     */
    static String describe(Throwable t) {
        String text = null;
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg != null && !msg.isBlank()) {
                text = (cur == t) ? msg : cur.getClass().getSimpleName() + ": " + msg;
                break;
            }
        }
        if (text == null) {
            text = t.getClass().getName();
        }
        return EdtErrorChain.maskSecrets(EdtErrorChain.withRootCause(text, t));
    }

    /**
     * MCP SDK (mcp-core 1.1.2): {@code McpSchema.JsonSchema} — record с фиксированным набором
     * полей (type/properties/required/additionalProperties/$defs/definitions); ключи вроде
     * {@code anyOf}/{@code oneOf} он не несёт, а вторая перегрузка {@code Tool.Builder.inputSchema
     * (McpJsonMapper, String)} сводится к тому же record через {@code McpSchema.parseSchema}.
     * Остальные ключи Map-схемы поэтому уходят в {@link JsonSchemaExtras} и дописываются к JSON
     * на сериализации tools/list (наш ObjectMapper, см. {@code McpServerLifecycle}).
     */
    @SuppressWarnings("unchecked")
    private static McpSchema.JsonSchema toJsonSchema(Map<String, Object> schema) {
        if (schema == null) {
            return new McpSchema.JsonSchema("object", Map.of(), List.of(), null, null, null);
        }
        String type = (String) schema.getOrDefault("type", "object");
        Map<String, Object> properties = (Map<String, Object>) schema.getOrDefault("properties", Map.of());
        List<String> required = (List<String>) schema.getOrDefault("required", List.of());
        Object addProps = schema.get("additionalProperties");
        Boolean additionalProperties = (addProps instanceof Boolean) ? (Boolean) addProps : null;
        Map<String, Object> defs = (Map<String, Object>) schema.get("$defs");
        Map<String, Object> definitions = (Map<String, Object>) schema.get("definitions");
        McpSchema.JsonSchema js =
            new McpSchema.JsonSchema(type, properties, required, additionalProperties, defs, definitions);
        Map<String, Object> extras = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Object> e : schema.entrySet()) {
            if (!JsonSchemaExtras.RECORD_FIELDS.contains(e.getKey())) {
                extras.put(e.getKey(), e.getValue());
            }
        }
        JsonSchemaExtras.register(js, extras);
        return js;
    }
}
