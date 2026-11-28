package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.internal.protocol.ToolSpecAdapter;
import ru.fedukhin.edt.mcp.core.jobs.JobLauncher;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.core.privacy.AuditLog;
import ru.fedukhin.edt.mcp.core.privacy.InfobaseFlagStore;
import ru.fedukhin.edt.mcp.core.privacy.PiiCatalog;
import ru.fedukhin.edt.mcp.core.privacy.PrivacyRedactor;
import ru.fedukhin.edt.mcp.core.privacy.Pseudonymizer;
import ru.fedukhin.edt.mcp.tools.edt.jobs.GetJobStatusTool;
import ru.fedukhin.edt.mcp.tools.infobase.DeployProjectTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseDeployer;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseJobs;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

/**
 * Отказ деплоя несёт корень цепочки и getIssues: реструктуризация с уникальным индексом выносит значения
 * базы ({@code DETAIL: Key (...)=(...)}), поэтому инструмент идёт через слой обезличивания.
 */
public class DeployProjectPrivacyTest {

    private static final String DETAIL = "deploy failed (UNKNOWN): ERROR: duplicate key value violates unique "
        + "constraint \"_reference10_idx\"\n  DETAIL: Key (_fld11, _fld12)=(Иванов Иван Иванович, 7707083893) already exists.";
    private static final String DETAIL_RU = "deploy failed (UNKNOWN): ОШИБКА: повторяющееся значение ключа\n"
        + "ПОДРОБНОСТИ:  Ключ \"(_fld11, _fld12)=(Петров Пётр, ООО Ромашка)\" уже существует.\nследующая строка";

    private final Map<String, Boolean> flags = new HashMap<>();
    private final InfobaseDeployer deployer = mock(InfobaseDeployer.class);
    private final McpJobs jobs = new McpJobs(JobLauncher.synchronous(), Clock.systemUTC());

    private DeployProjectTool tool() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        var manager = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager.class);
        var ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn("Demo");
        org.mockito.Mockito.doReturn(java.util.List.of(ref)).when(manager).getAll();
        var registry = new InfobaseRegistry(manager, null);
        return new DeployProjectTool(() -> root, registry, deployer, new InfobaseJobs(() -> jobs, Duration.ofMillis(300)));
    }

    private ToolSpecAdapter adapter() {
        PrivacyRedactor redactor = new PrivacyRedactor(() -> PiiCatalog.builder().build(),
            new Pseudonymizer("k".getBytes(StandardCharsets.UTF_8)), new InfobaseFlagStore(flags), new AuditLog());
        return new ToolSpecAdapter(redactor);
    }

    private McpSchema.CallToolResult invoke(Map<String, Object> args) {
        return adapter().invoke(tool(), args);
    }

    /** Итог деплоя через задание: ответ {@code get_job_status} от того же адаптера, что и у клиента. */
    private String polled() {
        String id = jobs.list().get(0).id();
        return text(adapter().invoke(new GetJobStatusTool(() -> jobs), Map.of("jobId", id, "waitSeconds", 0)));
    }

    private static String text(McpSchema.CallToolResult res) {
        return ((McpSchema.TextContent) res.content().get(0)).text();
    }

    @Test
    public void declaresInfobaseDataAndKeyFromDeclaredArgument() {
        DeployProjectTool t = tool();
        assertTrue(t.returnsInfobaseData());
        assertEquals("Demo", t.privacyInfobaseKey(Map.of("infobase", "Demo")));
        assertNull(t.privacyInfobaseKey(Map.of()));
        assertNull(t.privacyInfobaseKey(null));
        assertNull("посторонний аргумент ключом не становится", t.privacyInfobaseKey(Map.of("name", "Safe")));
        @SuppressWarnings("unchecked")
        Map<String, Object> props = (Map<String, Object>) t.inputSchema().get("properties");
        assertTrue("аргумент ключа объявлен в схеме", props.containsKey("infobase"));
    }

    @Test
    public void detailValues_maskedInError_fieldNamesStay() throws Exception {
        when(deployer.deploy(any(), any(), any(DeployMode.class), any()))
            .thenThrow(new ToolException(DETAIL));

        String out = text(invoke(Map.of("project", "MyConf", "infobase", "Demo")));

        assertFalse(out, out.contains("Иванов"));
        assertFalse(out, out.contains("7707083893"));
        assertTrue("имена полей нужны для диагностики: " + out, out.contains("_fld11, _fld12"));
        assertTrue(out, out.contains("duplicate key"));
    }

    @Test
    public void detailValues_russianPostgres_masked() throws Exception {
        when(deployer.deploy(any(), any(), any(DeployMode.class), any()))
            .thenThrow(new ToolException(DETAIL_RU));

        String out = text(invoke(Map.of("project", "MyConf", "infobase", "Demo")));

        assertFalse(out, out.contains("Петров"));
        assertFalse(out, out.contains("Ромашка"));
        assertTrue(out, out.contains("_fld11"));
        assertTrue("скрывается до конца строки, не дальше: " + out, out.contains("следующая строка"));
    }

    @Test
    public void warningsInResult_gotRegexNet() throws Exception {
        when(deployer.deploy(any(), any(), any(DeployMode.class), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L, List.of(), List.of(),
                List.of("модель: сбой у абонента +7 912 345-67-89")));

        String out = text(invoke(Map.of("project", "MyConf", "infobase", "Demo")));

        assertFalse(out, out.contains("345-67-89"));
    }

    /** Флаг снят по имени базы: успешный ответ не трогаем (ключ берётся из объявленного аргумента). */
    @Test
    public void flagOff_resultUntouched() throws Exception {
        flags.put("Demo", false);
        when(deployer.deploy(any(), any(), any(DeployMode.class), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L, List.of(), List.of(),
                List.of("модель: сбой у абонента +7 912 345-67-89")));

        String out = text(invoke(Map.of("project", "MyConf", "infobase", "Demo")));

        assertTrue(out, out.contains("345-67-89"));
    }

    /**
     * T11: долгий деплой отвечает jobId, итог забирается get_job_status. Он не знает базу и обезличивает всегда:
     * снятый флаг базы деплоя значений в ошибке не открывает, ни в {@code error}, ни в {@code steps[].message}.
     */
    @Test
    public void polledFailure_detailMasked_evenWithFlagOff() throws Exception {
        flags.put("Demo", false);
        when(deployer.deploy(any(), any(), any(DeployMode.class), any())).thenThrow(new ToolException(DETAIL));

        invoke(Map.of("project", "MyConf", "infobase", "Demo"));
        String out = polled();

        assertTrue("это ответ по заданию: " + out, out.contains("FAILED"));
        assertFalse(out, out.contains("Иванов"));
        assertFalse(out, out.contains("7707083893"));
        assertTrue("имена полей нужны для диагностики: " + out, out.contains("_fld11, _fld12"));
    }

    @Test
    public void polledResult_warningMasked_evenWithFlagOff() throws Exception {
        flags.put("Demo", false);
        when(deployer.deploy(any(), any(), any(DeployMode.class), any()))
            .thenReturn(new InfobaseDeployer.DeployResult(true, 30_000L, List.of(), List.of(),
                List.of("модель: сбой у абонента +7 912 345-67-89")));

        invoke(Map.of("project", "MyConf", "infobase", "Demo"));
        String out = polled();

        assertTrue("это итог деплоя: " + out, out.contains("\"deployed\":true"));
        assertFalse(out, out.contains("345-67-89"));
    }

    /** Сообщение шага с ошибкой идёт тем же путём, что и error. */
    @Test
    public void polledStepMessage_russianDetailMasked() throws Exception {
        when(deployer.deploy(any(), any(), any(DeployMode.class), any())).thenThrow(new ToolException(DETAIL_RU));

        String direct = text(invoke(Map.of("project", "MyConf", "infobase", "Demo")));
        String out = polled();

        assertFalse(direct, direct.contains("Петров"));
        assertTrue("шаг деплоя есть в ответе: " + out, out.contains("\"name\":\"deploy\""));
        assertFalse(out, out.contains("Петров"));
        assertFalse(out, out.contains("Ромашка"));
    }
}
