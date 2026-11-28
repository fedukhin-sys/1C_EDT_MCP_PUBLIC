package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.privacy.AuditLog;
import ru.fedukhin.edt.mcp.core.privacy.InfobaseFlagStore;
import ru.fedukhin.edt.mcp.core.privacy.PiiCatalog;
import ru.fedukhin.edt.mcp.core.privacy.PrivacyRedactor;
import ru.fedukhin.edt.mcp.core.privacy.Pseudonymizer;
import ru.fedukhin.edt.mcp.tools.eventlog.QueryEventLogTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

/**
 * Журнал читается по {@code logDir}, иначе по {@code uuid}, иначе по {@code name}. Ключ флага ПДн обязан
 * называть ту же базу: иначе {@code name=<база с флагом false>} рядом с {@code uuid} или {@code logDir}
 * другой базы отдаёт её журнал без маски.
 */
public class QueryEventLogKeySpoofingTest {

    private static final UUID SAFE_ID = UUID.randomUUID();
    private static final UUID OTHER_ID = UUID.randomUUID();
    private static final String PHONE = "+7 912 345-67-89";

    private final QueryEventLogTool tool = tool();

    private static QueryEventLogTool tool() {
        InfobaseReference safe = mock(InfobaseReference.class);
        when(safe.getName()).thenReturn("Safe");
        when(safe.getUuid()).thenReturn(SAFE_ID);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.findByName("Safe")).thenReturn(Optional.of(safe));
        return new QueryEventLogTool(registry);
    }

    private static Map<String, Object> journal() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("comment", "звонок " + PHONE);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("events", new ArrayList<>(List.of(event)));
        return out;
    }

    private String maskedJournal(Map<String, Object> args) {
        InfobaseFlagStore flags = new InfobaseFlagStore(new HashMap<>());
        flags.setFlag("Safe", false);
        ToolSpecAdapter adapter = new ToolSpecAdapter(new PrivacyRedactor(() -> PiiCatalog.builder().build(),
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)), flags, new AuditLog()));
        return String.valueOf(adapter.applyPrivacy(tool, args, journal()));
    }

    @Test
    public void nameOfSafeBase_withUuidOfOther_stillMasked() {
        Map<String, Object> args = Map.of("name", "Safe", "uuid", OTHER_ID.toString());
        assertNull(tool.privacyInfobaseKey(args));
        String out = maskedJournal(args);
        assertFalse(out, out.contains(PHONE));
    }

    @Test
    public void nameOfSafeBase_withLogDir_stillMasked() {
        Map<String, Object> args = Map.of("name", "Safe", "logDir", "C:/other/1Cv8Log");
        assertNull(tool.privacyInfobaseKey(args));
        String out = maskedJournal(args);
        assertFalse(out, out.contains(PHONE));
    }

    /** {@code srvinfoDir} тоже указывает, откуда читать: базе по имени верить нельзя. */
    @Test
    public void nameOfSafeBase_withSrvinfoDir_keyUnknown() {
        assertNull(tool.privacyInfobaseKey(Map.of("name", "Safe", "srvinfoDir", "C:/other/srvinfo")));
    }

    @Test
    public void nameAndUuidOfSameBase_keyIsUuid() {
        assertEquals(SAFE_ID.toString(),
            tool.privacyInfobaseKey(Map.of("name", "Safe", "uuid", SAFE_ID.toString())));
    }

    @Test
    public void unknownNameWithUuid_keyUnknown() {
        assertNull(tool.privacyInfobaseKey(Map.of("name", "Нет такой", "uuid", SAFE_ID.toString())));
    }

    @Test
    public void honestArguments() {
        assertEquals("Safe", tool.privacyInfobaseKey(Map.of("name", "Safe")));
        assertEquals(OTHER_ID.toString(), tool.privacyInfobaseKey(Map.of("uuid", OTHER_ID.toString())));
        assertNull(tool.privacyInfobaseKey(Map.of("logDir", "C:/x")));
        assertNull(tool.privacyInfobaseKey(null));
        String out = maskedJournal(Map.of("name", "Safe"));
        assertTrue("база объявлена без ПДн: журнал открыт: " + out, out.contains(PHONE));
    }
}
