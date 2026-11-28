package ru.fedukhin.edt.mcp.tests.tools.quality;

import com._1c.g5.v8.dt.validation.marker.IExtraInfoMap;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerFilter;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.validation.marker.v2.IMarkerManagerV2;
import com._1c.g5.v8.dt.validation.marker.v2.IMarkerReader;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;
import org.mockito.ArgumentMatchers;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckCatalog;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckEntry;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerQuery;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Тесты {@link MarkerReader}: маппинг {@link Marker} → {@link CheckMarker} и фильтры
 * пост-обработки (severity / checkIds / source).
 *
 * <p>Spike 2: {@code Marker.getExtraInfo()} возвращает {@link IExtraInfoMap extends Map&lt;String,String&gt;},
 * поэтому строка "line" приходит как {@code String}; в тестах мокаем {@link IExtraInfoMap} и
 * стабим {@code get("line")} → {@code "42"}.
 */
public class MarkerReaderTest {

    @Test public void mapsMarkerToCheckMarkerDto() {
        IExtraInfoMap extra = mock(IExtraInfoMap.class);
        when(extra.get("line")).thenReturn("42");

        Marker m = mock(Marker.class);
        when(m.getMarkerId()).thenReturn("uuid-1");
        when(m.getSourceType()).thenReturn("com.e1c.v8codestyle.bsl.check.QueryInLoopCheck");
        when(m.getCheckId()).thenReturn("short-uid-1");
        when(m.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(m.getMessage()).thenReturn("Query in loop");
        when(m.getExtraInfo()).thenReturn(extra);

        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get("com.e1c.v8codestyle.bsl.check.QueryInLoopCheck")).thenReturn(Optional.of(
                new CheckEntry("com.e1c.v8codestyle.bsl.check.QueryInLoopCheck", "Query in loop",
                               "", "error", "v8codestyle", "BSL", true)));

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(m));

        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);

        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        MarkerReader markerReader = new MarkerReader(mgr, catalog, mock(IResourceLookup.class));

        List<CheckMarker> markers = markerReader.read(project, null, null, null, null);

        assertEquals(1, markers.size());
        CheckMarker cm = markers.get(0);
        assertEquals("uuid-1", cm.markerId());
        assertEquals("Demo", cm.project());
        assertEquals(42, cm.line());
        assertEquals("error", cm.severity());
        assertEquals("com.e1c.v8codestyle.bsl.check.QueryInLoopCheck", cm.checkId());
        assertEquals("v8codestyle", cm.source());
        assertEquals("Query in loop", cm.message());
    }

    /**
     * Честные поля маркера: код проверки ({@code Marker.getCheckId()}), сырая серьёзность EDT,
     * признак синтаксической ошибки из extraInfo и время создания.
     */
    /** D2: готовые маркеры лежат в буфере индекса: чтение сначала сбрасывает его, иначе отдаёт прежние при полной готовности. */
    @Test public void readCommitsPendingMarkersFirst() {
        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.empty());
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        IProject project = mock(IProject.class);

        new MarkerReader(mgr, mock(CheckCatalog.class), mock(IResourceLookup.class)).read(project, null, null, null, null);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(mgr);
        order.verify(mgr).commit(anyCollection());
        order.verify(mgr).createReader(anyCollection());
    }

    @Test public void commitFailure_doesNotBlockReading() {
        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.empty());
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        org.mockito.Mockito.doThrow(new NoSuchMethodError("commit")).when(mgr).commit(anyCollection());

        assertEquals(0, new MarkerReader(mgr, mock(CheckCatalog.class), mock(IResourceLookup.class))
            .read(mock(IProject.class), null, null, null, null).size());
    }

    @Test public void toDto_readsCodeAndSyntaxFlag() {
        IExtraInfoMap extra = mock(IExtraInfoMap.class);
        when(extra.get("syntaxError")).thenReturn("true");

        Marker m = mock(Marker.class);
        when(m.getMarkerId()).thenReturn("u1");
        when(m.getSourceType()).thenReturn("BslEditor");
        when(m.getCheckId()).thenReturn("undefined-variable");
        when(m.getSeverity()).thenReturn(MarkerSeverity.ERRORS);
        when(m.getMessage()).thenReturn("Переменная 'X' не определена");
        when(m.getExtraInfo()).thenReturn(extra);
        when(m.getCreatedAt()).thenReturn(1_700_000_000_000L);

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(m));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        CheckMarker cm = new MarkerReader(mgr, catalog, mock(IResourceLookup.class))
                .read(project, null, null, null, null).get(0);

        assertEquals("error", cm.severity());
        assertEquals("ERRORS", cm.rawSeverity());
        assertEquals("undefined-variable", cm.code());
        assertEquals("BslEditor", cm.checkId());
        assertEquals(true, cm.syntaxError());
        assertEquals("2023-11-14T22:13:20Z", cm.createdAt());
    }

    @Test public void filtersBySeverityAfterReading() {
        Marker error = mock(Marker.class);
        when(error.getMarkerId()).thenReturn("e");
        when(error.getSourceType()).thenReturn("c.a");
        when(error.getCheckId()).thenReturn("s.a");
        when(error.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(error.getMessage()).thenReturn("");
        when(error.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));
        Marker warn = mock(Marker.class);
        when(warn.getMarkerId()).thenReturn("w");
        when(warn.getSourceType()).thenReturn("c.b");
        when(warn.getCheckId()).thenReturn("s.b");
        when(warn.getSeverity()).thenReturn(MarkerSeverity.MINOR);
        when(warn.getMessage()).thenReturn("");
        when(warn.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(error, warn));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);

        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());

        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        MarkerReader markerReader = new MarkerReader(mgr, catalog, mock(IResourceLookup.class));

        List<CheckMarker> errs = markerReader.read(project, null, "error", null, null);
        assertEquals(1, errs.size());
        assertEquals("e", errs.get(0).markerId());
    }

    @Test public void filtersByCheckIdSetAndSource() {
        Marker keep = mock(Marker.class);
        when(keep.getMarkerId()).thenReturn("k");
        when(keep.getSourceType()).thenReturn("com.e1c.v8codestyle.bsl.check.Wanted");
        when(keep.getCheckId()).thenReturn("s.k");
        when(keep.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(keep.getMessage()).thenReturn("");
        when(keep.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));
        Marker drop = mock(Marker.class);
        when(drop.getMarkerId()).thenReturn("d");
        when(drop.getSourceType()).thenReturn("com.e1c.v8codestyle.bsl.check.Unwanted");
        when(drop.getCheckId()).thenReturn("s.d");
        when(drop.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(drop.getMessage()).thenReturn("");
        when(drop.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(keep, drop));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);

        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get("com.e1c.v8codestyle.bsl.check.Wanted")).thenReturn(Optional.of(
                new CheckEntry("com.e1c.v8codestyle.bsl.check.Wanted", "", "", "error",
                               "v8codestyle", null, true)));
        when(catalog.get("com.e1c.v8codestyle.bsl.check.Unwanted")).thenReturn(Optional.of(
                new CheckEntry("com.e1c.v8codestyle.bsl.check.Unwanted", "", "", "error",
                               "v8codestyle", null, true)));

        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        MarkerReader markerReader = new MarkerReader(mgr, catalog, mock(IResourceLookup.class));

        List<CheckMarker> hits = markerReader.read(
                project, null, null,
                java.util.Set.of("com.e1c.v8codestyle.bsl.check.Wanted"),
                "v8codestyle");
        assertEquals(1, hits.size());
        assertEquals("k", hits.get(0).markerId());
    }

    /** Фильтр checkIds понимает короткий код {@code Marker.getCheckId()}, а не только sourceType. */
    @Test public void filtersByShortCheckCode() {
        Marker hit = mock(Marker.class);
        when(hit.getMarkerId()).thenReturn("h");
        when(hit.getSourceType()).thenReturn("BslEditor");
        when(hit.getCheckId()).thenReturn("undefined-variable");
        when(hit.getSeverity()).thenReturn(MarkerSeverity.ERRORS);
        when(hit.getMessage()).thenReturn("");
        when(hit.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));
        Marker other = mock(Marker.class);
        when(other.getMarkerId()).thenReturn("o");
        when(other.getSourceType()).thenReturn("BslEditor");
        when(other.getCheckId()).thenReturn("object-deprecated");
        when(other.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(other.getMessage()).thenReturn("");
        when(other.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(hit, other));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        List<CheckMarker> hits = new MarkerReader(mgr, catalog, mock(IResourceLookup.class))
                .read(project, null, null, java.util.Set.of("undefined-variable"), null);
        assertEquals(1, hits.size());
        assertEquals("h", hits.get(0).markerId());
    }

    /**
     * Маркер, чей объект резолвится в {@code file} — как это делает EDT в проде:
     * {@code Marker.provideObject(Function)} отдаёт EObject проверяемого объекта,
     * {@code IResourceLookup.getPlatformResource(EObject)} — его {@link IFile}.
     */
    private static Marker markerAt(String id, String projectRelativePath, IResourceLookup lookup) {
        Marker m = mock(Marker.class);
        when(m.getMarkerId()).thenReturn(id);
        when(m.getSourceType()).thenReturn("c." + id);
        when(m.getCheckId()).thenReturn("s." + id);
        when(m.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(m.getMessage()).thenReturn("");
        when(m.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));

        EObject eObject = mock(EObject.class);
        IFile file = mock(IFile.class);
        when(file.getProjectRelativePath()).thenReturn(new org.eclipse.core.runtime.Path(projectRelativePath));
        when(lookup.getPlatformResource(eObject)).thenReturn(file);
        when(m.<IFile>provideObject(ArgumentMatchers.<Function<EObject, IFile>>any()))
                .thenAnswer(inv -> inv.<Function<EObject, IFile>>getArgument(0).apply(eObject));
        return m;
    }

    @Test public void dtoCarriesRealResourcePathOfMarker() {
        // До фикса поле path DTO было копией входного фильтра: без параметра — пустая строка,
        // то есть реального файла маркера в ответе не было вовсе.
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = markerAt("m1", "src/CommonModules/Расчёты/Module.bsl", lookup);

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(m));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        List<CheckMarker> hits = new MarkerReader(mgr, catalog, lookup)
                .read(project, null, null, null, null);

        assertEquals(1, hits.size());
        assertEquals("src/CommonModules/Расчёты/Module.bsl", hits.get(0).path());
    }

    @Test public void pathFiltersMarkersByResourcePathPrefix() {
        // path объявлен в inputSchema и в description как фильтр — до фикса он ничего
        // не фильтровал, а просто копировался в каждый DTO.
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker keep = markerAt("k", "src/CommonModules/Первый/Module.bsl", lookup);
        Marker drop = markerAt("d", "src/CommonModules/Второй/Module.bsl", lookup);

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(keep, drop));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        List<CheckMarker> hits = new MarkerReader(mgr, catalog, lookup)
                .read(project, "src/CommonModules/Первый/Module.bsl", null, null, null);

        assertEquals(1, hits.size());
        assertEquals("k", hits.get(0).markerId());
    }

    @Test public void pathFilterAcceptsFolderPrefix() {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker keep = markerAt("k", "src/Catalogs/Товары/Форма/Форма.form", lookup);
        Marker drop = markerAt("d", "src/CommonModules/Второй/Module.bsl", lookup);

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(keep, drop));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        List<CheckMarker> hits = new MarkerReader(mgr, catalog, lookup)
                .read(project, "src/Catalogs", null, null, null);

        assertEquals(1, hits.size());
        assertEquals("k", hits.get(0).markerId());
    }

    @Test public void markerWithUnresolvableResourceGetsEmptyPathAndIsDroppedByPathFilter() {
        // Маркер уровня конфигурации / удалённого объекта не резолвится в файл. Честный
        // ответ — пустой path; и он не должен проходить фильтр по конкретному пути.
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = mock(Marker.class);
        when(m.getMarkerId()).thenReturn("orphan");
        when(m.getSourceType()).thenReturn("c.orphan");
        when(m.getCheckId()).thenReturn("s.orphan");
        when(m.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(m.getMessage()).thenReturn("");
        when(m.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));
        when(m.<IFile>provideObject(ArgumentMatchers.<Function<EObject, IFile>>any())).thenReturn(null);

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(m), Stream.of(m));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        MarkerReader markerReader = new MarkerReader(mgr, catalog, lookup);

        assertEquals("", markerReader.read(project, null, null, null, null).get(0).path());
        assertEquals(0, markerReader.read(project, "src/CommonModules", null, null, null).size());
    }

    @Test public void nullSourceFromUnknownCheckClassifiesOther() {
        Marker m = mock(Marker.class);
        when(m.getMarkerId()).thenReturn("u");
        when(m.getSourceType()).thenReturn("com.example.thirdparty.Check");
        when(m.getCheckId()).thenReturn("s.u");
        when(m.getSeverity()).thenReturn(MarkerSeverity.MINOR);
        when(m.getMessage()).thenReturn("");
        when(m.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));

        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(m));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);

        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());

        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");

        MarkerReader markerReader = new MarkerReader(mgr, catalog, mock(IResourceLookup.class));

        CheckMarker cm = markerReader.read(project, null, null, null, null).get(0);
        assertEquals("other", cm.source());
    }

    // ---------- T72: фильтры маркеров не молчат ----------

    private static Marker plain(String id, MarkerSeverity sev, String presentation, String path,
                                IResourceLookup lookup) {
        Marker m = path == null ? mock(Marker.class) : markerAt(id, path, lookup);
        when(m.getMarkerId()).thenReturn(id);
        when(m.getSourceType()).thenReturn("c." + id);
        when(m.getSeverity()).thenReturn(sev);
        when(m.getMessage()).thenReturn("");
        when(m.getExtraInfo()).thenReturn(mock(IExtraInfoMap.class));
        when(m.getObjectPresentation()).thenReturn(presentation);
        if (path == null) {
            when(m.<IFile>provideObject(ArgumentMatchers.<Function<EObject, IFile>>any())).thenReturn(null);
        }
        return m;
    }

    private static MarkerReader readerOf(IResourceLookup lookup, Marker... markers) {
        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenAnswer(inv -> Stream.of(markers));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        return new MarkerReader(mgr, catalog, lookup);
    }

    private static IProject demo() {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");
        return project;
    }

    private static List<String> ids(MarkerReader.Result r) {
        return r.markers().stream().map(CheckMarker::markerId).toList();
    }

    @Test public void severity_caseInsensitive() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker e = plain("e", MarkerSeverity.MAJOR, null, "src/A.bsl", lookup);
        Marker w = plain("w", MarkerSeverity.MINOR, null, "src/B.bsl", lookup);
        MarkerReader r = readerOf(lookup, e, w);

        assertEquals(List.of("e"), ids(r.query(demo(), MarkerQuery.of(null, "ERROR", null, null, null))));
        assertEquals(List.of("e"), ids(r.query(demo(), MarkerQuery.of(null, "Error", null, null, null))));
        assertEquals(List.of("w"), ids(r.query(demo(), MarkerQuery.of(null, "WaRnInG", null, null, null))));
    }

    @Test public void severity_list() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker e = plain("e", MarkerSeverity.ERRORS, null, "src/A.bsl", lookup);
        Marker w = plain("w", MarkerSeverity.MINOR, null, "src/B.bsl", lookup);
        Marker i = plain("i", MarkerSeverity.TRIVIAL, null, "src/C.bsl", lookup);
        MarkerReader r = readerOf(lookup, e, w, i);

        assertEquals(List.of("e", "w"),
                ids(r.query(demo(), MarkerQuery.of(null, "error, Warning", null, null, null))));
        assertEquals(List.of("e", "w"),
                ids(r.query(demo(), MarkerQuery.of(null, "error,warning", null, null, null))));
    }

    @Test public void severity_unknown_refused() {
        ru.fedukhin.edt.mcp.core.api.ToolException ex = org.junit.Assert.assertThrows(
                ru.fedukhin.edt.mcp.core.api.ToolException.class,
                () -> MarkerQuery.of(null, "fatal", null, null, null));
        org.junit.Assert.assertTrue(ex.getMessage(), ex.getMessage().contains("fatal"));
        org.junit.Assert.assertTrue(ex.getMessage(), ex.getMessage().contains("error, warning, info"));
    }

    @Test public void path_nonexistent_warns() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = plain("m", MarkerSeverity.MAJOR, null, "src/CommonModules/A/Module.bsl", lookup);

        MarkerReader.Result res = readerOf(lookup, m)
                .query(demo(), MarkerQuery.of("src/Nope/Missing.bsl", null, null, null, null));

        assertEquals(0, res.markers().size());
        assertEquals(0, res.pathMatched());
        assertEquals(1, res.warnings().size());
        org.junit.Assert.assertTrue(res.warnings().get(0), res.warnings().get(0).contains("src/Nope/Missing.bsl"));
    }

    @Test public void path_prefix_respectsSegmentBoundary() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker item = plain("item", MarkerSeverity.MAJOR, null, "src/Catalogs/Item/Module.bsl", lookup);
        Marker group = plain("group", MarkerSeverity.MAJOR, null, "src/Catalogs/ItemGroup/Module.bsl", lookup);

        MarkerReader.Result res = readerOf(lookup, item, group)
                .query(demo(), MarkerQuery.of("src/Catalogs/Item", null, null, null, null));

        assertEquals(List.of("item"), ids(res));
        assertEquals(1, res.pathMatched());
        assertEquals(0, res.warnings().size());
    }

    @Test public void markerWithoutPath_isCountedNotLost() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker noPath = plain("np", MarkerSeverity.MAJOR, null, null, lookup);
        Marker withPath = plain("wp", MarkerSeverity.MAJOR, null, "src/CommonModules/A/Module.bsl", lookup);

        MarkerReader.Result res = readerOf(lookup, noPath, withPath)
                .query(demo(), MarkerQuery.of("src/CommonModules", null, null, null, null));

        assertEquals(List.of("wp"), ids(res));
        assertEquals(1, res.filteredOutWithoutPath());
        // Без фильтра пути маркер без файла отдаётся как раньше (путь пуст).
        assertEquals(2, readerOf(lookup, noPath, withPath).query(demo(), MarkerQuery.all()).markers().size());
    }

    @Test public void markerWithoutPath_warningMentionsExcluded() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker noPath = plain("np", MarkerSeverity.MAJOR, null, null, lookup);

        MarkerReader.Result res = readerOf(lookup, noPath)
                .query(demo(), MarkerQuery.of("src/CommonModules", null, null, null, null));

        assertEquals(1, res.filteredOutWithoutPath());
        assertEquals(1, res.warnings().size());
        org.junit.Assert.assertTrue(res.warnings().get(0), res.warnings().get(0).contains("1 marker(s) without"));
    }

    @Test public void objectFilter_matchesWithoutPath() throws Exception {
        // Фильтр по объекту не зависит от резолва файла: маркер без пути находится.
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = plain("m", MarkerSeverity.MAJOR, "Справочник.Товары.Модуль", null, lookup);

        MarkerReader.Result res = readerOf(lookup, m).query(demo(),
                MarkerQuery.of(null, null, null, null, List.of("Catalog.Товары")));

        assertEquals(List.of("m"), ids(res));
        assertEquals(0, res.objectsNotFound().size());
    }

    @Test public void objectFilter_ruAndEnSegments() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = plain("m", MarkerSeverity.MAJOR, "Справочник.Товары.Модуль", "src/Catalogs/Товары/ObjectModule.bsl", lookup);
        Marker other = plain("o", MarkerSeverity.MAJOR, "Справочник.ТоварыГруппа.Модуль", "src/Catalogs/ТоварыГруппа/ObjectModule.bsl", lookup);
        MarkerReader r = readerOf(lookup, m, other);

        for (String fqn : List.of("Catalog.Товары", "Справочник.Товары", "catalogs.товары", "Catalog.ТОВАРЫ")) {
            assertEquals(fqn, List.of("m"),
                    ids(r.query(demo(), MarkerQuery.of(null, null, null, null, List.of(fqn)))));
        }
    }

    @Test public void objectFilter_unresolved_notReportedClean() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = plain("m", MarkerSeverity.MAJOR, "Справочник.Товары.Модуль", null, lookup);
        MarkerReader r = readerOf(lookup, m);

        // Неизвестный вид и несуществующий объект - оба в objectsNotFound, оба с предупреждением.
        MarkerReader.Result res = r.query(demo(), MarkerQuery.of(null, null, null, null,
                List.of("Foo.Bar", "Catalog.НетТакого")));

        assertEquals(0, res.markers().size());
        assertEquals(List.of("Catalog.НетТакого"), res.objectsNotFound());
        assertEquals(List.of("Foo.Bar"), res.objectsUnsupported());
        assertEquals(2, res.warnings().size());
    }

    @Test public void objectFilter_existingObjectWithoutMarkers_isCleanNotMissing() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        IProject project = demo();
        org.eclipse.core.resources.IFolder folder = mock(org.eclipse.core.resources.IFolder.class);
        when(folder.exists()).thenReturn(true);
        when(project.getFolder("src/Catalogs/Чистый")).thenReturn(folder);

        MarkerReader.Result res = readerOf(lookup).query(project,
                MarkerQuery.of(null, null, null, null, List.of("Справочник.Чистый")));

        assertEquals(0, res.markers().size());
        assertEquals(0, res.objectsNotFound().size());
        assertEquals(0, res.warnings().size());
    }

    @Test public void objectFilter_ownerOfMember() throws Exception {
        // Маркер индексируется на владельце: FQN реквизита отдаёт маркеры владельца.
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = plain("m", MarkerSeverity.MAJOR, "Справочник.Товары.Форма.ФормаЭлемента.Модуль",
                "src/Catalogs/Товары/Forms/ФормаЭлемента/Module.bsl", lookup);

        MarkerReader.Result res = readerOf(lookup, m).query(demo(),
                MarkerQuery.of(null, null, null, null, List.of("Catalog.Товары.Attribute.Цена")));

        assertEquals(List.of("m"), ids(res));
        assertEquals(0, res.objectsNotFound().size());
    }

    @Test public void cheapFiltersBeforeBmResolve() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker rejected = plain("r", MarkerSeverity.MINOR, "Справочник.Товары.Модуль", null, lookup);
        Marker otherObject = plain("o", MarkerSeverity.MAJOR, "Справочник.Другой.Модуль", null, lookup);
        Marker passing = plain("p", MarkerSeverity.MAJOR, "Справочник.Товары.Модуль", null, lookup);

        readerOf(lookup, rejected, otherObject, passing).query(demo(),
                MarkerQuery.of(null, "error", null, null, List.of("Catalog.Товары")));

        // Резолв пути (provideObject) - только для маркера, прошедшего дешёвые фильтры.
        org.mockito.Mockito.verify(rejected, org.mockito.Mockito.never())
                .provideObject(ArgumentMatchers.<Function<EObject, IFile>>any());
        org.mockito.Mockito.verify(otherObject, org.mockito.Mockito.never())
                .provideObject(ArgumentMatchers.<Function<EObject, IFile>>any());
        org.mockito.Mockito.verify(passing).provideObject(ArgumentMatchers.<Function<EObject, IFile>>any());
    }

    @Test public void objectFilter_presentationThrows_otherMarkersReturned_notClean() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker good = plain("g", MarkerSeverity.MAJOR, "Справочник.Товары.Модуль", null, lookup);
        Marker npe = plain("n", MarkerSeverity.MAJOR, null, null, lookup);
        when(npe.getObjectPresentation()).thenThrow(new NullPointerException());
        Marker nul = plain("z", MarkerSeverity.MAJOR, null, null, lookup);
        Marker viaPath = plain("p", MarkerSeverity.MAJOR, null, "src/Catalogs/Товары/Forms/Ф/Module.bsl", lookup);
        when(viaPath.getObjectPresentation()).thenThrow(new NullPointerException());

        MarkerReader.Result res = readerOf(lookup, good, npe, nul, viaPath).query(demo(),
                MarkerQuery.of(null, null, null, null, List.of("Catalog.Товары")));

        // good - по представлению, viaPath - по запасному пути; два без представления и пути не оценены.
        assertEquals(List.of("g", "p"), ids(res));
        assertEquals(2, res.unattributed());
        assertEquals(1, res.warnings().size());
        org.junit.Assert.assertTrue(res.warnings().get(0), res.warnings().get(0).contains("2 marker(s)"));
    }

    @Test public void objectFilter_allPresentationsThrow_warns() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker a = plain("a", MarkerSeverity.MAJOR, null, null, lookup);
        when(a.getObjectPresentation()).thenThrow(new NullPointerException());
        IProject project = demo();
        org.eclipse.core.resources.IFolder folder = mock(org.eclipse.core.resources.IFolder.class);
        when(folder.exists()).thenReturn(true);
        when(project.getFolder("src/Catalogs/Товары")).thenReturn(folder);

        MarkerReader.Result res = readerOf(lookup, a).query(project,
                MarkerQuery.of(null, null, null, null, List.of("Catalog.Товары")));

        assertEquals(0, res.markers().size());
        assertEquals(0, res.objectsNotFound().size());
        assertEquals(1, res.unattributed());
        assertEquals(1, res.warnings().size());
    }

    @Test public void objectFilter_unsupportedKind_saysUnsupportedNotMissing() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        MarkerReader.Result res = readerOf(lookup).query(demo(),
                MarkerQuery.of(null, null, null, null, List.of("Foo.Bar")));

        assertEquals(List.of(), res.objectsNotFound());
        assertEquals(List.of("Foo.Bar"), res.objectsUnsupported());
        assertEquals(1, res.warnings().size());
        org.junit.Assert.assertTrue(res.warnings().get(0), res.warnings().get(0).contains("kind not supported"));
        org.junit.Assert.assertFalse(res.warnings().get(0), res.warnings().get(0).contains("not found in project"));
    }

    private static Marker npeMarker(String id, String path, IResourceLookup lookup) {
        Marker m = plain(id, MarkerSeverity.MAJOR, null, path, lookup);
        when(m.getObjectPresentation()).thenThrow(new NullPointerException());
        return m;
    }

    @Test public void objectFilter_severalNpeNoPath_allUnattributedWithWarning() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        MarkerReader.Result res = readerOf(lookup, npeMarker("a", null, lookup),
                npeMarker("b", null, lookup), npeMarker("c", null, lookup)).query(demo(),
                MarkerQuery.of(null, null, null, null, List.of("Catalog.Товары")));

        assertEquals(0, res.markers().size());
        assertEquals(3, res.unattributed());
        assertEquals(1, res.warnings().stream().filter(w -> w.contains("3 marker(s)")).count());
    }

    @Test public void objectFilter_allNpeButPathPresent_rescuedByPath() throws Exception {
        IResourceLookup lookup = mock(IResourceLookup.class);
        MarkerReader.Result res = readerOf(lookup,
                npeMarker("a", "src/Catalogs/Товары/ObjectModule.bsl", lookup),
                npeMarker("b", "src/Catalogs/Товары/Forms/Ф/Module.bsl", lookup),
                npeMarker("c", "src/Catalogs/Другой/ObjectModule.bsl", lookup)).query(demo(),
                MarkerQuery.of(null, null, null, null, List.of("Catalog.Товары")));

        assertEquals(List.of("a", "b"), ids(res));
        assertEquals(0, res.unattributed());
        assertEquals(0, res.warnings().size());
    }

    private static List<CheckMarker> readOneWithFileStamp(long createdAtMs, long fileStamp) {
        IResourceLookup lookup = mock(IResourceLookup.class);
        Marker m = markerAt("m1", "src/CommonModules/Расчёты/Module.bsl", lookup);
        when(m.getCreatedAt()).thenReturn(createdAtMs);
        IMarkerReader reader = mock(IMarkerReader.class);
        when(reader.markers(any(MarkerFilter[].class))).thenReturn(Stream.of(m));
        IMarkerManagerV2 mgr = mock(IMarkerManagerV2.class);
        when(mgr.createReader(anyCollection())).thenReturn(reader);
        CheckCatalog catalog = mock(CheckCatalog.class);
        when(catalog.get(any())).thenReturn(Optional.empty());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");
        IFile file = mock(IFile.class);
        when(file.getLocalTimeStamp()).thenReturn(fileStamp);
        when(project.getFile("src/CommonModules/Расчёты/Module.bsl")).thenReturn(file);
        return new MarkerReader(mgr, catalog, lookup).read(project, null, null, null, null);
    }

    @Test public void markerOlderThanFile_isStale() {
        List<CheckMarker> hits = readOneWithFileStamp(1_000_000L, 2_000_000L);
        assertEquals(1, hits.size());
        assertTrue(hits.get(0).stale());
    }

    @Test public void markerNewerThanFile_isFresh() {
        assertFalse(readOneWithFileStamp(3_000_000L, 2_000_000L).get(0).stale());
    }

    @Test public void unknownCreatedAtOrUnknownFileStamp_isFresh() {
        assertFalse(readOneWithFileStamp(0L, 2_000_000L).get(0).stale());
        assertFalse(readOneWithFileStamp(1_000_000L, org.eclipse.core.resources.IResource.NULL_STAMP).get(0).stale());
    }
}
