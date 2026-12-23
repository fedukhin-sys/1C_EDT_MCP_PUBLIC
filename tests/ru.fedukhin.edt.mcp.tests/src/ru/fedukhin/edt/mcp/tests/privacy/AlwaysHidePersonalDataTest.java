package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;

import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.privacy.AlwaysHidePersonalData;
import ru.fedukhin.edt.mcp.core.privacy.AuditLog;
import ru.fedukhin.edt.mcp.core.privacy.InfobaseFlagStore;
import ru.fedukhin.edt.mcp.core.privacy.PiiCatalog;
import ru.fedukhin.edt.mcp.core.privacy.PrivacyRedactor;
import ru.fedukhin.edt.mcp.core.privacy.Pseudonymizer;
import ru.fedukhin.edt.mcp.tools.privacy.SetInfobasePiiFlagTool;

/** Контракт общей настройки в точке вызова всех инструментов MCP. */
public class AlwaysHidePersonalDataTest {
    @Rule public TemporaryFolder home = new TemporaryFolder();
    private final ToolSpecAdapter adapter = new ToolSpecAdapter(null);
    private String previous;
    private Path setting;
    private static final String CANARY = "fixture7f3e@example.invalid";

    @Before public void setUp() throws IOException {
        previous = System.getProperty(McpHome.SYS_PROP);
        System.setProperty(McpHome.SYS_PROP, home.getRoot().getAbsolutePath());
        setting = Files.createDirectories(McpHome.privacy()).resolve("always-hide-personal-data");
        Files.writeString(setting, "true");
    }

    @After public void restore() {
        if (previous == null) System.clearProperty(McpHome.SYS_PROP);
        else System.setProperty(McpHome.SYS_PROP, previous);
    }

    private static class Probe implements IMcpTool {
        final String name;
        boolean called;
        Probe(String name) { this.name = name; }
        @Override public String name() { return name; }
        @Override public String description() { return "test"; }
        @Override public Map<String,Object> inputSchema() { return Map.of("type", "object"); }
        @Override public Object call(Map<String,Object> args) throws ToolException {
            called = true;
            return Map.of("nested", List.of(Map.of("organization", "Synthetic7F3E", "email", CANARY, "amount", 1350)));
        }
    }

    private static String protectedSuccess(McpSchema.CallToolResult result) {
        assertFalse(result.toString(), result.isError());
        assertFalse(result.toString().contains(CANARY));
        assertFalse(result.toString().contains("Synthetic7F3E"));
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    @Test public void operationsReturnUsefulDataEvenWithoutAnnotationOrFilter() {
        for (String name : List.of("set_infobase_pii_flag", "get_privacy_audit", "get_job_status",
                "cancel_job", "list_jobs", "get_edt_log", "get_agent_log", "query_event_log",
                "get_event_log_path", "get_variables", "evaluate", "debug_step", "run_tests",
                "run_test_method", "deploy_project", "run_launch_configuration", "run_client",
                "list_launch_configurations", "answer_edt_dialog", "update_project_from_infobase",
                "export_extension_from_infobase", "restore_infobase_from_dt", "get_infobase",
                "list_infobases", "import_external_object", "write_module", "set_md_property", "future_tool")) {
            Probe probe = new Probe(name);
            var result = adapter.invoke(probe, null);
            assertTrue(name, probe.called);
            assertTrue(protectedSuccess(result).contains("\"amount\":1350"));
        }
    }

    @Test public void globalPrivacyIgnoresLocalExemptionAndKeepsAmountsAndTypes() throws IOException {
        var flags = new InfobaseFlagStore(new java.util.HashMap<>());
        flags.setFlag("Synthetic", false);
        var filtered = new ToolSpecAdapter(new PrivacyRedactor(() -> PiiCatalog.builder().build(),
            new Pseudonymizer(new byte[]{1, 2, 3}), flags, new AuditLog()));
        var rows = List.of(Map.of("name", "X", "type", "СправочникСсылка.Организации", "value", "Synthetic7F3E"),
            Map.of("name", "Сумма", "type", "Число", "value", "1350.50"));
        Probe probe = new Probe("get_variables") {
            @Override public boolean returnsInfobaseData() { return true; }
            @Override public String privacyInfobaseKey(Map<String,Object> args) { return "Synthetic"; }
            @Override public Object call(Map<String,Object> args) { return rows; }
        };
        String json = protectedSuccess(filtered.invoke(probe, Map.of()));
        assertTrue(json.contains("Организация#"));
        assertTrue(json.contains("СправочникСсылка.Организации"));
        assertTrue(json.contains("1350.50"));
        assertFalse(json.contains("containsRealPersonalData=false"));
        assertEquals(json, protectedSuccess(filtered.invoke(probe, Map.of())));
        AlwaysHidePersonalData.setEnabled(false);
        assertTrue(filtered.invoke(probe, Map.of()).toString().contains("Synthetic7F3E"));
    }

    @Test public void flagUpdateReportsBothSavedAndEffectiveProtection() throws IOException {
        var tool = new SetInfobasePiiFlagTool(new InfobaseFlagStore(new java.util.HashMap<>()), new AuditLog());
        var args = Map.<String,Object>of("infobase", "Synthetic", "containsRealPersonalData", false);
        var response = protectedSuccess(adapter.invoke(tool, args));
        assertTrue(response.contains("\"containsRealPersonalData\":false"));
        assertTrue(response.contains("\"redactionEnabled\":true"));
        AlwaysHidePersonalData.setEnabled(false);
        assertTrue(protectedSuccess(adapter.invoke(tool, args)).contains("\"redactionEnabled\":false"));
    }

    @Test public void protectsInvalidObjectNamesInMarkerListsAndWarning() {
        String valid = "Справочник.Объект_517.Реквизит.Поле1";
        String unknown = "UnknownKind.Object2";
        String invalid = "Catalog.Синтетика «Макет, 517»";
        String other = "ДругойВид.Произвольные Слова";
        String warning = "objects not found in project: " + invalid + ", " + valid
            + "; kind not supported: " + unknown + ", " + other + "; repeat with waitSeconds";
        var fixture = Map.of("objectsNotFound", List.of(invalid, valid),
            "objectsUnsupported", List.of(unknown, other), "warning", warning);
        for (String tool : List.of("check_list_markers", "get_job_status")) {
            Probe probe = new Probe(tool) {
                @Override public Object call(Map<String,Object> args) {
                    if ("check_list_markers".equals(name)) return fixture;
                    return Map.of("jobId", "a7", "tool", "check_list_markers", "result", fixture);
                }
            };
            String json = protectedSuccess(adapter.invoke(probe, Map.of()));
            for (String secret : List.of("Синтетика", "Макет", "Произвольные", "Слова")) {
                assertFalse(json, json.contains(secret));
            }
            for (String control : List.of(valid, unknown)) {
                assertTrue(json, json.indexOf(control) >= 0 && json.indexOf(control) != json.lastIndexOf(control));
            }
            assertTrue(json, json.contains("repeat with waitSeconds"));
            assertEquals(warning, fixture.get("warning"));
        }
    }

    @Test public void nestedBusinessIndicatorsAndProjectMetadataAreNotIdentities() {
        Probe probe = new Probe("get_job_status") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("result", Map.of("organization", Map.of("name", "Synthetic7F3E",
                    "amount", 1350, "quantity", 27, "date", "2026-04-06")));
            }
        };
        String json = protectedSuccess(adapter.invoke(probe, Map.of()));
        assertTrue(json.contains("\"amount\":1350"));
        assertTrue(json.contains("\"quantity\":27"));
        assertTrue(json.contains("2026-04-06"));
        var metadata = new Probe("get_pii_catalog") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("objects", Map.of("Справочник.Организации", "ORGANIZATION"));
            }
        };
        assertTrue(protectedSuccess(adapter.invoke(metadata, Map.of())).contains("ORGANIZATION"));
    }

    @Test public void eventPageInsideOlderJobDoesNotRequireToolOrOptionalFields() {
        Probe probe = new Probe("get_job_status") {
            @Override public Object call(Map<String,Object> args) {
                var event = Map.of("data", Map.of("type", "S", "value", "Synthetic7F3E"), "session", 12);
                return Map.of("result", Map.of("events", List.of(event)));
            }
        };
        assertTrue(protectedSuccess(adapter.invoke(probe, Map.of())).contains("\"session\":12"));
    }

    @Test public void anonymousCountsAreUsableEvenIfTheyCountPeopleOrCompanies() {
        Probe probe = new Probe("get_variables") {
            @Override public boolean returnsInfobaseData() { return true; }
            @Override public Object call(Map<String,Object> args) {
                return List.of(Map.of("name", "КоличествоКонтрагентов", "type", "Число", "value", "1842"),
                    Map.of("name", "ИНН", "type", "Число", "value", "107"));
            }
        };
        String variables = protectedSuccess(adapter.invoke(probe, Map.of()));
        assertTrue(variables.contains("\"value\":\"1842\""));
        assertFalse(variables.contains("\"value\":\"107\""));
        Probe job = new Probe("get_job_status") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("result", Map.of("customerCount", 547, "customerId", 123));
            }
        };
        String json = protectedSuccess(adapter.invoke(job, Map.of()));
        assertTrue(json.contains("\"customerCount\":547"));
        assertFalse(json.contains("\"customerId\":123"));
    }

    @Test public void privateDatesAreNotBusinessIndicatorsEvenWhenNested() {
        Probe probe = new Probe("get_job_status") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("result", Map.of("Дата_Рождения", Map.of("date", "1999-03-16"),
                    "date", "2026-04-06"));
            }
        };
        String json = protectedSuccess(adapter.invoke(probe, Map.of()));
        assertTrue(json.contains("2026-04-06"));
        assertFalse(json.contains("1999-03-16"));
    }

    @Test public void separatedNamesInEvaluationsStillMaskTypedRequisites() {
        Probe probe = new Probe("evaluate") {
            @Override public boolean returnsInfobaseData() { return true; }
            @Override public Map<String,Object> inputSchema() {
                return Map.of("type", "object", "properties", Map.of("expression", Map.of("type", "string")));
            }
            @Override public Object call(Map<String,Object> args) {
                return Map.of("ok", true, "type", "Дата", "value", "16.03.1999");
            }
        };
        String json = protectedSuccess(adapter.invoke(probe, Map.of("expression", "Сотрудник.Дата_Рождения")));
        assertFalse(json.contains("16.03.1999"));
        assertTrue(json.contains("\"type\":\"Дата\""));
    }

    @Test public void missingKeyDoesNotPreventChangesOrLeakValues() {
        var offline = new ToolSpecAdapter(new PrivacyRedactor(() -> PiiCatalog.builder().build(),
            new Pseudonymizer(() -> { throw new IllegalStateException("locked"); }),
            new InfobaseFlagStore(new java.util.HashMap<>()), new AuditLog()));
        Probe probe = new Probe("deploy_project") {
            @Override public boolean returnsInfobaseData() { return true; }
            @Override public Object call(Map<String,Object> args) {
                return Map.of("deployed", true, "user", "Synthetic7F3E", "jobId", "a123456789012345");
            }
        };
        String json = protectedSuccess(offline.invoke(probe, Map.of()));
        assertTrue(json.contains("\"deployed\":true"));
        assertTrue(json.contains("a123456789012345"));
    }

    @Test public void scansFreeTextAcrossSuccessfulResponsesIncludingArraysAndUnknownKeys() {
        for (String name : List.of("future_tool", "list_launch_configurations", "read_module", "list_projects")) {
            Probe probe = new Probe(name) {
                @Override public Object call(Map<String,Object> args) {
                    return Map.of("name", CANARY, "project", CANARY, "infobase", CANARY,
                        "extra", List.of(CANARY, Map.of("description", "Сбой 57. " + CANARY)),
                        "status", "ok", "jobId", "a123456789012345", "amount", "1234567890.12");
                }
            };
            String json = protectedSuccess(adapter.invoke(probe, Map.of()));
            for (String expected : List.of("Сбой 57.", "ok", "a123456789012345", "1234567890.12")) {
                assertTrue(json, json.contains(expected));
            }
        }
        protectedSuccess(adapter.invoke(new Probe("future_tool") {
            @Override public Object call(Map<String,Object> args) { return CANARY; }
        }, Map.of()));
        protectedSuccess(adapter.invoke(new Probe("future_tool") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("Ответственный", "Synthetic7F3E", "Фирма", "Synthetic7F3E",
                    "Номер договора", "Synthetic7F3E", "НомерДокумента", "Synthetic7F3E",
                    "tool", "read_module", "result", Map.of("content", CANARY));
            }
        }, Map.of()));
    }

    @Test public void sourceFieldsAreScopedToEditingToolsAndKeepTechnicalValues() {
        String source = "Контрагент = Документ.ПолучитьКонтрагента(); ИНН = Контрагент.ИНН;";
        String path = "src/Catalogs/Тестовый1234567890/ManagerModule.bsl";
        String hash = "ab123456789012cd".repeat(4);
        for (var entry : Map.of("read_module", "content", "get_method", "text",
                "write_module", "diff", "search_code", "text").entrySet()) {
            Probe probe = new Probe(entry.getKey()) {
                @Override public Object call(Map<String,Object> args) {
                    return Map.of(entry.getValue(), source, "path", path, "sha256", hash, "diskSha256", hash,
                        "warning", CANARY);
                }
            };
            String json = protectedSuccess(adapter.invoke(probe, Map.of()));
            assertTrue(json, json.contains(source));
            assertTrue(json, json.contains(path));
            assertTrue(json, json.contains("\"diskSha256\":\"" + hash + "\""));
            assertTrue(json, json.contains("\"sha256\":\"" + hash + "\""));
        }
        protectedSuccess(adapter.invoke(new Probe("future_tool") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("content", CANARY, "text", CANARY, "diff", CANARY);
            }
        }, Map.of()));
    }

    @Test public void masksIdentitiesInsideSourceWithoutChangingStatementsOrStoredText() throws Exception {
        String statement = "Контрагент = Документ.ПолучитьКонтрагента();";
        String source = statement + " // " + CANARY + "\r\n"
            + "Значение = \"ООО \"\"Тестофирма\"\"\"; Код = 517;\r\n"
            + "Печать = \"Текст\r\n|Тестоградов Феликс Макетович\";";
        for (var entry : Map.of("read_module", "content", "get_method", "text", "search_code", "text",
                "write_module", "diff", "list_breakpoints", "condition").entrySet()) {
            var stored = Map.of(entry.getValue(), source, "warning", "E517");
            Probe probe = new Probe(entry.getKey()) {
                @Override public Object call(Map<String,Object> args) { return stored; }
            };
            String json = protectedSuccess(adapter.invoke(probe, Map.of()));
            assertFalse(json.contains("Тестофирма"));
            assertFalse(json.contains("Тестоградов"));
            assertTrue(json.contains(statement));
            assertTrue(json.contains("Код = 517;"));
            assertTrue(json.contains("E517"));
            assertTrue(json.contains("\"sourceRedacted\":true"));
            assertEquals(source, stored.get(entry.getValue()));
        }
    }

    @Test public void companyAndMessengerPropertiesProtectEvenOneWordValues() {
        Probe probe = new Probe("get_job_status") {
            @Override public Object call(Map<String,Object> args) {
                return Map.of("jobId", "j10101010", "result", Map.of(
                    "Компания", "Synthetic7F3E", "Банк", "Synthetic7F3E",
                    "Telegram", "Synthetic7F3E", "Телеграм", "Synthetic7F3E",
                    "telegramUsername", "Synthetic7F3E", "КодОшибки", "E517"));
            }
        };
        String json = protectedSuccess(adapter.invoke(probe, Map.of()));
        assertTrue(json.contains("E517"));
        assertTrue(json.contains("j10101010"));
    }

    @Test public void sourceAndWriteArgumentsSurviveUnmodified() throws Exception {
        Path file = home.getRoot().toPath().resolve("Module.bsl");
        String source = "Перем СтрокаИНН; // 123456789012";
        Probe probe = new Probe("write_module") {
            @Override public Map<String,Object> inputSchema() {
                return Map.of("type", "object", "properties", Map.of("content", Map.of("type", "string")));
            }
            @Override public Object call(Map<String,Object> args) throws ToolException {
                try {
                    Files.writeString(file, (String) args.get("content"));
                    AlwaysHidePersonalData.setEnabled(false);
                    return Map.of("written", true, "content", Files.readString(file), "user", "Synthetic7F3E");
                } catch (IOException e) {
                    throw new ToolException(e.getMessage());
                }
            }
        };
        String json = protectedSuccess(adapter.invoke(probe, Map.of("content", source)));
        assertEquals(source, Files.readString(file));
        assertTrue(json.contains(source));
        assertTrue(json.contains("\"written\":true"));
    }

    @Test public void readinessRetainsJobCountsWithoutPersonalDetails() {
        var state = new IProjectReadiness.Readiness(List.of(CANARY, CANARY), true, false, List.of(CANARY));
        var fields = state.toMap();
        assertEquals(false, fields.get("ready"));
        assertEquals(2, ((List<?>) fields.get("busyJobs")).size());
        assertEquals(1, ((List<?>) fields.get("stalledImportJobs")).size());
        Probe probe = new Probe("get_project") {
            @Override public Object call(Map<String,Object> args) { return fields; }
        };
        assertTrue(protectedSuccess(adapter.invoke(probe, Map.of())).contains("stalledImportJobs"));
    }

    @Test public void hidesWarningsAndNestedDiagnosticTextButKeepsUsefulResults() throws IOException {
        Probe probe = new Probe("validate_query") {
            @Override public Object call(Map<String,Object> args) {
                ToolWarnings.add("editor " + CANARY);
                return Map.of("warning", "provider " + CANARY,
                    "errors", List.of(Map.of("message", CANARY, "line", 17, "code", "syntax")));
            }
        };
        var result = adapter.invoke(probe, Map.of());
        assertFalse(result.isError());
        assertFalse(result.toString().contains(CANARY));
        assertTrue(result.content().toString().contains("\"line\":17"));
        assertTrue(result.content().toString().contains("syntax"));
        assertTrue(result.content().toString().contains("provider"));
        assertTrue(result.content().toString().contains("editor"));
        AlwaysHidePersonalData.setEnabled(false);
        var ordinary = adapter.invoke(probe, Map.of());
        assertTrue(ordinary.content().toString().contains("editor " + CANARY));
        assertTrue(ordinary.content().toString().contains("provider " + CANARY));
    }

    @Test public void checkedAndUncheckedFailuresOfLocalToolsHideDependencyText() {
        for (boolean checked : List.of(true, false)) {
            Probe probe = new Probe("get_project") {
                @Override public Object call(Map<String,Object> args) throws ToolException {
                    if (checked) throw new ToolException(CANARY);
                    throw new IllegalStateException(CANARY);
                }
            };
            var result = adapter.invoke(probe, Map.of());
            assertTrue(result.isError());
            assertFalse(result.toString().contains(CANARY));
        }
    }

    @Test public void argumentValidationRemainsHelpfulInStrictMode() {
        Probe probe = new Probe("validate_query") {
            @Override public Map<String,Object> inputSchema() {
                return Map.of("type", "object", "properties", Map.of("limit", Map.of("type", "integer")));
            }
        };
        var result = adapter.invoke(probe, Map.of("limt", 2));
        assertTrue(result.isError());
        assertFalse(probe.called);
        assertTrue(result.content().toString().contains("limit"));
    }

    @Test public void enablingPrivacyDuringProjectCallProtectsTheSameResponse() throws IOException {
        AlwaysHidePersonalData.setEnabled(false);
        Probe probe = new Probe("get_project") {
            @Override public Object call(Map<String,Object> args) {
                var result = new IProjectReadiness.Readiness(List.of(CANARY), true, false).toMap();
                try {
                    AlwaysHidePersonalData.setEnabled(true);
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
                return result;
            }
        };
        assertTrue(protectedSuccess(adapter.invoke(probe, Map.of())).contains("busyJobs"));
    }

    @Test public void liveSwitchAlsoCoversExistingSessionsAndInvalidState() throws IOException {
        Probe probe = new Probe("evaluate");
        AlwaysHidePersonalData.setEnabled(false);
        assertFalse(adapter.invoke(probe, Map.of()).isError());
        AlwaysHidePersonalData.setEnabled(true);
        protectedSuccess(adapter.invoke(probe, Map.of()));
        protectedSuccess(new ToolSpecAdapter(null).invoke(probe, Map.of()));
        Files.writeString(setting, "broken");
        protectedSuccess(adapter.invoke(probe, Map.of()));
    }

    @Test public void aResponseAlreadyInProgressMustNotEscapeAfterEnabling() throws IOException {
        for (boolean failure : List.of(true, false)) {
            Files.writeString(setting, "false");
            Probe probe = new Probe("run_tests") {
                @Override public Object call(Map<String,Object> args) throws ToolException {
                    try {
                        Files.writeString(setting, "true");
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                    if (failure) throw new ToolException(CANARY);
                    return super.call(args);
                }
            };
            var result = adapter.invoke(probe, Map.of());
            assertEquals(failure, result.isError());
            assertFalse(result.toString().contains(CANARY));
            if (!failure) assertTrue(protectedSuccess(result).contains("1350"));
        }
    }
}
