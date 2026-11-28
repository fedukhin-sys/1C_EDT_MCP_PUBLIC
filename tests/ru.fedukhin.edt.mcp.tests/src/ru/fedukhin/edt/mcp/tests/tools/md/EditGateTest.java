package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.model.EditingMode;
import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate;
import ru.fedukhin.edt.mcp.tools.md.internal.EditGate.EditingPolicy;
import ru.fedukhin.edt.mcp.tools.md.internal.EditTarget;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;

public class EditGateTest {

    private final IProject project = mock(IProject.class);
    private final EObject object = mock(EObject.class);

    /** Политика с фиксированным ответом и счётчиком обращений. */
    private static final class Policy implements EditingPolicy {
        final boolean edit;
        final boolean delete;
        final RuntimeException failure;
        int asked;
        final List<String> calls = new ArrayList<>();

        Policy(boolean edit, boolean delete, RuntimeException failure) {
            this.edit = edit;
            this.delete = delete;
            this.failure = failure;
        }

        @Override
        public boolean canEdit(EObject o) {
            asked++;
            calls.add("edit");
            if (failure != null) throw failure;
            return edit;
        }

        @Override
        public boolean canDelete(EObject o) {
            asked++;
            calls.add("delete");
            if (failure != null) throw failure;
            return delete;
        }
    }

    private static Policy allows() {
        return new Policy(true, true, null);
    }

    private static Policy forbids() {
        return new Policy(false, false, null);
    }

    /** Гейт, где в модели лежит только один объект с данным FQN. */
    private EditGate gate(EditingPolicy policy, String knownFqn, boolean extension) {
        return new EditGate(
            (p, target, check) -> check.apply(target.topFqn().equals(knownFqn) ? object : null),
            () -> policy, p -> extension);
    }

    private static IFile fileAt(String fullPath) {
        IFile f = mock(IFile.class);
        when(f.getFullPath()).thenReturn(new Path(fullPath));
        return f;
    }

    @Test
    public void locked_refused() throws Exception {
        try {
            gate(forbids(), "Catalog.Товары", false).requireEditable(project, "Catalog.Товары");
            fail("объект на поддержке обязан дать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Catalog.Товары"));
            assertTrue(e.getMessage(), e.getMessage().contains("на поддержке, не редактируется"));
        }
    }

    @Test
    public void editable_passes() throws Exception {
        Policy policy = allows();
        assertNull(gate(policy, "Catalog.Товары", false).requireEditable(project, "Catalog.Товары"));
        assertEquals(1, policy.asked);
    }

    @Test
    public void checkThrows_onResolvedObject_refused() throws Exception {
        try {
            gate(new Policy(true, true, new IllegalStateException("сбой EDT")), "Catalog.Товары", false)
                .requireEditable(project, "Catalog.Товары");
            fail("объект есть, права неизвестны: писать вслепую нельзя");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("сбой EDT"));
            assertTrue(e.getMessage(), e.getMessage().contains("Ничего не записано"));
        }
    }

    @Test
    public void serviceMissing_allowsWithWarning() throws Exception {
        EditGate nullService = new EditGate((p, t, c) -> c.apply(object), () -> null, p -> false);
        assertNotNull(nullService.requireEditable(project, "Catalog.Товары"));

        EditGate failingLookup = new EditGate((p, t, c) -> c.apply(object), () -> {
            throw new NoClassDefFoundError("IModelEditingSupport");
        }, p -> false);
        String warning = failingLookup.requireEditable(project, "Catalog.Товары");
        assertTrue(warning, warning.contains("IModelEditingSupport"));
        assertTrue(warning, warning.contains("не проверена"));
    }

    /** На старой ветке у сервиса другая форма: это «сервиса нет», а не падение. */
    @Test
    public void reflectiveWrap_missingMethodIsMissingService() throws Exception {
        try {
            EditGate.ReflectiveEditingPolicy.wrap(new Object(), Runnable.class, EditingMode.class);
            fail();
        } catch (NoSuchMethodException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("canEdit"));
        }
    }

    @Test
    public void reflectiveWrap_passesDirectModeAndUnwrapsFailure() throws Exception {
        List<EditingMode> modes = new ArrayList<>();
        IModelEditingSupport service = new IModelEditingSupport() {
            @Override
            public boolean canEdit(EObject o, EditingMode mode) {
                modes.add(mode);
                return false;
            }

            @Override
            public boolean canDelete(EObject o, EditingMode mode) {
                throw new IllegalArgumentException("из EDT");
            }
        };
        EditingPolicy policy = EditGate.ReflectiveEditingPolicy.wrap(service, IModelEditingSupport.class, EditingMode.class);
        assertFalse(policy.canEdit(object));
        assertEquals(List.of(EditingMode.DIRECT), modes);
        try {
            policy.canDelete(object);
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("из EDT"));
        }
    }

    @Test
    public void unresolvedFile_allowsWithWarning() throws Exception {
        Policy policy = forbids();
        // Вне src: не сопоставляется.
        String outside = gate(policy, "x", false).requireEditable(project, fileAt("/P/bin/x.mdo"));
        assertTrue(outside, outside.contains("/P/bin/x.mdo"));
        // Сопоставился, но объекта в модели нет.
        String absent = gate(policy, "x", false).requireEditable(project, fileAt("/P/src/Catalogs/Нет/Нет.mdo"));
        assertTrue(absent, absent.contains("Catalog.Нет"));
        assertEquals("нерезолвленное не судится", 0, policy.asked);
    }

    @Test
    public void extensionObject_passes() throws Exception {
        Policy policy = forbids();
        EditGate gate = gate(policy, "Catalog.Товары", true);
        assertNull(gate.requireEditable(project, "Catalog.Товары"));
        assertNull(gate.requireEditable(project, fileAt("/Ext/src/Catalogs/Товары/Товары.mdo")));
        assertNull(gate.requireEditable(project, fileAt("/Ext/bin/x.mdo")));
        assertNull(gate.requireEditable(project, object));
        assertNull(gate.requireDeletable(project, object));
        assertEquals("у расширения нет поставки: сервис не спрашивается", 0, policy.asked);
    }

    @Test
    public void delete_usesCanDelete() throws Exception {
        Policy editOnly = new Policy(true, false, null);
        try {
            gate(editOnly, "Catalog.Товары", false).requireDeletable(project, "Catalog.Товары");
            fail("редактировать можно, удалять нельзя");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("удалять нельзя"));
        }
        assertEquals(List.of("delete"), editOnly.calls);

        Policy deleteOnly = new Policy(false, true, null);
        assertNull(gate(deleteOnly, "Catalog.Товары", false).requireDeletable(project, object));
        assertEquals(List.of("delete"), deleteOnly.calls);
    }

    /** Порядок «резолв, потом суждение»: опечатка не превращается в «объект на поддержке». */
    @Test
    public void resolveBeforeGate_typoIsNotForbidden() throws Exception {
        Policy policy = forbids();
        assertNull(gate(policy, "Catalog.Товары", false).requireEditable(project, "Catalog.Опечатка"));
        assertEquals(0, policy.asked);
    }

    @Test
    public void modelFailure_allowsWithWarning() throws Exception {
        EditGate gate = new EditGate((p, t, c) -> {
            throw new IllegalStateException("проект закрыт");
        }, () -> forbids(), p -> false);
        String warning = gate.requireEditable(project, "Catalog.Товары");
        assertTrue(warning, warning.contains("проект закрыт"));
    }

    @Test
    public void proxyObject_notJudged() throws Exception {
        when(object.eIsProxy()).thenReturn(true);
        Policy policy = forbids();
        assertNull(gate(policy, "Catalog.Товары", false).requireEditable(project, "Catalog.Товары"));
        assertEquals(0, policy.asked);
    }

    @Test
    public void warning_reachesToolWarnings() throws Exception {
        ToolWarnings.begin();
        try {
            gate(allows(), "x", false).requireEditable(project, fileAt("/P/bin/x.mdo"));
            gate(allows(), "x", false).requireEditable(project, fileAt("/P/bin/x.mdo"));
        } finally {
            List<String> warnings = ToolWarnings.end();
            assertEquals("повтор схлопнут: " + warnings, 1, warnings.size());
            assertTrue(warnings.get(0), warnings.get(0).contains("/P/bin/x.mdo"));
        }
    }

    /** Верхний объект найден, выбор формы упал: права неизвестны, писать нельзя. */
    @Test
    public void pickFailure_onFoundObject_refused() throws Exception {
        EObject brokenOwner = mock(EObject.class);
        when(brokenOwner.eClass()).thenThrow(new IllegalStateException("сбой модели"));
        EditGate gate = new EditGate((p, target, check) -> check.apply(brokenOwner), () -> allows(), p -> false);
        try {
            gate.requireEditable(project, fileAt("/P/src/Catalogs/X/Forms/Y/Form.form"));
            fail("объект найден: сбой обязан дать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Catalog.X.Form.Y"));
            assertTrue(e.getMessage(), e.getMessage().contains("сбой модели"));
        }
    }

    /** Чтение упало до нахождения объекта: запрета нет, запись идёт с предупреждением. */
    @Test
    public void modelFailureBeforeObjectFound_allowsWithWarning() throws Exception {
        EditGate gate = new EditGate((p, target, check) -> {
            throw new IllegalStateException("транзакция не открылась");
        }, () -> forbids(), p -> false);
        String warning = gate.requireEditable(project, fileAt("/P/src/Catalogs/X/Forms/Y/Form.form"));
        assertTrue(warning, warning.contains("транзакция не открылась"));
    }

    // ---------------------------------------------------------------- поиск сервиса

    /** Стоит вместо V8CorePlugin: что отдаст инжектор, задаёт тест. */
    public static final class FakePlugin {
        static RuntimeException failure;
        static Object service;

        public static FakePlugin getDefault() {
            return new FakePlugin();
        }

        public FakeInjector getInjector() {
            return new FakeInjector();
        }
    }

    /** Намеренно не com.google.inject.Injector: каст к нему сломал бы поиск. */
    public static final class FakeInjector {
        public Object getInstance(Class<?> type) {
            if (FakePlugin.failure != null) {
                throw FakePlugin.failure;
            }
            return FakePlugin.service;
        }
    }

    /** Плагин без инжектора: API на этой ветке другой. */
    public static final class PluginWithoutInjector {
        public static PluginWithoutInjector getDefault() {
            return new PluginWithoutInjector();
        }
    }

    private static EditGate.ReflectiveEditingPolicy.ClassSource classes(Class<?> plugin) {
        return name -> {
            switch (name) {
                case "com._1c.g5.v8.dt.core.model.IModelEditingSupport": return IModelEditingSupport.class;
                case "com._1c.g5.v8.dt.core.model.EditingMode": return EditingMode.class;
                case "com._1c.g5.v8.dt.internal.core.V8CorePlugin": return plugin;
                default: throw new ClassNotFoundException(name);
            }
        };
    }

    private static final IModelEditingSupport FORBIDS = new IModelEditingSupport() {
        @Override public boolean canEdit(EObject o, EditingMode mode) { return false; }
        @Override public boolean canDelete(EObject o, EditingMode mode) { return false; }
    };

    @Test
    public void lookup_goodServiceThroughForeignInjectorType() throws Exception {
        FakePlugin.failure = null;
        FakePlugin.service = FORBIDS;
        EditingPolicy policy = EditGate.ReflectiveEditingPolicy.fromClasses(classes(FakePlugin.class));
        assertFalse(policy.canEdit(object));
    }

    @Test
    public void lookup_noApi_isMissingService() throws Exception {
        try {
            EditGate.ReflectiveEditingPolicy.fromClasses(name -> {
                throw new ClassNotFoundException(name);
            });
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("IModelEditingSupport"));
        }
        try {
            EditGate.ReflectiveEditingPolicy.fromClasses(classes(PluginWithoutInjector.class));
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("getInjector"));
        }
    }

    @Test
    public void lookup_noBinding_isMissingService() throws Exception {
        FakePlugin.service = null;
        FakePlugin.failure = new com.google.inject.ConfigurationException(java.util.List.of());
        try {
            EditGate.ReflectiveEditingPolicy.fromClasses(classes(FakePlugin.class));
            fail();
        } catch (IllegalStateException expected) {
            assertTrue(String.valueOf(expected.getMessage()), expected.getCause() instanceof com.google.inject.ConfigurationException);
        } finally {
            FakePlugin.failure = null;
        }
    }

    /** API есть, сервис падает иначе: это не «нет сервиса», гейт не выключается. */
    @Test
    public void lookup_serviceFailsOtherwise_refusesOnFoundObject() throws Exception {
        FakePlugin.service = null;
        FakePlugin.failure = new IllegalArgumentException("сервис сломан");
        try {
            EditingPolicy policy = EditGate.ReflectiveEditingPolicy.fromClasses(classes(FakePlugin.class));
            EditGate gate = new EditGate((p, target, check) -> check.apply(target.topFqn().equals("Catalog.X") ? object : null),
                () -> policy, p -> false);
            try {
                gate.requireEditable(project, "Catalog.X");
                fail("молчаливое выключение гейта недопустимо");
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("сервис сломан"));
            }
            assertNull("опечатка всё равно не запрет", gate.requireEditable(project, "Catalog.Опечатка"));
        } finally {
            FakePlugin.failure = null;
        }
    }

    @Test
    public void lookup_nullService_refusesOnFoundObject() throws Exception {
        FakePlugin.failure = null;
        FakePlugin.service = null;
        EditingPolicy policy = EditGate.ReflectiveEditingPolicy.fromClasses(classes(FakePlugin.class));
        try {
            policy.canEdit(object);
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не отвечает"));
        }
    }

    // ---------------------------------------------------------------- BM-маршрут

    @SuppressWarnings("unchecked")
    @Test
    public void modelResolver_judgesInsideReadOnlyTransaction() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        IBmTransaction txn = mock(IBmTransaction.class);
        IBmObject top = mock(IBmObject.class);
        when(txn.getTopObjectByFqn("Catalog.Товары")).thenReturn(top);
        AtomicBoolean inTask = new AtomicBoolean();
        when(models.executeReadOnlyTask(any(IProject.class), any(IBmSingleNamespaceTask.class)))
            .thenAnswer(inv -> {
                inTask.set(true);
                try {
                    return ((IBmSingleNamespaceTask<Object>) inv.getArgument(1)).execute(txn);
                } finally {
                    inTask.set(false);
                }
            });
        List<Boolean> askedInTask = new ArrayList<>();
        EditingPolicy policy = new EditingPolicy() {
            @Override
            public boolean canEdit(EObject o) {
                assertSame(top, o);
                askedInTask.add(inTask.get());
                return false;
            }

            @Override
            public boolean canDelete(EObject o) {
                return true;
            }
        };
        try {
            new EditGate(EditGate.modelResolver(models), () -> policy, p -> false)
                .requireEditable(project, "Catalog.Товары");
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Catalog.Товары"));
        }
        assertEquals("суждение внутри read-транзакции", List.of(true), askedInTask);
        verify(models, never()).getGlobalEditingContext();
    }

    /** Отказ приходит раньше глобального контекста редактирования. */
    @SuppressWarnings("unchecked")
    @Test
    public void executor_refusalBeforeTransaction() throws Exception {
        IBmModelManager models = mock(IBmModelManager.class);
        BmPersistentExecutor executor = new BmPersistentExecutor(models, gate(forbids(), "Catalog.Товары", false));
        try {
            executor.requireEditable(project, "Catalog.Товары");
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("на поддержке"));
        }
        verify(models, never()).getGlobalEditingContext();
    }

    // ---------------------------------------------------------------- редактор

    private static final String MDO = "<mdclass:Catalog xmlns:mdclass=\"urn:m\"><name>Товары</name></mdclass:Catalog>";

    @Test
    public void mdoEditor_locked_refusedBeforeAnyIo() throws Exception {
        IFile file = fileAt("/P/src/Catalogs/Товары/Товары.mdo");
        when(file.getProject()).thenReturn(project);
        when(file.getContents()).thenAnswer(inv -> (InputStream) new ByteArrayInputStream(MDO.getBytes(StandardCharsets.UTF_8)));

        MdoFileEditor editor = new MdoFileEditor(null, gate(forbids(), "Catalog.Товары", false));
        try {
            editor.addMdObjectAttribute(file, new MdoFileEditor.MdAttributeSpec("Новый", "String(10)"));
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("на поддержке"));
        }
        verify(file, never()).getContents();
        verify(file, never()).setContents(any(InputStream.class), anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void mdoEditor_editable_writes() throws Exception {
        IFile file = fileAt("/P/src/Catalogs/Товары/Товары.mdo");
        when(file.getProject()).thenReturn(project);
        when(file.getContents()).thenAnswer(inv -> (InputStream) new ByteArrayInputStream(MDO.getBytes(StandardCharsets.UTF_8)));
        AtomicBoolean written = new AtomicBoolean();
        doAnswer(inv -> {
            written.set(true);
            return null;
        }).when(file).setContents(any(InputStream.class), anyBoolean(), anyBoolean(), any(IProgressMonitor.class));

        new MdoFileEditor(null, gate(allows(), "Catalog.Товары", false))
            .addMdObjectAttribute(file, new MdoFileEditor.MdAttributeSpec("Новый", "String(10)"));
        assertTrue(written.get());
    }

    // ---------------------------------------------------------------- цель по пути

    private static EditTarget target(String path) {
        return EditTarget.ofFile(fileAt(path));
    }

    @Test
    public void target_mapsFilesToObjects() {
        assertEquals("Catalog.X", target("/P/src/Catalogs/X/X.mdo").topFqn());
        assertEquals("Catalog.X", target("/P/src/Catalogs/X/ObjectModule.bsl").topFqn());
        assertEquals("CommonModule.М", target("/P/src/CommonModules/М/Module.bsl").topFqn());
        assertEquals("Configuration", target("/P/src/Configuration/Configuration.mdo").topFqn());
        assertEquals("Configuration", target("/P/src/Configuration/ManagedApplicationModule.bsl").topFqn());
        assertEquals("BusinessProcess.Б", target("/P/src/BusinessProcesses/Б/Б.mdo").topFqn());
        assertEquals("ChartOfAccounts.П", target("/P/src/ChartsOfAccounts/П/П.mdo").topFqn());
        assertEquals("CommonForm.Ф", target("/P/src/CommonForms/Ф/Form.form").topFqn());
        assertEquals("HTTPService.С", target("/P/src/HTTPServices/С/Module.bsl").topFqn());
        assertEquals("FilterCriterion.К", target("/P/src/FilterCriteria/К/К.mdo").topFqn());
        assertNull(target("/P/bin/X.mdo"));
        assertNull(target("/P/src/X.mdo"));
    }

    @Test
    public void target_nestedSubsystemJudgedByOwnRecord() {
        assertEquals("Subsystem.A", target("/P/src/Subsystems/A/A.mdo").topFqn());
        assertEquals("Subsystem.A.Subsystem.B", target("/P/src/Subsystems/A/Subsystems/B/B.mdo").topFqn());
        assertEquals("Subsystem.A.Subsystem.B.Subsystem.C",
            target("/P/src/Subsystems/A/Subsystems/B/Subsystems/C/C.mdo").topFqn());
    }

    @Test
    public void target_formAndTemplateAreNested() {
        EditTarget form = target("/P/src/Catalogs/X/Forms/Y/Form.form");
        assertEquals("Catalog.X", form.topFqn());
        assertEquals("forms", form.nestedFeature());
        assertEquals("Y", form.nestedName());
        assertEquals("Catalog.X.Form.Y", form.displayName());
        assertEquals("Catalog.X.Form.Y", target("/P/src/Catalogs/X/Forms/Y/Module.bsl").displayName());

        EditTarget template = target("/P/src/Reports/X/Templates/T/Template.dcs");
        assertEquals("Report.X", template.topFqn());
        assertEquals("templates", template.nestedFeature());
    }

    /** Настоящая EMF-модель: форма судится сама, новая форма или чужой вид объекта судит владелец. */
    @Test
    public void target_pick_findsNestedElementOrFallsBackToOwner() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("t");
        pkg.setNsURI("urn:t");
        EClass form = f.createEClass();
        form.setName("Form");
        EAttribute name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        form.getEStructuralFeatures().add(name);
        EClass owner = f.createEClass();
        owner.setName("Owner");
        EReference forms = f.createEReference();
        forms.setName("forms");
        forms.setEType(form);
        forms.setContainment(true);
        forms.setUpperBound(-1);
        owner.getEStructuralFeatures().add(forms);
        pkg.getEClassifiers().add(form);
        pkg.getEClassifiers().add(owner);

        EObject top = EcoreUtil.create(owner);
        EObject y = EcoreUtil.create(form);
        y.eSet(name, "Y");
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) top.eGet(forms);
        list.add(y);

        assertSame(y, target("/P/src/Catalogs/X/Forms/Y/Form.form").pick(top));
        assertSame("новой формы ещё нет", top, target("/P/src/Catalogs/X/Forms/Новая/Form.form").pick(top));
        assertSame("макетов у класса нет", top, target("/P/src/Catalogs/X/Templates/T/Template.mxlx").pick(top));
        assertSame(top, target("/P/src/Catalogs/X/X.mdo").pick(top));
        assertNull(target("/P/src/Catalogs/X/Forms/Y/Form.form").pick(null));
    }
}
