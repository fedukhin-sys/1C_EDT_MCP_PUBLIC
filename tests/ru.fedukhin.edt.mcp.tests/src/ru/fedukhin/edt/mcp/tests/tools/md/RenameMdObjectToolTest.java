package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.RenameMdObjectTool;
import ru.fedukhin.edt.mcp.tools.md.DeleteMdObjectTool;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringRequest;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringTextAudit;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringWorkflow;

public class RenameMdObjectToolTest {
    private final MdRefactoringWorkflow.Backend backend = mock(MdRefactoringWorkflow.Backend.class);
    private final MdRefactoringWorkflow workflow = new MdRefactoringWorkflow(backend);
    private final RenameMdObjectTool rename = new RenameMdObjectTool(workflow);
    private final DeleteMdObjectTool delete = new DeleteMdObjectTool(workflow);
    private final MdRefactoringRequest request = new MdRefactoringRequest("Demo", "Catalog.Old", "New");
    private final Map<String, Object> previewArgs = Map.of("project", "Demo", "fqn", "Catalog.Old", "newName", "New", "dryRun", true);

    private MdRefactoringWorkflow.Preview preview(MdRefactoringRequest target, List<String> problems) {
        return new MdRefactoringWorkflow.Preview(target, UUID.randomUUID(), Map.of("Demo", new MdRefactoringWorkflow.ProjectIdentity("root", "default")), "src/file.mdo", new ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringFiles.Snapshot("targetDigest", List.of()), java.util.Set.of(),
                List.of("Catalog.Old"), problems, new MdRefactoringTextAudit.Result(List.of(), List.of(), List.of(), List.of(), true, List.of(), "digest"));
    }

    @Test public void usesRefactoringAndConsumesTokenOnce() throws Exception {
        var expected = preview(request, List.of());
        when(backend.preview(request)).thenReturn(expected);
        var out = (Map<?, ?>)rename.call(previewArgs);
        assertEquals(List.of("Catalog.Old"), out.get("items"));
        String token = (String)out.get("previewToken");
        assertNotNull(token);
        assertThrows(ToolException.class, () -> delete.call(Map.of("project", "Demo", "fqn", "Catalog.Old", "previewToken", token)));
        var apply = Map.<String,Object>of("project", "Demo", "fqn", "Catalog.Old", "newName", "New", "previewToken", token);
        rename.call(apply);
        verify(backend).apply(eq(expected), any());
        assertThrows(ToolException.class, () -> rename.call(apply));
    }

    @Test public void mutationWithoutPreviewAndCaseOnlyRenameRefused() {
        assertThrows(ToolException.class, () -> rename.call(Map.of("project", "Demo", "fqn", "Catalog.Old", "newName", "New")));
        assertThrows(ToolException.class, () -> rename.call(Map.of("project", "Demo", "fqn", "Catalog.Old", "newName", "OLD", "dryRun", true)));
        verifyZeroInteractions(backend);
    }

    @Test public void serviceMissingReportsUnsupported() throws Exception {
        var unavailable = MdRefactoringWorkflow.optionalNative(() -> {
            throw new NoClassDefFoundError("com/_1c/g5/v8/dt/refactoring/core/IRefactoring");
        });
        var tool = new RenameMdObjectTool(new MdRefactoringWorkflow(unavailable));
        assertTrue(assertThrows(ToolException.class, () -> tool.call(previewArgs)).getMessage().contains("недоступен"));
    }

    @Test public void overlappingJobRefusedUntilVerificationFinishes() throws Exception {
        var expected = preview(request, List.of());
        when(backend.preview(request)).thenReturn(expected);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        doAnswer(inv -> {
            entered.countDown();
            assertTrue(finish.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return null;
        }).when(backend).apply(eq(expected), any());
        String first = (String)((Map<?,?>)rename.call(previewArgs)).get("previewToken");
        String second = (String)((Map<?,?>)rename.call(previewArgs)).get("previewToken");
        Map<String,Object> apply = new java.util.HashMap<>(previewArgs);
        apply.put("dryRun", false);
        apply.put("waitSeconds", 0);
        apply.put("previewToken", first);
        var started = (Map<?,?>)rename.call(apply);
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            apply.put("previewToken", second);
            assertTrue(assertThrows(ToolException.class, () -> rename.call(apply)).getMessage().contains("уже выполняется"));
        } finally {
            finish.countDown();
        }
        assertTrue(ru.fedukhin.edt.mcp.core.jobs.McpJobs.get().find((String)started.get("jobId")).orElseThrow()
                .await(java.time.Duration.ofSeconds(5)));
        rename.call(apply);
    }

    @Test public void deletePreviewListsReferencesAndWithholdsTokenWhenBlocked() throws Exception {
        var removal = new MdRefactoringRequest("Demo", "Catalog.Old", null);
        when(backend.preview(removal)).thenReturn(preview(removal, List.of("DeletionForbiddenProblem")));
        var out = (Map<?, ?>)delete.call(Map.of("project", "Demo", "fqn", "Catalog.Old", "dryRun", true));
        assertFalse(out.containsKey("previewToken"));
        assertEquals(List.of("Catalog.Old"), out.get("items"));
        assertEquals(List.of("DeletionForbiddenProblem"), out.get("problems"));
        assertNotNull(out.get("textAudit"));
    }
}
