package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.InfobaseTextToolException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.privacy.AuditLog;
import ru.fedukhin.edt.mcp.core.privacy.IPrivacyFilter;
import ru.fedukhin.edt.mcp.core.privacy.InfobaseFlagStore;
import ru.fedukhin.edt.mcp.core.privacy.PiiCatalog;
import ru.fedukhin.edt.mcp.core.privacy.PrivacyRedactor;
import ru.fedukhin.edt.mcp.core.privacy.Pseudonymizer;

/**
 * Текст исключения инструмента, возвращающего данные ИБ, тоже уходит клиенту —
 * BM/EMF/debug-движок вкладывают в message фрагменты значений базы.
 */
public class ToolErrorRedactionTest {

    private static final String PHONE = "+7 912 345-67-89";

    private static class ThrowingTool implements IMcpTool {
        private final boolean sensitive;
        private final RuntimeException runtime;
        private final ToolException checked;

        ThrowingTool(boolean sensitive, RuntimeException runtime, ToolException checked) {
            this.sensitive = sensitive;
            this.runtime = runtime;
            this.checked = checked;
        }

        @Override public String name() { return "get_variables"; }
        @Override public String description() { return "d"; }
        @Override public Map<String, Object> inputSchema() { return Map.of("type", "object"); }
        @Override public Object call(Map<String, Object> args) throws ToolException {
            if (checked != null) throw checked;
            throw runtime;
        }
        @Override public boolean returnsInfobaseData() { return sensitive; }
    }

    private static String callAndGetText(IMcpTool tool) {
        PrivacyRedactor redactor = new PrivacyRedactor(
            () -> PiiCatalog.builder().build(),
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)),
            new InfobaseFlagStore(new HashMap<>()),
            new AuditLog());
        ToolSpecAdapter adapter = new ToolSpecAdapter(redactor);
        SyncToolSpecification spec = adapter.adapt(tool);
        McpSchema.CallToolResult res = spec.callHandler()
            .apply(null, new McpSchema.CallToolRequest(tool.name(), Map.of()));
        assertTrue(Boolean.TRUE.equals(res.isError()));
        return ((McpSchema.TextContent) res.content().get(0)).text();
    }

    /** Инструмент прогона: отказ несёт комментарий журнала, ключ базы объявлен в аргументах. */
    private static class RunTool implements IMcpTool {
        @Override public String name() { return "run_tests"; }
        @Override public String description() { return "d"; }
        @Override public Map<String, Object> inputSchema() {
            return Map.of("type", "object", "properties", Map.of("infobase", Map.of("type", "string")));
        }
        @Override public Object call(Map<String, Object> args) throws ToolException {
            throw new InfobaseTextToolException("сеанс показал ошибку: ", "Неопознанный оператор " + PHONE, "; подсказка плагина");
        }
        @Override public boolean returnsInfobaseData() { return true; }
        @Override public String privacyInfobaseKey(Map<String, Object> args) {
            return (String) args.get("infobase");
        }
    }

    private static String callRunTool(String infobase, InfobaseFlagStore flags) {
        PrivacyRedactor redactor = new PrivacyRedactor(
            () -> PiiCatalog.builder().build(),
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)), flags, new AuditLog());
        McpSchema.CallToolResult res = new ToolSpecAdapter(redactor).invoke(new RunTool(), Map.of("infobase", infobase));
        assertTrue(Boolean.TRUE.equals(res.isError()));
        return ((McpSchema.TextContent) res.content().get(0)).text();
    }

    /** Причина падения видна: текст журнала идёт через regex-сеть, а не скрывается токеном. */
    @Test public void infobaseTextInError_regexOnly() {
        String text = callRunTool("База", new InfobaseFlagStore(new HashMap<>()));
        assertFalse(text, text.contains(PHONE));
        assertTrue(text, text.contains("Неопознанный оператор"));
        assertTrue(text, text.contains("сеанс показал ошибку"));
        assertTrue(text, text.contains("подсказка плагина"));
    }

    /** Без фильтра текст базы скрыт целиком: флаг проверить некому. Текст плагина остаётся. */
    @Test public void infobaseTextInError_noFilter_hidden() {
        McpSchema.CallToolResult res = new ToolSpecAdapter(null).invoke(new RunTool(), Map.of("infobase", "База"));
        String text = ((McpSchema.TextContent) res.content().get(0)).text();
        assertFalse(text, text.contains("Неопознанный оператор"));
        assertTrue(text, text.contains("[текст базы скрыт]"));
        assertTrue(text, text.contains("подсказка плагина"));
    }

    /** Реализация фильтра без своего redactFreeText не вправе показать текст базы. */
    @Test public void infobaseTextInError_filterWithoutFreeText_hidden() {
        IPrivacyFilter bare = (tool, key, result) -> result;
        McpSchema.CallToolResult res = new ToolSpecAdapter(bare).invoke(new RunTool(), Map.of("infobase", "База"));
        String text = ((McpSchema.TextContent) res.content().get(0)).text();
        assertFalse(text, text.contains("Неопознанный оператор"));
    }

    @Test public void runtimeExceptionMessageIsMasked() {
        String text = callAndGetText(new ThrowingTool(
            true, new RuntimeException("сбой у абонента " + PHONE), null));
        assertFalse("телефон утёк через текст RuntimeException: " + text, text.contains(PHONE));
    }

    @Test public void toolExceptionMessageIsMasked() {
        String text = callAndGetText(new ThrowingTool(
            true, null, new ToolException("не найден контакт " + PHONE)));
        assertFalse("телефон утёк через текст ToolException: " + text, text.contains(PHONE));
    }

    /** Корень цепочки причин выводится рядом с исходным текстом, и он тоже обезличивается. */
    @Test public void rootCauseAppendedAndMasked() {
        String sensitive = callAndGetText(new ThrowingTool(
            true, new RuntimeException("обёртка", new RuntimeException("сбой у абонента " + PHONE)), null));
        assertTrue(sensitive, sensitive.contains("rootCause:"));
        assertFalse("телефон утёк через rootCause: " + sensitive, sensitive.contains(PHONE));
        String plain = callAndGetText(new ThrowingTool(
            false, null, new ToolException("обёртка", new RuntimeException("корень"))));
        assertTrue(plain, plain.contains("обёртка (rootCause: корень)"));
    }

    /** Инструменты без данных ИБ не трогаем — текст ошибки должен остаться диагностируемым. */
    @Test public void nonSensitiveToolErrorIsNotMasked() {
        String text = callAndGetText(new ThrowingTool(
            false, null, new ToolException("не найден контакт " + PHONE)));
        assertTrue(text.contains(PHONE));
    }
}
