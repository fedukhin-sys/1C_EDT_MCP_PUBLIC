package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com._1c.g5.v8.dt.platform.version.Version;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IFile;
import com._1c.g5.v8.bm.core.IBmObject;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertThrows;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import java.lang.reflect.Method;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.form.CreateFormTool;

/** Шаблон управляемой формы для разных видов метаданных и версий платформы. */
public class CreateFormToolTest {
    private String xml(String kind, String version, String requested) throws Exception {
        Method mode = CreateFormTool.class.getDeclaredMethod("openingMode", String.class, Version.class, Object.class);
        Method render = CreateFormTool.class.getDeclaredMethod("renderForm", String.class, String.class, String.class);
        mode.setAccessible(true);
        render.setAccessible(true);
        return (String) render.invoke(null, kind, "Пример", mode.invoke(null, kind, Version.create(version), requested));
    }

    @Test public void commonForm_created() throws Exception {
        var txn = mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        var project = mock(com._1c.g5.v8.dt.core.platform.IV8Project.class);
        var metadata = mock(com._1c.g5.v8.dt.core.model.IModelObjectFactory.class);
        var generator = mock(com._1c.g5.v8.dt.form.generator.IFormGenerator.class);
        var names = mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);
        var cfg = MdClassFactory.eINSTANCE.createConfiguration();
        var md = MdClassFactory.eINSTANCE.createCommonForm();
        var layout = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        var mdClass = com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.eINSTANCE;
        when(txn.getTopObjectByFqn("Configuration")).thenReturn((IBmObject) cfg);
        when(metadata.create(mdClass.getCommonForm(), project)).thenReturn(md);
        when(generator.generateForm(cfg, md, com._1c.g5.v8.dt.form.generator.FormType.GENERIC,
                null, null, null, null, 1, null)).thenReturn(layout);
        when(names.generateExternalPropertyFqn(md, mdClass.getBasicForm_Form())).thenReturn("CommonForm.F.Form");
        new ru.fedukhin.edt.mcp.tools.form.internal.CommonFormCreator(metadata, generator, names)
                .create(txn, project, "F", null);
        assertEquals("F", md.getName());
        assertSame(md, cfg.getCommonForms().get(0));
        assertSame(md, layout.getMdForm());
        verify(txn).attachTopObject((IBmObject) md, "CommonForm.F");
        verify(txn).attachTopObject(layout, "CommonForm.F.Form");
    }

    @Test public void commonForm_rejectsMismatchedName() {
        var tool = new CreateFormTool(() -> null, null, null, null, null);
        var error = assertThrows(ToolException.class, () -> tool.call(Map.of(
                "project", "Demo", "parentFqn", "CommonForm.F", "name", "Other")));
        assertTrue(error.getMessage(), error.getMessage().contains("имя общей формы"));
    }

    @Test public void externalProcessor_createsForm() throws Exception {
        String form = xml("ExternalDataProcessor", "8.3.27", null);
        assertTrue(form.contains("<types>ExternalDataProcessor.Пример</types>"));
        assertTrue(form.contains("form:ObjectFormExtInfo"));
        assertEquals("DataProcessorForm", createForm("ExternalDataProcessor").eClass().getName());
    }

    @Test public void externalReport_createsForm() throws Exception {
        String form = xml("ExternalReport", "8.3.27", null);
        assertTrue(form.contains("<name>Отчет</name>"));
        assertTrue(form.contains("<types>ExternalReport.Пример</types>"));
        assertTrue(form.contains("form:ReportFormExtInfo"));
        assertEquals("ReportForm", createForm("ExternalReport").eClass().getName());
    }

    private static BasicForm createForm(String kind) throws Exception {
        Method method = CreateFormTool.class.getDeclaredMethod("createBasicForm", String.class);
        method.setAccessible(true);
        return (BasicForm) method.invoke(null, kind);
    }

    @Test public void registersInMdo() throws Exception {
        Method setDefault = CreateFormTool.class.getDeclaredMethod("setDefaultFormIfUnset",
            Object.class, String.class, EObject.class);
        setDefault.setAccessible(true);
        for (EObject owner : java.util.List.of(MdClassFactory.eINSTANCE.createExternalReport(),
                MdClassFactory.eINSTANCE.createExternalDataProcessor())) {
            String kind = owner.eClass().getName();
            var first = createForm(kind);
            var second = createForm(kind);
            setDefault.invoke(null, owner, kind, first);
            setDefault.invoke(null, owner, kind, second);
            assertSame(first, owner.eGet(owner.eClass().getEStructuralFeature("defaultForm")));
        }
    }

    @Test public void externalFormRefusesConflictingFileAndOrdinaryTypeBeforeEditing() throws Exception {
        var project = mock(IProject.class);
        var root = mock(IWorkspaceRoot.class);
        var folder = mock(IFolder.class);
        var existing = mock(IFile.class);
        when(root.getProject("Demo")).thenReturn(project);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getFolder("src/ExternalReports/R/Forms/F")).thenReturn(folder);
        when(folder.getFile("Form.form")).thenReturn(existing);
        when(existing.exists()).thenReturn(true);
        var tool = new CreateFormTool(() -> root, null, null, null, null);
        var args = new HashMap<String, Object>(
            Map.of("project", "Demo", "parentFqn", "ExternalReport.R", "name", "F"));
        assertTrue(assertThrows(ToolException.class,
            () -> tool.call(args)).getMessage().contains("уже существует"));
        args.put("formType", "ORDINARY");
        assertTrue(assertThrows(ToolException.class,
            () -> tool.call(args)).getMessage().contains("управляемую форму"));
    }

    @Test public void openingModeDependsOnProjectAndKind() throws Exception {
        assertFalse(xml("DataProcessor", "8.3.27", null).contains("windowOpeningMode"));
        assertTrue(xml("DataProcessor", "8.5.1", null).contains("<windowOpeningMode>DontBlock</windowOpeningMode>"));
        assertTrue(xml("Catalog", "8.3.27", null).contains("<windowOpeningMode>LockOwnerWindow</windowOpeningMode>"));
        assertTrue(xml("Catalog", "8.5.1", null).contains("<windowOpeningMode>LockOwner</windowOpeningMode>"));
        assertTrue(xml("Report", "8.3.27", "LockWholeInterface").contains("<windowOpeningMode>LockWholeInterface</windowOpeningMode>"));
    }

    @Test public void mainAttributeMatchesMetadataKind() throws Exception {
        String report = xml("Report", "8.3.27", null);
        assertTrue(report.contains("<name>Отчет</name>"));
        assertTrue(report.contains("<types>ReportObject.Пример</types>"));
        String record = xml("InformationRegister", "8.3.27", null);
        assertTrue(record.contains("<name>Запись</name>"));
        assertTrue(record.contains("<types>InformationRegisterRecordManager.Пример</types>"));
    }
}
