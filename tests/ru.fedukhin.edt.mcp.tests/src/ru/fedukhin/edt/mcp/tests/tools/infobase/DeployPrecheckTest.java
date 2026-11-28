package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ModelLagCheck;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployPrecheck;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployPrecheck.DeployOptions;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployPrecheck.LoadMode;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployPrecheck.Report;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtSyncSnapshot.Previous;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;

public class DeployPrecheckTest {

    private static final String UUID_A = "31272f75-3a91-4ff2-831d-c63d3f72762c";
    private static final String UUID_B = "aaaaaaaa-3a91-4ff2-831d-c63d3f72762c";
    private static final DeployOptions PLAIN = new DeployOptions(DeployMode.INCREMENTAL, false, false);

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private Path root;
    private final InfobaseReference ref = mock(InfobaseReference.class);
    private final FakeSources sources = new FakeSources();

    private static class FakeSources implements DeployPrecheck.Sources {
        ModelLagCheck.Result lag;
        @Override public ModelLagCheck.Result modelLag(IProject project) { return lag; }
        Boolean extension = false;
        final List<String> changed = new ArrayList<>();
        Previous previous = Previous.recorded(UUID_A);
        List<CheckMarker> markers = new ArrayList<>();
        RuntimeException markerFailure;
        String model;
        String flow;
        final List<String> order = new ArrayList<>();

        @Override public Boolean isExtension(IProject project) {
            return extension;
        }

        @Override public List<String> refresh(IProject project, List<String> warnings) {
            order.add("refresh");
            return changed;
        }

        @Override public String awaitModel(IProject project) {
            order.add("model");
            return model;
        }

        @Override public String awaitFlow(InfobaseReference infobase, org.eclipse.core.runtime.IProgressMonitor monitor, java.time.Duration max) {
            order.add("flow");
            return flow;
        }

        @Override public Previous previous(IProject project, InfobaseReference infobase) {
            order.add("mode");
            return previous;
        }

        @Override public List<CheckMarker> markers(IProject project) {
            order.add("markers");
            if (markerFailure != null) throw markerFailure;
            return markers;
        }
    }

    @Before
    public void fixture() throws Exception {
        root = tmp.newFolder("P").toPath();
        writeConfiguration("<commonModules>CommonModule.Есть</commonModules>");
        Files.createDirectories(root.resolve("src/CommonModules/Есть"));
        when(ref.getName()).thenReturn("Demo");
    }

    private void writeConfiguration(String children) throws Exception {
        write("src/Configuration/Configuration.mdo", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<mdclass:Configuration xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" uuid=\"" + UUID_A + "\">\n"
            + "  <name>P</name>\n  <defaultLanguage>Language.Русский</defaultLanguage>\n"
            + "  <languages uuid=\"c51308d0\">\n    <name>Русский</name>\n  </languages>\n  " + children + "\n"
            + "</mdclass:Configuration>\n");
    }

    private void write(String relative, String text) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void runtimeVersionMismatch_warns() throws Exception {
        write("DT-INF/PROJECT.PMF", "Manifest-Version: 1.0\r\nRuntime-Version: 8.5.1\r\n");
        when(ref.getVersion()).thenReturn("8.3.27.2214");
        var report = run(PLAIN);
        assertFalse(report.refused());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("8.5.1") && w.contains("8.3.27.2214")));
        when(ref.getVersion()).thenReturn("8.5.1.1423");
        assertFalse(run(PLAIN).warnings().stream().anyMatch(w -> w.contains("Runtime-Version")));
    }

    private IProject project() {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P");
        when(project.getLocation()).thenReturn(new org.eclipse.core.runtime.Path(root.toString()));
        return project;
    }

    private Report run(DeployOptions options) {
        return new DeployPrecheck(sources).run(project(), ref, options);
    }

    private static CheckMarker marker(String severity, String raw, String code, String message) {
        return new CheckMarker("id", "P", "src/CommonModules/Есть/Module.bsl", 7, severity, "BslEditor", "other",
            message, null, raw, code, false, null, false);
    }

    @Test
    public void modelLag_refused() {
        String path = "src/Configuration/SessionModule.bsl";
        sources.lag = new ModelLagCheck.Result(1, List.of(path), null);
        Report report = run(PLAIN);
        assertTrue(report.refusal().contains(path));
        assertEquals(1, report.toMap().get("modelLagCount"));
        Report skipped = run(new DeployOptions(DeployMode.INCREMENTAL, false, true));
        assertFalse(skipped.refused());
        assertEquals(List.of(path), skipped.toMap().get("modelLagFiles"));
        assertTrue(skipped.warnings().stream().anyMatch(w -> w.contains("skipPrecheck")));
    }

    // ---- режим загрузки ----

    @Test
    public void sameUuid_isIncremental() {
        Report r = run(PLAIN);
        assertEquals(LoadMode.INCREMENTAL, r.loadMode());
        assertFalse(r.refusal(), r.refused());
    }

    @Test
    public void projectUuidDiffersFromSnapshot_isFull() {
        sources.extension = true;
        sources.previous = Previous.recorded(UUID_B);
        assertEquals(LoadMode.FULL, run(PLAIN).loadMode());
    }

    @Test
    public void uuidCompare_ignoresCase() {
        sources.previous = Previous.recorded(UUID_A.toUpperCase(java.util.Locale.ROOT));
        assertEquals(LoadMode.INCREMENTAL, run(PLAIN).loadMode());
    }

    /** Живой сценарий нового uuid в ibases.v8i: снимка для такой базы нет, EDT пойдёт в полную загрузку. */
    @Test
    public void noSnapshot_isFull_refusedOnConfiguration() {
        sources.previous = Previous.none();
        Report r = run(PLAIN);
        assertEquals(LoadMode.FULL, r.loadMode());
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("allowFullLoad"));
    }

    @Test
    public void configurationProject_full_refusedWithoutAllowFullLoad() {
        sources.previous = Previous.recorded(UUID_B);
        Report r = run(PLAIN);
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("allowFullLoad"));
        assertTrue(r.refusal(), r.refusal().contains(UUID_B));

        assertFalse(run(new DeployOptions(DeployMode.INCREMENTAL, true, false)).refused());
    }

    /** skipPrecheck снимает проверки кода, но не разрешает заменить основную конфигурацию. */
    @Test
    public void skipPrecheck_doesNotAllowFullLoadIntoConfiguration() {
        sources.previous = Previous.recorded(UUID_B);
        assertTrue(run(new DeployOptions(DeployMode.INCREMENTAL, false, true)).refused());
    }

    @Test
    public void newExtension_full_warnsOnly() {
        sources.extension = true;
        sources.previous = Previous.none();
        Report r = run(PLAIN);
        assertEquals(LoadMode.FULL, r.loadMode());
        assertFalse(r.refusal(), r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("full load"));
    }

    @Test
    public void loadMode_unknownOnOldBranch_doesNotRefuse() {
        sources.previous = Previous.unavailable("в этой версии EDT нет API");
        Report r = run(PLAIN);
        assertEquals(LoadMode.UNKNOWN, r.loadMode());
        assertFalse(r.refusal(), r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("в этой версии EDT нет API"));
    }

    /** API есть, но сбоит: неизвестный режим может оказаться полной загрузкой. Отказ, а у расширения предупреждение. */
    @Test
    public void previousThrows_refusedOnConfiguration() {
        DeployPrecheck.Sources failing = new FakeSources() {
            @Override public Previous previous(IProject project, InfobaseReference infobase) {
                throw new IllegalStateException("сбой");
            }
        };
        Report r = new DeployPrecheck(failing).run(project(), ref, PLAIN);
        assertEquals(LoadMode.UNKNOWN, r.loadMode());
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("режим загрузки не определён"));
        assertTrue(r.refusal(), r.refusal().contains("allowFullLoad"));
        assertTrue(r.refusal(), r.refusal().contains("сбой"));
    }

    @Test
    public void failedStatus_refused_notBySkip_butByAllowFullLoad() {
        sources.previous = Previous.failed("сервис синхронизации EDT пока недоступен");
        assertTrue(run(PLAIN).refused());
        assertTrue(run(new DeployOptions(DeployMode.INCREMENTAL, false, true)).refused());
        assertFalse(run(new DeployOptions(DeployMode.INCREMENTAL, true, false)).refused());
    }

    @Test
    public void failedStatus_onExtension_warnsOnly() {
        sources.extension = true;
        sources.previous = Previous.failed("сервис синхронизации EDT пока недоступен");
        Report r = run(PLAIN);
        assertEquals(LoadMode.UNKNOWN, r.loadMode());
        assertFalse(r.refusal(), r.refused());
    }

    /** Тип проекта неизвестен: текста про конфигурацию нет, отказ по маркерам и полной загрузке остаётся. */
    @Test
    public void unknownProjectType_warnsAndKeepsRefusals() {
        sources.extension = null;
        sources.markers.add(marker("error", "ERRORS", "wrong-grammar-order", "Ожидается выражение"));
        Report r = run(PLAIN);
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("project type not determined"));
        assertFalse(r.warnings().toString(), r.warnings().toString().contains("configuration project"));
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("Ожидается выражение"));

        sources.markers.clear();
        sources.previous = Previous.recorded(UUID_B);
        Report full = run(PLAIN);
        assertTrue(full.refused());
        assertFalse(full.refusal(), full.refusal().contains("is a configuration project"));
    }

    /** Смена UUID за время ожиданий: под замком тот же отказ. */
    @Test
    public void recheck_uuidChanged_refused() {
        DeployPrecheck precheck = new DeployPrecheck(sources);
        assertFalse(precheck.run(project(), ref, PLAIN).refused());
        sources.previous = Previous.recorded(UUID_B);
        DeployPrecheck.LoadCheck check = precheck.recheckLoadMode(project(), ref, PLAIN);
        assertEquals(LoadMode.FULL, check.mode());
        assertTrue(check.refusal(), check.refusal().contains("allowFullLoad"));
        assertNull(precheck.recheckLoadMode(project(), ref,
            new DeployOptions(DeployMode.INCREMENTAL, true, false)).refusal());
    }

    @Test
    public void changedResources_inReport() {
        sources.changed.add("/P/src/a.bsl");
        assertEquals(List.of("/P/src/a.bsl"), run(PLAIN).changedResources());
    }

    @Test
    public void refreshFailure_warns() {
        DeployPrecheck.Sources failing = new FakeSources() {
            @Override public List<String> refresh(IProject project, List<String> warnings) {
                throw new IllegalStateException("рефреш");
            }
        };
        Report r = new DeployPrecheck(failing).run(project(), ref, PLAIN);
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("рефреш"));
    }

    /** Символ, недопустимый в пути: сбой проверки ссылок не роняет предпроверку. */
    @Test
    public void invalidPathInReference_doesNotThrow() throws Exception {
        writeConfiguration("<commonModules>CommonModule.a*b</commonModules>");
        assertNotNull(run(PLAIN));
    }

    @Test
    public void explicitFullMode_isFull() {
        sources.extension = true;
        assertEquals(LoadMode.FULL, run(new DeployOptions(DeployMode.FULL, false, false)).loadMode());
    }

    // ---- висячие ссылки ----

    @Test
    public void danglingRefInConfigurationMdo_refused() throws Exception {
        writeConfiguration("<commonModules>CommonModule.X</commonModules>");
        Report r = run(PLAIN);
        assertEquals(r.danglingRefs().toString(), 1, r.danglingRefs().size());
        assertTrue(r.danglingRefs().get(0), r.danglingRefs().get(0).contains("<commonModules>CommonModule.X"));
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("<commonModules>CommonModule.X"));
    }

    @Test
    public void languageInsideConfigurationMdo_isNotDangling() {
        assertEquals(List.of(), run(PLAIN).danglingRefs());
    }

    @Test
    public void danglingDefaultForm_refused() throws Exception {
        write("src/Catalogs/Товары/Товары.mdo", "<mdclass:Catalog uuid=\"1\"><name>Товары</name>"
            + "<defaultObjectForm>Catalog.Товары.Form.Нет</defaultObjectForm>"
            + "<forms uuid=\"2\"><name>Другая</name></forms></mdclass:Catalog>");
        Report r = run(PLAIN);
        assertTrue(r.danglingRefs().toString(), r.danglingRefs().toString().contains("defaultObjectForm"));
        assertTrue(r.refused());
    }

    @Test
    public void defaultFormInForms_ok() throws Exception {
        write("src/Catalogs/Товары/Товары.mdo", "<mdclass:Catalog uuid=\"1\"><name>Товары</name>"
            + "<defaultObjectForm>Catalog.Товары.Form.Есть</defaultObjectForm>"
            + "<forms uuid=\"2\">\n  <name>Есть</name>\n</forms></mdclass:Catalog>");
        assertEquals(List.of(), run(PLAIN).danglingRefs());
    }

    @Test
    public void defaultFormDirectory_ok() throws Exception {
        write("src/Catalogs/Товары/Товары.mdo", "<mdclass:Catalog uuid=\"1\"><name>Товары</name>"
            + "<defaultListForm>Catalog.Товары.Form.Каталог</defaultListForm></mdclass:Catalog>");
        Files.createDirectories(root.resolve("src/Catalogs/Товары/Forms/Каталог"));
        assertEquals(List.of(), run(PLAIN).danglingRefs());
    }

    /** У заимствованного объекта форма живёт в основной конфигурации: это не висячая ссылка. */
    @Test
    public void adoptedObject_defaultFormNotChecked() throws Exception {
        write("src/Catalogs/Товары/Товары.mdo", "<mdclass:Catalog uuid=\"1\"><name>Товары</name>"
            + "<objectBelonging>Adopted</objectBelonging>"
            + "<defaultObjectForm>Catalog.Товары.Form.Базовая</defaultObjectForm></mdclass:Catalog>");
        assertEquals(List.of(), run(PLAIN).danglingRefs());
    }

    @Test
    public void compositeStringWithoutLength_warnsOnly() throws Exception {
        write("src/Catalogs/Товары/Товары.mdo", "<mdclass:Catalog uuid=\"1\"><attributes><type>"
            + "<types>String</types><types>CatalogRef.Товары</types><stringQualifiers/></type></attributes></mdclass:Catalog>");
        Report r = run(PLAIN);
        assertFalse(r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("src/Catalogs/Товары/Товары.mdo"));
    }

    @Test
    public void compositeStringWithLength_andPlainString_silent() throws Exception {
        write("src/Catalogs/Товары/Товары.mdo", "<mdclass:Catalog uuid=\"1\"><attributes><type>"
            + "<types>String</types><types>CatalogRef.Товары</types><stringQualifiers><length>10</length></stringQualifiers>"
            + "</type></attributes><attributes><type><types>String</types><stringQualifiers/></type></attributes>"
            + "</mdclass:Catalog>");
        assertFalse(run(PLAIN).warnings().toString(), run(PLAIN).warnings().toString().contains("composite"));
    }

    // ---- маркеры ----

    @Test
    public void compileBlocker_onExtension_refused() {
        sources.extension = true;
        sources.markers.add(marker("error", "ERRORS", "wrong-grammar-order", "Ожидается выражение"));
        Report r = run(PLAIN);
        assertEquals(1, r.blockers().size());
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("Ожидается выражение"));
        assertTrue(r.refusal(), r.refusal().contains("skipPrecheck"));
    }

    /** Неопределённый символ с реальным контекстом блокирует при любой серьёзности. */
    @Test
    public void undefinedSymbol_onExtension_refused() {
        sources.extension = true;
        for (String[] severity : new String[][] {{"info", "TRIVIAL"}, {"warning", "MINOR"}, {"error", "ERRORS"}}) {
            sources.markers.clear();
            sources.markers.add(marker(severity[0], severity[1], "undefined-variable",
                "Переменная 'Т' не определена [Сервер, Тонкий клиент]"));
            Report r = run(PLAIN);
            assertEquals(severity[0], 1, r.blockers().size());
            assertTrue(severity[0], r.refused());
        }
    }

    @Test
    public void envRisk_warnsOnly() {
        sources.extension = true;
        sources.markers.add(marker("warning", "MINOR", "undefined-type", "Тип 'Х' не определён [Web-клиент]"));
        Report r = run(PLAIN);
        assertEquals(List.of(), r.blockers());
        assertFalse(r.refusal(), r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("env-risk"));
    }

    @Test
    public void strongWarning_listedNotRefused() {
        sources.extension = true;
        sources.markers.add(marker("error", "MAJOR", "unknown-method-property", "Свойство объекта не обнаружено"));
        Report r = run(PLAIN);
        assertFalse(r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("Свойство объекта не обнаружено"));
    }

    @Test
    public void configurationProject_compileMarkers_warnOnly() {
        sources.markers.add(marker("error", "ERRORS", "wrong-grammar-order", "Ожидается выражение"));
        Report r = run(PLAIN);
        assertFalse(r.refusal(), r.refused());
        assertEquals(1, r.blockers().size());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("Ожидается выражение"));
    }

    /** Основная конфигурация с висячей ссылкой: отказ только по ссылке, маркеры в нём блокерами не названы. */
    @Test
    public void configurationProject_dangling_refusalListsOnlyDangling() throws Exception {
        writeConfiguration("<commonModules>CommonModule.X</commonModules>");
        sources.markers.add(marker("error", "ERRORS", "wrong-grammar-order", "Ожидается выражение"));
        Report r = run(PLAIN);
        assertTrue(r.refused());
        assertFalse(r.refusal(), r.refusal().contains("Ожидается выражение"));
    }

    @Test
    public void markerReadFailure_warnsAndContinues() {
        sources.extension = true;
        sources.markerFailure = new IllegalStateException("хранилище маркеров недоступно");
        Report r = run(PLAIN);
        assertFalse(r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("хранилище маркеров недоступно"));
    }

    @Test
    public void skipPrecheck_bypassesAndLists() throws Exception {
        sources.extension = true;
        writeConfiguration("<commonModules>CommonModule.X</commonModules>");
        sources.markers.add(marker("error", "ERRORS", "wrong-grammar-order", "Ожидается выражение"));
        Report r = run(new DeployOptions(DeployMode.INCREMENTAL, false, true));
        assertFalse(r.refusal(), r.refused());
        assertNull(r.refusal());
        assertEquals(1, r.blockers().size());
        assertEquals(1, r.danglingRefs().size());
        String warnings = r.warnings().toString();
        assertTrue(warnings, warnings.contains("skipPrecheck"));
        assertTrue(warnings, warnings.contains("Ожидается выражение"));
        assertTrue(warnings, warnings.contains("CommonModule.X"));
    }

    // ---- порядок и ожидания ----

    @Test
    public void order_refreshModelFlowModeMarkers() {
        run(PLAIN);
        assertEquals(List.of("refresh", "model", "flow", "mode", "markers"), sources.order);
    }

    @Test
    public void waitsNotFinished_warnNotRefuse() {
        sources.model = "модель не успела";
        sources.flow = "EDT синхронизирует базу";
        Report r = run(PLAIN);
        assertFalse(r.refused());
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("модель не успела"));
        assertTrue(r.warnings().toString(), r.warnings().toString().contains("EDT синхронизирует базу"));
    }

    @Test
    public void noConfigurationMdo_refusedOnConfiguration_warnsOnExtension() throws Exception {
        Files.delete(root.resolve("src/Configuration/Configuration.mdo"));
        Report r = run(PLAIN);
        assertEquals(LoadMode.UNKNOWN, r.loadMode());
        assertTrue(r.refused());
        assertTrue(r.refusal(), r.refusal().contains("режим загрузки не определён"));
        assertTrue(r.refusal(), r.refusal().contains("allowFullLoad"));

        sources.extension = true;
        assertFalse(run(PLAIN).refused());
    }

    @Test
    public void reportMap_hasBriefFields() {
        sources.extension = true;
        sources.markers.add(marker("warning", "MINOR", "undefined-type", "Тип 'Х' не определён [Web-клиент]"));
        var map = run(PLAIN).toMap();
        assertEquals("incremental", map.get("loadMode"));
        assertEquals(0, map.get("compileBlockers"));
        assertNotNull(map.get("warnings"));
    }
}
