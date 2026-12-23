package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.debug.core.model.IBslStackFrame;
import com._1c.g5.v8.dt.debug.core.model.IRuntimeDebugClientTarget;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.version.IRuntimeVersionSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.InfobaseTextToolException;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.core.jobs.StepStatus;
import ru.fedukhin.edt.mcp.core.privacy.AlwaysHidePersonalData;
import ru.fedukhin.edt.mcp.core.privacy.AuditLog;
import ru.fedukhin.edt.mcp.core.privacy.InfobaseFlagStore;
import ru.fedukhin.edt.mcp.core.privacy.PiiCatalog;
import ru.fedukhin.edt.mcp.core.privacy.PrivacyRedactor;
import ru.fedukhin.edt.mcp.core.privacy.Pseudonymizer;
import ru.fedukhin.edt.mcp.tools.client.ListLaunchConfigurationsTool;
import ru.fedukhin.edt.mcp.tools.client.internal.InfobaseLookup;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchConfigService;
import ru.fedukhin.edt.mcp.tools.debug.EvaluateTool;
import ru.fedukhin.edt.mcp.tools.debug.GetVariablesTool;
import ru.fedukhin.edt.mcp.tools.debug.internal.DebugSession;
import ru.fedukhin.edt.mcp.tools.debug.internal.DebugSessionRegistry;
import ru.fedukhin.edt.mcp.tools.debug.internal.EvalOutcome;
import ru.fedukhin.edt.mcp.tools.debug.internal.EvaluationService;
import ru.fedukhin.edt.mcp.tools.debug.internal.VariableDto;
import ru.fedukhin.edt.mcp.tools.edt.jobs.GetJobStatusTool;
import ru.fedukhin.edt.mcp.tools.edt.jobs.ListJobsTool;
import ru.fedukhin.edt.mcp.tools.edt.workspace.GetProjectTool;
import ru.fedukhin.edt.mcp.tools.eventlog.QueryEventLogTool;
import ru.fedukhin.edt.mcp.tools.infobase.DeployProjectTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseDeployer;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.quality.CheckListMarkersTool;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;

/** Контракт действующего обработчика MCP. Все значения, проекты и задания созданы в тесте. */
public class StrictPrivacyBoundaryTest {
    private static final String PERSON = "Макетов Аркадий Примерович";
    private static final String COMPANY = "ООО «Тестовектор»";
    private static final String PARTY = "АО «Демоконтур»";
    private static final String INN = "7700000012";
    private static final String USER_UUID = "abcdef01-0000-4000-8000-ab12cd34ef56";
    private static final String BIRTH_DATE = "01.02.1998";
    private static final String PROJECT = "Fixture";
    private static final ObjectMapper JSON = new ObjectMapper();
    private enum Diagnosis { IMPORT_FAILURE }

    @Rule public TemporaryFolder home = new TemporaryFolder();
    private String previous;
    private ToolSpecAdapter adapter;

    @Before public void setUp() throws IOException {
        previous = System.getProperty(McpHome.SYS_PROP);
        System.setProperty(McpHome.SYS_PROP, home.getRoot().getAbsolutePath());
        AlwaysHidePersonalData.setEnabled(true);
        adapter = new ToolSpecAdapter(new PrivacyRedactor(() -> PiiCatalog.builder().build(),
            new Pseudonymizer(new byte[32]), new InfobaseFlagStore(new HashMap<>()), new AuditLog()));
    }

    @After public void restore() {
        if (previous == null) System.clearProperty(McpHome.SYS_PROP);
        else System.setProperty(McpHome.SYS_PROP, previous);
    }

    private McpSchema.CallToolResult call(IMcpTool tool, Map<String, Object> args) {
        return adapter.adapt(tool).callHandler().apply(null, new McpSchema.CallToolRequest(tool.name(), args));
    }

    private static String text(McpSchema.CallToolResult response) {
        return ((McpSchema.TextContent) response.content().get(0)).text();
    }

    private static JsonNode protectedResult(McpSchema.CallToolResult response) throws IOException {
        assertFalse(text(response), response.isError());
        assertNoFixtureValues(response);
        return JSON.readTree(text(response));
    }

    private static void assertNoFixtureValues(McpSchema.CallToolResult response) {
        // Раздельно проверяем части ФИО и названия без юрформы, чтобы заметить неполное скрытие.
        for (String value : List.of("Макетов", "Аркадий", "Примерович", "Тестовектор", "Демоконтур",
                INN, USER_UUID, BIRTH_DATE)) {
            assertFalse("Синтетическое значение в content: " + value, response.content().toString().contains(value));
            assertFalse("Синтетическое значение в structuredContent: " + value,
                String.valueOf(response.structuredContent()).contains(value));
        }
    }

    /** Изолированный кадр отладчика. Никакого подключения к процессу 1С. */
    private final class DebugFixture {
        final UUID id = UUID.randomUUID();
        final DebugSessionRegistry registry = mock(DebugSessionRegistry.class);
        final EvaluationService service = mock(EvaluationService.class);
        final IBslStackFrame frame = mock(IBslStackFrame.class);
        final IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);

        DebugFixture() throws Exception {
            var session = mock(DebugSession.class);
            when(registry.require(id)).thenReturn(session);
            when(registry.get(id)).thenReturn(Optional.of(session));
            when(session.infobase()).thenReturn("Demo");
            when(session.findFrame("0")).thenReturn(frame);
            when(session.target()).thenReturn(target);
        }

        JsonNode evaluate(String expression, EvalOutcome outcome) throws Exception {
            when(service.evaluate(eq(target), eq(frame), eq(expression), anyInt())).thenReturn(outcome);
            return protectedResult(call(new EvaluateTool(registry, service),
                Map.of("debugSessionId", id.toString(), "frameId", "0", "expression", expression)));
        }
    }

    @Test public void variablesKeepAmountsAndDocumentDatesButMaskReferencesAndBirthDates() throws Exception {
        var debug = new DebugFixture();
        var variables = List.of(
            new VariableDto("Сумма", "Число", "1250.75"),
            new VariableDto("ДатаДокумента", "Дата", "06.04.2026 12:00:00"),
            new VariableDto("Владелец", "СправочникСсылка.ФизическиеЛица", PERSON),
            new VariableDto("Получатель", "СправочникСсылка.Организации", COMPANY),
            new VariableDto("Поставщик", "СправочникСсылка.Контрагенты", "Демоконтур"),
            new VariableDto("ИНН", "Строка", INN),
            new VariableDto("ДатаРождения", "Дата", BIRTH_DATE + " 00:00:00"));
        when(debug.service.readVariables(eq(debug.target), eq(debug.frame), anyInt())).thenReturn(variables);
        var rows = protectedResult(call(new GetVariablesTool(debug.registry, debug.service),
            Map.of("debugSessionId", debug.id.toString(), "frameId", "0")));
        assertEquals(variables.size(), rows.size());
        assertEquals("1250.75", rows.at("/0/value").asText());
        assertEquals("06.04.2026 12:00:00", rows.at("/1/value").asText());
        for (int i = 0; i < variables.size(); i++) {
            assertEquals(variables.get(i).name(), rows.get(i).path("name").asText());
            assertEquals(variables.get(i).type(), rows.get(i).path("type").asText());
            assertFalse(rows.get(i).path("value").asText("").isBlank());
        }
    }

    @Test public void evaluationReturnsBusinessValuesTypesAndDiagnosticContext() throws Exception {
        var debug = new DebugFixture();
        var amount = debug.evaluate("Документ.СуммаДокумента", EvalOutcome.success("1250.75", "Число"));
        assertTrue(amount.path("ok").booleanValue());
        assertEquals("Число", amount.path("type").asText());
        assertEquals("1250.75", amount.path("value").asText());
        var date = debug.evaluate("Документ.Дата", EvalOutcome.success("06.04.2026 12:00:00", "Дата"));
        assertEquals("06.04.2026 12:00:00", date.path("value").asText());
        var birth = debug.evaluate("Владелец.ДатаРождения", EvalOutcome.success(BIRTH_DATE + " 00:00:00", "Дата"));
        assertEquals("Дата", birth.path("type").asText());
        assertFalse(birth.path("value").asText("").isBlank());
        var party = debug.evaluate("Документ.Контрагент",
            EvalOutcome.success("Демоконтур", "СправочникСсылка.Контрагенты"));
        assertTrue(party.path("ok").booleanValue());
        assertEquals("СправочникСсылка.Контрагенты", party.path("type").asText());
        assertFalse(party.path("value").asText("").isBlank());
        var failure = debug.evaluate("Документ.Реквизит", EvalOutcome.failure(
            "Поле объекта не обнаружено (Реквизит), строка 17. Организация: " + COMPANY + ", ФИО: " + PERSON));
        assertFalse(failure.path("ok").asBoolean(true));
        assertTrue(failure.path("error").asText().contains("Поле объекта не обнаружено (Реквизит), строка 17"));
    }

    @Test public void numericDocumentAmountWithTenIntegerDigitsIsNotATaxId() throws Exception {
        var debug = new DebugFixture();
        var result = debug.evaluate("Документ.СуммаДокумента", EvalOutcome.success("1234567890.75", "Число"));
        assertEquals("1234567890.75", result.path("value").asText());
    }

    @Test public void launchProfilesKeepNamesAndIdsWhileMaskingUser() throws Exception {
        var profile = mock(ILaunchConfiguration.class);
        var application = UUID.fromString("1234abcd-0000-4000-8000-123456789012");
        when(profile.getName()).thenReturn("Тестовый клиент (расширение)");
        when(profile.getAttribute(anyString(), anyString())).thenAnswer(inv -> inv.getArgument(1));
        when(profile.getAttribute(LaunchConfigService.ATTR_PROJECT_NAME, "")).thenReturn(PROJECT);
        when(profile.getAttribute(LaunchConfigService.ATTR_APPLICATION_ID, "")).thenReturn(application.toString());
        when(profile.getAttribute(LaunchConfigService.ATTR_LAUNCH_USER_NAME, "")).thenReturn(PERSON);
        when(profile.getAttribute(LaunchConfigService.ATTR_CLIENT_TYPE, "")).thenReturn("componentTypes.ThinClient");
        when(profile.getAttribute(LaunchConfigService.ATTR_RUNTIME_INSTALLATION, "")).thenReturn("EnterprisePlatform=8.3.27");
        var ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        var lookup = mock(InfobaseLookup.class);
        when(lookup.findByUuid(application)).thenReturn(Optional.of(ref));
        var service = mock(LaunchConfigService.class);
        when(service.list()).thenReturn(List.of(profile));
        var result = protectedResult(call(new ListLaunchConfigurationsTool(service, lookup), Map.of("project", PROJECT)));
        var row = result.at("/configurations/0");
        assertEquals("Тестовый клиент (расширение)", row.path("name").asText());
        assertEquals(PROJECT, row.path("project").asText());
        assertEquals("Demo", row.path("infobase").asText());
        assertEquals("thin", row.path("clientType").asText());
        assertEquals("8.3.27", row.path("runtimeInstallation").asText());
        assertEquals(application.toString(), row.path("applicationId").asText());
        assertFalse(row.path("user").asText("").isBlank());
    }

    private static GetProjectTool project(IV8ProjectManager manager, IProject project,
            IProjectReadiness readiness) {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject(PROJECT)).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        return new GetProjectTool(() -> root, manager, mock(IRuntimeVersionSupport.class),
            mock(IConfigurationProvider.class), readiness);
    }

    @Test public void missingProjectEchoProtectsOnlyIdentifyingNames() throws IOException {
        var root = mock(IWorkspaceRoot.class);
        var missing = mock(IProject.class);
        when(root.getProject(anyString())).thenReturn(missing);
        var tool = new GetProjectTool(() -> root, mock(IV8ProjectManager.class), mock(IRuntimeVersionSupport.class),
            mock(IConfigurationProvider.class), mock(IProjectReadiness.class));
        for (String name : List.of("Тестоградов Феликс Макетович", "maket.517@example.invalid")) {
            var args = Map.<String, Object>of("name", name);
            AlwaysHidePersonalData.setEnabled(false);
            assertEquals(name, JSON.readTree(text(call(tool, args))).path("name").asText());
            AlwaysHidePersonalData.setEnabled(true);
            var result = protectedResult(call(tool, args));
            assertFalse(result.path("exists").asBoolean(true));
            assertTrue(result.path("name").asText().startsWith("[скрыто:"));
            assertEquals(name, args.get("name"));
        }
        assertEquals(PROJECT, protectedResult(call(tool, Map.of("name", PROJECT))).path("name").asText());
    }

    @Test public void projectReadinessKeepsTechnicalPartsOfJobTitles() throws IOException {
        GetProjectTool tool = project(mock(IV8ProjectManager.class), mock(IProject.class),
            name -> new IProjectReadiness.Readiness(
                List.of("Импорт проекта 7. Организация: " + COMPANY + ", ФИО: " + PERSON, "Проверка модели"),
                true, false, List.of("Сборка 3. Контрагент: " + PARTY)));
        var args = Map.<String, Object>of("name", PROJECT);
        AlwaysHidePersonalData.setEnabled(false);
        var ordinary = call(tool, args);
        assertFalse(ordinary.isError());
        assertTrue(ordinary.content().toString().contains(COMPANY));
        assertTrue(ordinary.content().toString().contains(PARTY));

        AlwaysHidePersonalData.setEnabled(true);
        var strict = protectedResult(call(tool, args));
        assertTrue(strict.path("ready").isBoolean());
        assertFalse(strict.path("ready").booleanValue());
        assertTrue(strict.at("/busyJobs/0").asText().contains("Импорт проекта 7"));
        assertEquals("Проверка модели", strict.at("/busyJobs/1").asText());
        assertTrue(strict.at("/stalledImportJobs/0").asText().contains("Сборка 3"));
    }

    @Test public void wrappedDatabaseFailureKeepsProjectAndErrorCode() {
        var manager = mock(IV8ProjectManager.class);
        var project = mock(IProject.class);
        var detail = new InfobaseTextToolException("Ошибка источника E42. Контрагент: ", PARTY);
        when(manager.getProject(project)).thenThrow(new IllegalStateException("Ошибка EDT", detail));
        var tool = project(manager, project, name -> new IProjectReadiness.Readiness(List.of(), true, false));
        var result = call(tool, Map.of("name", PROJECT));
        assertTrue(result.isError());
        assertTrue(text(result).contains(PROJECT));
        assertTrue(text(result).contains("E42"));
        assertNoFixtureValues(result);
    }

    @Test public void markedDatabaseTextInProjectErrorKeepsStructuredDiagnosis() {
        // Имитация ошибки зависимости. Сама операция над метаданными не помечена как возвращающая данные ИБ.
        IMcpTool tool = new IMcpTool() {
            @Override public String name() { return "validate_query"; }
            @Override public String description() { return "synthetic validation"; }
            @Override public Map<String,Object> inputSchema() { return Map.of("type", "object"); }
            @Override public Object call(Map<String,Object> args) throws ToolException {
                throw new InfobaseTextToolException("Ошибка загрузки E17. ФИО: ", PERSON,
                    ", Организация: ", COMPANY, ", Контрагент: ", PARTY, ", ИНН: ", INN)
                    .withDiagnosis(Diagnosis.IMPORT_FAILURE);
            }
        };
        var result = call(tool, Map.of());
        assertTrue(result.isError());
        assertNoFixtureValues(result);
        assertTrue(text(result).contains("E17"));
        assertTrue(text(result).contains("import_failure"));
        var details = (Map<?, ?>) result.structuredContent();
        assertNotNull(details);
        assertEquals("import_failure", details.get("diagnosis"));
        assertTrue(String.valueOf(details.get("message")).contains("E17"));
    }

    @Test public void missingJobErrorKeepsIdAndRecoveryHint() {
        var jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        var result = call(new GetJobStatusTool(() -> jobs), Map.of("jobId", "j11111111", "waitSeconds", 0));
        assertTrue(result.isError());
        assertTrue(text(result).contains("j11111111"));
        assertTrue(text(result).contains("не найдено"));
        assertTrue(text(result).contains("list_jobs"));
    }

    @Test public void enablingPrivacyProtectsAlreadyCompletedJobInExistingHandler() throws IOException {
        // Дробная часть времени совпадает с форматом БИК. Сохраняем дату и наносекунды.
        Clock clock = Clock.fixed(Instant.parse("2026-12-22T16:48:21.049462600Z"), ZoneOffset.UTC);
        var jobs = new McpJobs(JobLauncher.synchronous(), clock);
        AlwaysHidePersonalData.setEnabled(false);
        var job = jobs.start("deploy_project", "Обновление 7. Организация: " + COMPANY, null, ctx -> {
            ctx.put("project", PROJECT);
            ctx.put("deployed", true);
            ctx.put("durationMs", 4321L);
            ctx.put("warning", "Синхронизация завершена. ФИО: " + PERSON);
            ctx.record("deploy-result", StepStatus.WARNING,
                "Проверено 8 объектов. Контрагент: " + PARTY + ", ИНН: " + INN);
        }, null);
        var spec = adapter.adapt(new GetJobStatusTool(() -> jobs));
        var request = new McpSchema.CallToolRequest("get_job_status", Map.of("jobId", job.id(), "waitSeconds", 0));
        var ordinary = spec.callHandler().apply(null, request);
        assertFalse(ordinary.isError());
        assertTrue(text(ordinary).contains(PARTY));
        assertTrue(text(ordinary).contains(PERSON));
        assertTrue(text(ordinary).contains(COMPANY));
        AlwaysHidePersonalData.setEnabled(true);
        var strict = protectedResult(spec.callHandler().apply(null, request));
        assertEquals(job.id(), strict.path("jobId").asText());
        assertEquals(job.startedAt().toString(), strict.path("startedAt").asText());
        assertEquals(job.finishedAt().toString(), strict.path("finishedAt").asText());
        assertEquals("deploy_project", strict.path("tool").asText());
        assertEquals("SUCCEEDED", strict.path("status").asText());
        assertTrue(strict.path("title").asText().contains("Обновление 7"));
        assertEquals(PROJECT, strict.at("/result/project").asText());
        assertTrue(strict.at("/result/deployed").booleanValue());
        assertEquals(4321L, strict.at("/result/durationMs").longValue());
        assertTrue(strict.at("/result/warning").asText().contains("Синхронизация завершена"));
        assertEquals("deploy-result", strict.at("/steps/0/name").asText());
        assertTrue(strict.at("/steps/0/message").asText().contains("Проверено 8 объектов"));
        var list = protectedResult(call(new ListJobsTool(() -> jobs), Map.of()));
        assertEquals(job.id(), list.at("/jobs/0/jobId").asText());
        assertEquals("SUCCEEDED", list.at("/jobs/0/status").asText());
        assertTrue(list.at("/jobs/0/title").asText().contains("Обновление 7"));
    }

    @Test public void markerPageKeepsTechnicalMessagesAndLocations() throws Exception {
        var root = mock(IWorkspaceRoot.class);
        var project = mock(IProject.class);
        when(root.getProject(PROJECT)).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        var marker = new CheckMarker("u", PROJECT, "src/X.bsl", 27, "error", "BslEditor", "edt",
            "Не определён метод РассчитатьИтог. ФИО: " + PERSON + ", Организация: " + COMPANY, null);
        var reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
            new MarkerReader.Result(List.of(marker), 0, 1, List.of(),
                List.of("Обработано 4 модуля. Контрагент: " + PARTY)));
        var tool = new CheckListMarkersTool(() -> root, reader);
        var args = Map.<String, Object>of("project", PROJECT);
        AlwaysHidePersonalData.setEnabled(false);
        var ordinary = call(tool, args);
        assertTrue(ordinary.content().toString().contains(PERSON));
        assertTrue(ordinary.content().toString().contains(PARTY));
        AlwaysHidePersonalData.setEnabled(true);
        var strict = protectedResult(call(tool, args));
        assertEquals(27, strict.at("/markers/0/line").intValue());
        assertEquals("src/X.bsl", strict.at("/markers/0/path").asText());
        assertTrue(strict.at("/markers/0/message").asText().contains("Не определён метод РассчитатьИтог"));
        assertTrue(strict.path("warning").asText().contains("Обработано 4 модуля"));
    }

    @Test public void eventLogReaderKeepsEventsAndTechnicalComments() throws IOException {
        var dir = home.newFolder("1Cv8Log").toPath();
        String header = "1CV8LOG(ver 2.0)\nuuid\n\n";
        Files.writeString(dir.resolve("1Cv8.lgf"), header + "{1," + USER_UUID + ",\"" + PERSON + "\",1},\n"
            + "{2,\"test\",1},\n{3,\"1CV8C\",6},\n{4,\"_$Data$_.Update\",13},\n{6,\"test\",1},\n{7,1560,1}\n");
        Files.writeString(dir.resolve("20260406000000.lgp"), header
            + "{20260406120000,N,{0,0},1,1,6,123,13,I,\"Проведено 12 документов. Организация: " + COMPANY
            + ", ИНН: " + INN + "; КПП 001201001, договор № ТСТ-517/26 от 23.12.2026; сумма 1234567890.12"
            + "\",0,{\"S\",\"" + PERSON + "\"},\"" + PARTY + "\",1,1,0,1,0,{0}},\n"
            + "{20260406120001,N,{0,0},1,1,6,124,13,I,\"Проверка завершена за 37 мс\",0,{\"B\",0},"
            + "\"\",1,1,0,1,0,{0}}\n");
        var tool = new QueryEventLogTool(null);
        var args = Map.<String, Object>of("logDir", dir.toString(), "waitForEvent", false);
        AlwaysHidePersonalData.setEnabled(false);
        var ordinary = call(tool, args);
        assertFalse(ordinary.isError());
        var first = JSON.readTree(text(ordinary)).at("/events/0");
        assertTrue(first.path("comment").asText().contains(COMPANY));
        assertTrue(first.path("comment").asText().contains("КПП 001201001, договор № ТСТ-517/26"));
        assertEquals(PARTY, first.path("dataPresentation").asText());
        assertEquals(PERSON, first.at("/data/value").asText());
        assertEquals(USER_UUID, first.path("userUuid").asText());
        AlwaysHidePersonalData.setEnabled(true);
        var strict = protectedResult(call(tool, args));
        assertEquals(2, strict.path("returned").intValue());
        assertEquals(2, strict.path("events").size());
        assertEquals("2026-04-06T12:00:00", strict.at("/events/0/date").asText());
        assertEquals("S", strict.at("/events/0/data/type").asText());
        assertEquals("B", strict.at("/events/1/data/type").asText());
        assertEquals("0", strict.at("/events/1/data/value").asText());
        assertEquals("_$Data$_.Update", strict.at("/events/0/event").asText());
        assertEquals(123, strict.at("/events/0/connectionId").intValue());
        String comment = strict.at("/events/0/comment").asText();
        assertTrue(comment.contains("Проведено 12 документов"));
        assertFalse(comment.contains("001201001"));
        assertFalse(comment.contains("ТСТ-517"));
        assertTrue(comment.contains("от 23.12.2026; сумма 1234567890.12"));
        assertEquals("Проверка завершена за 37 мс", strict.at("/events/1/comment").asText());
    }

    @Test public void eventLogUsesCounterpartyMetadataEvenWhenPresentationIsEmpty() throws IOException {
        var dir = home.newFolder("1Cv8Log").toPath();
        String header = "1CV8LOG(ver 2.0)\nuuid\n\n";
        Files.writeString(dir.resolve("1Cv8.lgf"), header + "{4,\"Обмен.Загрузка\",13},\n"
            + "{5,1122abcd-0000-4000-8000-000000000001,\"Справочник.Контрагенты\",2}\n");
        Files.writeString(dir.resolve("20260406000000.lgp"), header
            + "{20260406120000,N,{0,0},0,0,0,123,13,I,\"Обновлено 5 записей\",2,{\"S\",\"Демоконтур\"},"
            + "\"\",0,0,0,1,0,{0}}\n");
        var tool = new QueryEventLogTool(null);
        var args = Map.<String, Object>of("logDir", dir.toString(), "waitForEvent", false);
        AlwaysHidePersonalData.setEnabled(false);
        var ordinary = JSON.readTree(text(call(tool, args))).at("/events/0");
        assertEquals("Демоконтур", ordinary.at("/data/value").asText());
        assertFalse(ordinary.has("dataPresentation"));
        AlwaysHidePersonalData.setEnabled(true);
        var row = protectedResult(call(tool, args)).at("/events/0");
        assertEquals("Справочник.Контрагенты", row.path("metadata").asText());
        assertEquals("Обновлено 5 записей", row.path("comment").asText());
        assertEquals("S", row.at("/data/type").asText());
        assertFalse(row.at("/data/value").asText("").isBlank());
    }

    @Test public void deploymentReturnsItsResultWithPrivacyEnabled() throws Exception {
        // Внешний вызов EDT заменён заглушкой. Обработчик MCP, инструмент и очередь заданий настоящие.
        var jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());
        var runner = new InfobaseJobs(() -> jobs, Duration.ofMillis(300));
        var project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        var root = mock(IWorkspaceRoot.class);
        when(root.getProject(PROJECT)).thenReturn(project);
        var ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        var registry = mock(InfobaseRegistry.class);
        when(registry.unique("Demo")).thenReturn(ref);
        var deployer = mock(InfobaseDeployer.class);
        when(deployer.deploy(eq(project), eq(ref), eq(DeployMode.INCREMENTAL), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 1234L));
        var tool = new DeployProjectTool(() -> root, registry, deployer, runner);
        var result = protectedResult(call(tool, Map.of("project", PROJECT, "infobase", "Demo")));
        assertEquals(PROJECT, result.path("project").asText());
        assertEquals("Demo", result.path("infobase").asText());
        assertTrue(result.path("deployed").booleanValue());
        assertEquals(1234L, result.path("durationMs").longValue());
    }
}
