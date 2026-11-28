package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.inject.Guice;
import com.google.inject.Injector;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.di.McpRuntimeModule;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.internal.security.ISecureStringStore;
import ru.fedukhin.edt.mcp.core.internal.security.SecureTokenStore;
import ru.fedukhin.edt.mcp.core.privacy.AuditLog;
import ru.fedukhin.edt.mcp.core.privacy.InfobaseFlagStore;
import ru.fedukhin.edt.mcp.core.privacy.PiiCatalog;
import ru.fedukhin.edt.mcp.core.privacy.PrivacyRedactor;
import ru.fedukhin.edt.mcp.core.privacy.Pseudonymizer;
import ru.fedukhin.edt.mcp.core.privacy.Sensitivity;

/**
 * F11: на чистом профиле первая запись в хранилище секретов падает (см. {@code EquinoxSecureStringStore}).
 * Ключ обезличивания не должен ронять весь сервер, а инструменты с данными базы без ключа закрыты.
 */
public class PrivacyKeyUnavailableTest {

    /** Хранилище, запись в которое падает, пока не «готово». */
    private static final class FlakyStore implements ISecureStringStore {
        final Map<String, String> map = new HashMap<>();
        volatile boolean ready;
        int puts;

        @Override public String get(String k) { return map.get(k); }
        @Override public void put(String k, String v) {
            puts++;
            if (!ready) throw new IllegalStateException("хранилище ещё инициализируется");
            map.put(k, v);
        }
        /** Нечего сбрасывать: карта в памяти. */
        @Override public void flush() { }
    }

    private static final class DataTool implements IMcpTool {
        final Set<String> called = new HashSet<>();
        private final boolean data;

        DataTool(boolean data) { this.data = data; }

        @Override public String name() { return "get_variables"; }
        @Override public String description() { return "d"; }
        @Override public Map<String, Object> inputSchema() {
            return Map.of("type", "object", "properties", Map.of("infobase", Map.of("type", "string")));
        }
        @Override public Object call(Map<String, Object> args) throws ToolException {
            called.add("call");
            return java.util.List.of();
        }
        @Override public boolean returnsInfobaseData() { return data; }
        @Override public String privacyInfobaseKey(Map<String, Object> args) {
            return (String) args.get("infobase");
        }
    }

    private final FlakyStore store = new FlakyStore();

    private Injector injector() {
        return Guice.createInjector(new McpRuntimeModule(),
            binder -> binder.bind(SecureTokenStore.class).toInstance(new SecureTokenStore(store)));
    }

    private Pseudonymizer pseudonymizer() {
        return new Pseudonymizer(
            () -> new SecureTokenStore(store).getOrGeneratePrivacyKey().getBytes(StandardCharsets.UTF_8));
    }

    private ToolSpecAdapter adapter(Map<String, Boolean> flags) {
        return new ToolSpecAdapter(new PrivacyRedactor(() -> PiiCatalog.builder().build(), pseudonymizer(),
            new InfobaseFlagStore(flags), new AuditLog()));
    }

    private static String text(McpSchema.CallToolResult res) {
        return ((McpSchema.TextContent) res.content().get(0)).text();
    }

    /** Живой дефект: ошибка единственного Guice-провайдера не давала создать McpHttpService. */
    @Test
    public void injector_buildsAdapterWithoutKey() {
        Injector injector = injector();
        assertNotNull(injector.getInstance(ToolSpecAdapter.class));
        assertEquals("ключ не запрашивается при подъёме транспорта", 0, store.puts);
    }

    @Test
    public void dataTool_refusedWithoutCalling_understandableText() {
        DataTool tool = new DataTool(true);

        McpSchema.CallToolResult res = injector().getInstance(ToolSpecAdapter.class).invoke(tool, Map.of());

        assertTrue(res.isError());
        assertTrue("инструмент с данными не выполняется", tool.called.isEmpty());
        assertTrue(text(res), text(res).contains("обезличивания"));
        assertTrue(text(res), text(res).contains("Повторите"));
    }

    @Test
    public void nonDataTool_works() {
        DataTool tool = new DataTool(false);

        McpSchema.CallToolResult res = injector().getInstance(ToolSpecAdapter.class).invoke(tool, Map.of());

        assertFalse(text(res), res.isError());
        assertEquals(Set.of("call"), tool.called);
    }

    /** Отказ не кэшируется: как только хранилище готово, следующий вызов проходит без рестарта EDT. */
    @Test
    public void recoversWhenStoreBecomesReady() {
        ToolSpecAdapter adapter = adapter(new HashMap<>());
        DataTool tool = new DataTool(true);
        assertTrue(adapter.invoke(tool, Map.of()).isError());

        store.ready = true;

        assertFalse(adapter.invoke(tool, Map.of()).isError());
        assertEquals(Set.of("call"), tool.called);
    }

    /** База объявлена без ПДн: маскировать нечего, ключ не нужен. */
    @Test
    public void flagOff_noKeyNeeded() {
        DataTool tool = new DataTool(true);

        McpSchema.CallToolResult res = adapter(new HashMap<>(Map.of("Тест", false)))
            .invoke(tool, Map.of("infobase", "Тест"));

        assertFalse(text(res), res.isError());
        assertEquals(0, store.puts);
    }

    @Test
    public void pseudonymizer_keyRequestedLazily_failureNotCached() {
        Pseudonymizer pseudo = pseudonymizer();
        assertEquals(0, store.puts);
        try {
            pseudo.token(Sensitivity.PERSONAL, "Иванов");
            fail("без ключа токена быть не может");
        } catch (IllegalStateException expected) {
            assertFalse(expected.getMessage(), expected.getMessage().contains("Иванов"));
        }
        store.ready = true;
        String token = pseudo.token(Sensitivity.PERSONAL, "Иванов");
        assertFalse(token, token.contains("Иванов"));
        assertEquals("ключ один на процесс", token, pseudo.token(Sensitivity.PERSONAL, "Иванов"));
    }
}
