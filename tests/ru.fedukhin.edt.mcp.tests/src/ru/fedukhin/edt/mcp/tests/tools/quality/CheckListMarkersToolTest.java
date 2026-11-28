package ru.fedukhin.edt.mcp.tests.tools.quality;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.CheckListMarkersTool;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerQuery;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CheckListMarkersToolTest {

    @Test public void subsystemExpandsChildrenAndIntersectsObjectFilter() throws Exception {
        var root = mock(IWorkspaceRoot.class);
        var project = mock(IProject.class);
        when(root.getProject("Demo")).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        var bm = mock(IBmModelManager.class);
        var txn = mock(IBmTransaction.class);
        var top = mock(Subsystem.class,
            org.mockito.Mockito.withSettings().extraInterfaces(IBmObject.class));
        var sub = mock(Subsystem.class);
        var member = mock(MdObject.class,
            org.mockito.Mockito.withSettings().extraInterfaces(IBmObject.class));
        var obj = (IBmObject)member;
        when(obj.bmGetTopObject()).thenReturn(obj);
        when(obj.bmGetFqn()).thenReturn("Catalog.Пример");
        when(txn.getTopObjectByFqn("Subsystem.Раздел")).thenReturn((IBmObject)top);
        when(top.getSubsystems()).thenReturn(new BasicEList<>(List.of(sub)));
        when(top.getContent()).thenReturn(new BasicEList<>());
        when(sub.getSubsystems()).thenReturn(new BasicEList<>());
        when(sub.getContent()).thenReturn(new BasicEList<>(List.of(member)));
        when(bm.executeReadOnlyTask(eq(project),any())).thenAnswer(inv -> {
            IBmSingleNamespaceTask<?> task = inv.getArgument(1);
            return task.execute(txn);
        });
        var reader = mock(MarkerReader.class);
        when(reader.query(eq(project),any())).thenAnswer(inv -> {
            MarkerQuery query = inv.getArgument(1);
            assertEquals(1,query.objects().size());
            assertEquals("Пример",query.objects().get(0).name());
            return new MarkerReader.Result(List.of(),0,0,List.of(),List.of());
        });
        var tool = new CheckListMarkersTool(() -> root,reader,null,bm);
        var result = (Map<?,?>)tool.call(Map.of("project","Demo","subsystem","Раздел",
            "objects",List.of("Справочник.Пример","Catalog.Другой")));
        assertEquals("Раздел",result.get("subsystem"));
        org.mockito.Mockito.verify(reader).query(eq(project),any());
    }

    @Test public void readsAndForwardsFilters() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        when(root.getProject("Demo")).thenReturn(project);

        CheckMarker m = new CheckMarker("u", "Demo", "src/X.bsl", 7, "error",
                "c.a", "v8codestyle", "msg", null);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenAnswer(inv -> {
            MarkerQuery q = inv.getArgument(1);
            assertEquals("src/X.bsl", q.pathPrefix());
            assertEquals(Set.of("error"), q.severities());
            assertEquals(Set.of("c.a"), q.checkIds());
            assertEquals("v8codestyle", q.source());
            return new MarkerReader.Result(List.of(m), 0, 1, List.of(), List.of());
        });

        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) tool.call(Map.of(
                "project",  "Demo",
                "path",     "src/X.bsl",
                "severity", "error",
                "checkId",  "c.a",
                "source",   "v8codestyle"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> markers = (List<Map<String, Object>>) result.get("markers");
        assertEquals(1, markers.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.get("summary");
        assertEquals(1, summary.get("major"));
    }

    @Test public void jsonCarriesCategoryBlockersAndPages() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        when(root.getProject("Demo")).thenReturn(project);
        CheckMarker style = new CheckMarker("a", "Demo", "src/X.bsl", 1, "error", "BslEditor", "other",
                "Метод устарел", null, "MAJOR", "object-deprecated", false, null);
        CheckMarker undefined = new CheckMarker("b", "Demo", "src/X.bsl", 2, "error", "BslEditor", "other",
                "Переменная 'X' не определена", null, "ERRORS", "undefined-variable", false, null);
        CheckMarker critical = new CheckMarker("c", "Demo", "src/X.bsl", 3, "error", "BslEditor", "other",
                "Новое", null, "CRITICAL", null, false, null);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(style, undefined, critical), 0, 0, List.of(), List.of()));
        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);

        @SuppressWarnings("unchecked")
        Map<String, Object> page = (Map<String, Object>) tool.call(Map.of("project", "Demo", "limit", 1));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> markers = (List<Map<String, Object>>) page.get("markers");
        assertEquals(1, markers.size());
        assertEquals("compile blockers first", "b", markers.get(0).get("markerId"));
        assertEquals("undefined-symbol", markers.get(0).get("category"));
        assertEquals(Boolean.TRUE, markers.get(0).get("blocksCompile"));
        assertEquals(Boolean.TRUE, page.get("truncated"));
        assertEquals(1, page.get("nextOffset"));
        assertEquals(3, page.get("total"));
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) page.get("summary");
        // undefined-variable и неизвестный CRITICAL от BslEditor (fail-closed)
        assertEquals(2, summary.get("compileBlockers"));
        assertEquals(1, summary.get("critical"));
        assertEquals(0, summary.get("blocker"));

        @SuppressWarnings("unchecked")
        Map<String, Object> second = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "limit", 5, "offset", 1));
        assertEquals(2, ((List<?>) second.get("markers")).size());
        assertEquals(Boolean.FALSE, second.get("truncated"));

        @SuppressWarnings("unchecked")
        Map<String, Object> only = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "summaryOnly", true));
        assertEquals(0, ((List<?>) only.get("markers")).size());
        @SuppressWarnings("unchecked")
        Map<String, Object> byCat = (Map<String, Object>) only.get("byCategory");
        assertEquals(1, byCat.get("undefined-symbol"));
        assertEquals(1, byCat.get("deprecation"));
        assertEquals(1, byCat.get("unknown"));
        assertEquals(1, ((Map<?, ?>) only.get("summary")).get("critical"));
    }

    @Test public void danglingOnConfigurationRoot_countedAndFirst_summaryOnlyNotTruncated() throws Exception {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        when(root.getProject("Demo")).thenReturn(project);
        CheckMarker style = new CheckMarker("a", "Demo", "src/X.bsl", 1, "error", "BslEditor", "other",
                "Метод устарел", null, "MAJOR", "object-deprecated", false, null);
        CheckMarker dangling = new CheckMarker("d", "Demo", "src/Configuration/Configuration.mdo", 0, "error",
                "MdValidationChecker", "other", "В поле commonModules установлена потерянная ссылка", null,
                "MAJOR", null, false, null);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(style, dangling), 0, 0, List.of(), List.of()));
        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);

        @SuppressWarnings("unchecked")
        Map<String, Object> page = (Map<String, Object>) tool.call(Map.of("project", "Demo"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> markers = (List<Map<String, Object>>) page.get("markers");
        assertEquals("d", markers.get(0).get("markerId"));
        assertEquals(Boolean.TRUE, markers.get(0).get("blocksCompile"));
        assertEquals(Boolean.TRUE, markers.get(0).get("blocksDeploy"));
        assertEquals(Boolean.FALSE, markers.get(0).get("blocksBuild"));
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) page.get("summary");
        assertEquals(1, summary.get("compileBlockers"));

        @SuppressWarnings("unchecked")
        Map<String, Object> only = (Map<String, Object>) tool.call(
                Map.of("project", "Demo", "summaryOnly", true));
        assertEquals(false, only.containsKey("truncated"));
    }

    @Test public void unknownProjectThrows() {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(false);
        when(root.getProject(any())).thenReturn(project);
        MarkerReader reader = mock(MarkerReader.class);

        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);
        assertThrows(ToolException.class, () -> tool.call(Map.of("project", "Missing")));
    }

    private static IWorkspaceRoot rootWith(IProject project) {
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("Demo");
        when(root.getProject("Demo")).thenReturn(project);
        return root;
    }

    @Test public void unknownSeverityIsRefusedWithAllowedList() {
        IProject project = mock(IProject.class);
        MarkerReader reader = mock(MarkerReader.class);
        IWorkspaceRoot root = rootWith(project);
        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);

        ToolException ex = assertThrows(ToolException.class,
                () -> tool.call(Map.of("project", "Demo", "severity", "bogus")));
        assertEquals(true, ex.getMessage().contains("error, warning, info"));
        org.mockito.Mockito.verifyZeroInteractions(reader);
    }

    @Test public void reportsWarningAndCountersInsteadOfSilentZero() throws Exception {
        IProject project = mock(IProject.class);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(new MarkerReader.Result(
                List.of(), 2, 0, List.of("Catalog.Нет"), List.of("w1", "w2")));
        IWorkspaceRoot root = rootWith(project);
        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);

        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) tool.call(Map.of(
                "project", "Demo", "path", "src/X", "objects", List.of("Catalog.Нет")));

        assertEquals(0, out.get("pathMatched"));
        assertEquals(2, out.get("filteredOutWithoutPath"));
        assertEquals(List.of("Catalog.Нет"), out.get("objectsNotFound"));
        assertEquals("w1; w2", out.get("warning"));
    }

    @Test public void noExtraFieldsWithoutPathOrObjects() throws Exception {
        IProject project = mock(IProject.class);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(), 0, 0, List.of(), List.of()));
        IWorkspaceRoot root = rootWith(project);
        CheckListMarkersTool tool = new CheckListMarkersTool(() -> root, reader);

        Map<?, ?> out = (Map<?, ?>) tool.call(Map.of("project", "Demo"));

        assertEquals(false, out.containsKey("pathMatched"));
        assertEquals(false, out.containsKey("objectsNotFound"));
        assertEquals(false, out.containsKey("warning"));
    }

    @Test public void closedProject_refused() {
        IProject project = mock(IProject.class);
        IWorkspaceRoot root = rootWith(project);
        when(project.isOpen()).thenReturn(false);
        MarkerReader reader = mock(MarkerReader.class);

        ToolException ex = assertThrows(ToolException.class,
                () -> new CheckListMarkersTool(() -> root, reader).call(Map.of("project", "Demo")));
        assertTrue(ex.getMessage(), ex.getMessage().contains("closed"));
        org.mockito.Mockito.verifyZeroInteractions(reader);
    }

    @Test public void emptyListOnUnreadyModel_warns() throws Exception {
        IProject project = mock(IProject.class);
        IWorkspaceRoot root = rootWith(project);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(), 0, 0, List.of(), List.of()));
        ModelReadiness readiness = mock(ModelReadiness.class);
        when(readiness.isReady(project)).thenReturn(false);

        Map<?, ?> out = (Map<?, ?>) new CheckListMarkersTool(() -> root, reader, readiness)
                .call(Map.of("project", "Demo"));

        assertEquals(true, out.get("projectOpen"));
        assertEquals(false, out.get("modelReady"));
        assertTrue(String.valueOf(out.get("warning")), String.valueOf(out.get("warning")).contains("not ready"));
        org.mockito.Mockito.verify(readiness, org.mockito.Mockito.never())
                .awaitReady(any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test public void emptyListOnReadyModel_noWarning_andWaitSecondsAwaits() throws Exception {
        IProject project = mock(IProject.class);
        IWorkspaceRoot root = rootWith(project);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(), 0, 0, List.of(), List.of()));
        ModelReadiness readiness = mock(ModelReadiness.class);
        when(readiness.isReady(project)).thenReturn(true);

        Map<?, ?> out = (Map<?, ?>) new CheckListMarkersTool(() -> root, reader, readiness)
                .call(Map.of("project", "Demo", "waitSeconds", 7));

        assertEquals(true, out.get("modelReady"));
        assertEquals(false, out.containsKey("warning"));
        org.mockito.Mockito.verify(readiness).awaitReady(project, 7_000L);
    }

    @Test public void staleMarkerIsReportedAndWarned() throws Exception {
        IProject project = mock(IProject.class);
        IWorkspaceRoot root = rootWith(project);
        CheckMarker stale = new CheckMarker("s", "Demo", "src/X.bsl", 1, "error", "BslEditor", "other",
                "m", null, "MAJOR", null, false, "2023-11-14T22:13:20Z", true);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(stale), 0, 0, List.of(), List.of()));

        Map<?, ?> out = (Map<?, ?>) new CheckListMarkersTool(() -> root, reader).call(Map.of("project", "Demo"));

        assertEquals(1, out.get("staleMarkers"));
        assertEquals(true, ((Map<?, ?>) ((List<?>) out.get("markers")).get(0)).get("stale"));
        assertTrue(String.valueOf(out.get("warning")).contains("stale"));
    }

    @Test public void nonEmptyListOnUnreadyModel_warns() throws Exception {
        IProject project = mock(IProject.class);
        IWorkspaceRoot root = rootWith(project);
        CheckMarker m = new CheckMarker("a", "Demo", "src/X.bsl", 1, "error", "BslEditor", "other",
                "m", null, "MAJOR", null, false, null);
        MarkerReader reader = mock(MarkerReader.class);
        when(reader.query(eq(project), any())).thenReturn(
                new MarkerReader.Result(List.of(m), 0, 0, List.of(), List.of()));
        ModelReadiness readiness = mock(ModelReadiness.class);
        when(readiness.isReady(project)).thenReturn(false);

        Map<?, ?> out = (Map<?, ?>) new CheckListMarkersTool(() -> root, reader, readiness)
                .call(Map.of("project", "Demo"));

        assertEquals(false, out.get("modelReady"));
        assertTrue(String.valueOf(out.get("warning")).contains("incomplete"));
    }
}
