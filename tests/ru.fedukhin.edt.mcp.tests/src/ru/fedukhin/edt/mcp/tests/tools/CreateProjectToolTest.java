package ru.fedukhin.edt.mcp.tests.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IConfigurationProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProjectManager;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IRuntime;
import com._1c.g5.v8.dt.platform.IRuntimeRegistry;
import com._1c.g5.v8.dt.platform.version.Version;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.edt.workspace.CreateProjectTool;

public class CreateProjectToolTest {

    private static IWorkspace workspaceThatRunsRunnable() throws CoreException {
        IWorkspace ws = mock(IWorkspace.class);
        doAnswer(inv -> {
            IWorkspaceRunnable r = inv.getArgument(0);
            r.run(mock(IProgressMonitor.class));
            return null;
        }).when(ws).run(any(IWorkspaceRunnable.class), any(IProgressMonitor.class));
        return ws;
    }

    private static IRuntimeRegistry registryWith(Version... versions) {
        IRuntimeRegistry rr = mock(IRuntimeRegistry.class);
        IRuntime[] runtimes = new IRuntime[versions.length];
        for (int i = 0; i < versions.length; i++) {
            runtimes[i] = mock(IRuntime.class);
            when(runtimes[i].getVersion()).thenReturn(versions[i]);
        }
        when(rr.getRuntimes()).thenReturn(Arrays.asList(runtimes));
        return rr;
    }

    @Test
    public void call_createsConfigurationProject() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IConfigurationProjectManager cpm = mock(IConfigurationProjectManager.class);
        IProject created = mock(IProject.class);
        when(created.getName()).thenReturn("New");
        when(created.getLocation()).thenReturn(new org.eclipse.core.runtime.Path("C:/ws/New"));
        when(cpm.create(eq("New"), eq(Version.V8_3_22), (Configuration) any(), any(IProgressMonitor.class)))
            .thenReturn(created);

        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject placeholder = mock(IProject.class);
        when(placeholder.exists()).thenReturn(false);
        when(root.getProject("New")).thenReturn(placeholder);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            cpm, mock(IExtensionProjectManager.class), mock(IExternalObjectProjectManager.class),
            mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "New");
        args.put("type", "configuration");
        args.put("version", String.valueOf(Version.V8_3_22));

        Map<String, Object> result = tool.call(args);
        verify(cpm).create(eq("New"), eq(Version.V8_3_22), (Configuration) any(), any(IProgressMonitor.class));
        assertEquals("New", result.get("name"));
        assertEquals("configuration", result.get("type"));
        assertEquals(String.valueOf(Version.V8_3_22), result.get("version"));
    }

    /**
     * BUG-NEW-B: {@code cpm.create(name, version, null, monitor)} со {@code seed == null}
     * оставляет проект без {@code Configuration.mdo} — EDT пропускает создание контекста
     * конфигурации (ветка {@code seed==null && library==null}), namespace не активируется, и
     * последующие {@code create_md_object} падают «namespace may not be null». Инструмент
     * обязан передать непустой seed {@link Configuration} — имя без точек, {@code Russian},
     * ровно один язык, назначенный языком по умолчанию.
     */
    @Test
    public void call_configurationProject_passesNonNullConfigurationSeed() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IConfigurationProjectManager cpm = mock(IConfigurationProjectManager.class);
        IProject created = mock(IProject.class);
        when(created.getName()).thenReturn("Мояконфигурация");
        when(created.getLocation()).thenReturn(new org.eclipse.core.runtime.Path("C:/ws/Cfg"));
        when(cpm.create(any(String.class), eq(Version.V8_3_22), (Configuration) any(),
                any(IProgressMonitor.class))).thenReturn(created);

        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject placeholder = mock(IProject.class);
        when(placeholder.exists()).thenReturn(false);
        when(root.getProject("Прайс.Мояконфигурация")).thenReturn(placeholder);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            cpm, mock(IExtensionProjectManager.class), mock(IExternalObjectProjectManager.class),
            mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Прайс.Мояконфигурация");
        args.put("type", "configuration");
        args.put("version", String.valueOf(Version.V8_3_22));
        tool.call(args);

        ArgumentCaptor<Configuration> seed = ArgumentCaptor.forClass(Configuration.class);
        verify(cpm).create(any(String.class), eq(Version.V8_3_22), seed.capture(),
            any(IProgressMonitor.class));
        Configuration cfg = seed.getValue();
        assertTrue("seed конфигурации не должен быть null — иначе .mdo не создаётся", cfg != null);
        assertEquals("имя конфигурации — без точек проекта", "Мояконфигурация", cfg.getName());
        assertEquals("вариант встроенного языка — русский",
            com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant.RUSSIAN, cfg.getScriptVariant());
        assertEquals(7, cfg.getContainedObjects().size());
        assertEquals(7L, cfg.getContainedObjects().stream().map(o -> o.getClassId()).distinct().count());
        assertEquals(7L, cfg.getContainedObjects().stream().map(o -> o.getObjectId()).distinct().count());
        assertTrue(cfg.getContainedObjects().stream().allMatch(o -> o.getObjectId() != null && o.getClassId() != null));
        assertEquals("ровно один язык", 1, cfg.getLanguages().size());
        assertTrue("язык по умолчанию — назначен", cfg.getDefaultLanguage() != null);
        assertEquals("язык по умолчанию — это единственный язык конфигурации",
            cfg.getLanguages().get(0), cfg.getDefaultLanguage());
        // Live-smoke 1.20.0: без этих полей валидатор даёт 4 error'а на свежем проекте.
        assertTrue("uuid конфигурации обязан быть задан", cfg.getUuid() != null);
        assertTrue("uuid языка обязан быть задан", cfg.getLanguages().get(0).getUuid() != null);
        assertEquals("управляемый режим блокировки данных",
            com._1c.g5.v8.dt.metadata.mdclass.DefaultDataLockControlMode.MANAGED,
            cfg.getDataLockControlMode());
        assertEquals("режим совместимости — по runtime-версии проекта",
            "8.3.22", cfg.getCompatibilityMode().getLiteral());
    }

    /** A minimal parent configuration Configuration.mdo with one Russian language. */
    private static final String PARENT_CONFIG_MDO =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
      + "<mdclass:Configuration xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" uuid=\"p-cfg\">\n"
      + "  <name>Parent</name>\n"
      + "  <languages uuid=\"0663bf5b-bcba-4a40-a862-a0b3baa2d884\">\n"
      + "    <name>Русский</name>\n"
      + "    <synonym><key>ru</key><value>Русский</value></synonym>\n"
      + "    <languageCode>ru</languageCode>\n"
      + "  </languages>\n"
      + "</mdclass:Configuration>\n";

    /** Stubs the parent project's src/Configuration/Configuration.mdo with the given XML. */
    private static void stubParentConfigMdo(IProject parent, String xml) throws CoreException {
        IFile parentMdo = mock(IFile.class);
        when(parentMdo.exists()).thenReturn(true);
        when(parentMdo.getContents()).thenAnswer(inv ->
            new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        when(parent.getFile("src/Configuration/Configuration.mdo")).thenReturn(parentMdo);
    }

    /** Wires the extension's own (not-yet-existing) Configuration.mdo file and src folders. */
    private static IFile stubExtensionConfigMdo(IProject created) {
        IFile mdo = mock(IFile.class);
        when(mdo.exists()).thenReturn(false);
        when(created.getFile("src/Configuration/Configuration.mdo")).thenReturn(mdo);
        IFolder srcFolder = mock(IFolder.class);
        when(srcFolder.exists()).thenReturn(true);
        when(created.getFolder("src")).thenReturn(srcFolder);
        IFolder cfgFolder = mock(IFolder.class);
        when(cfgFolder.exists()).thenReturn(true);
        when(created.getFolder("src/Configuration")).thenReturn(cfgFolder);
        return mdo;
    }

    @Test
    public void call_createsExtensionProject_requiresParent() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IExtensionProjectManager epm = mock(IExtensionProjectManager.class);

        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject newProject = mock(IProject.class);
        when(newProject.exists()).thenReturn(false);
        when(root.getProject("Ext1")).thenReturn(newProject);
        IProject parent = mock(IProject.class);
        when(parent.exists()).thenReturn(true);
        when(parent.isOpen()).thenReturn(true);
        when(root.getProject("Parent")).thenReturn(parent);
        stubParentConfigMdo(parent, PARENT_CONFIG_MDO);

        IProject created = mock(IProject.class);
        when(created.getName()).thenReturn("Ext1");
        when(created.getLocation()).thenReturn(new org.eclipse.core.runtime.Path("C:/ws/Ext1"));
        // create_project now writes src/Configuration/Configuration.mdo for extensions (BUG-01/11).
        IFile mdo = stubExtensionConfigMdo(created);
        when(epm.create(eq("Ext1"), eq(Version.V8_3_22), (Configuration) any(), eq(parent), any(IProgressMonitor.class)))
            .thenReturn(created);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            mock(IConfigurationProjectManager.class), epm, mock(IExternalObjectProjectManager.class),
            mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Ext1");
        args.put("type", "extension");
        args.put("version", String.valueOf(Version.V8_3_22));
        args.put("parentConfigurationName", "Parent");

        Map<String, Object> result = tool.call(args);
        verify(epm).create(eq("Ext1"), eq(Version.V8_3_22), (Configuration) any(), eq(parent), any(IProgressMonitor.class));

        ArgumentCaptor<InputStream> contentCaptor = ArgumentCaptor.forClass(InputStream.class);
        verify(mdo).create(contentCaptor.capture(), eq(true), any(IProgressMonitor.class));
        String written = new String(contentCaptor.getValue().readAllBytes(), StandardCharsets.UTF_8);
        // BUG-NEW-A fix: the adopted language must reference the parent language's real uuid.
        assertTrue("extendedConfigurationObject must use the parent language uuid",
            written.contains("extendedConfigurationObject=\"0663bf5b-bcba-4a40-a862-a0b3baa2d884\""));
        assertTrue("adopted language name comes from the parent",
            written.contains("<name>Русский</name>"));
        assertTrue("default language references the resolved name",
            written.contains("<defaultLanguage>Language.Русский</defaultLanguage>"));

        assertEquals("extension", result.get("type"));
        assertEquals(Boolean.TRUE, result.get("configurationMdoWritten"));
        assertEquals("parent language resolved — no warning expected", null, result.get("warning"));
    }

    /** Создаёт проект расширения против родителя с данным Configuration.mdo; возвращает записанный .mdo и ответ. */
    private static Object[] createExtension(String parentMdo, Version runtime) throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IExtensionProjectManager epm = mock(IExtensionProjectManager.class);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject newProject = mock(IProject.class);
        when(newProject.exists()).thenReturn(false);
        when(root.getProject("Ext1")).thenReturn(newProject);
        IProject parent = mock(IProject.class);
        when(parent.exists()).thenReturn(true);
        when(parent.isOpen()).thenReturn(true);
        when(root.getProject("Parent")).thenReturn(parent);
        stubParentConfigMdo(parent, parentMdo);
        IProject created = mock(IProject.class);
        when(created.getName()).thenReturn("Ext1");
        IFile mdo = stubExtensionConfigMdo(created);
        when(epm.create(eq("Ext1"), eq(runtime), (Configuration) any(), eq(parent), any(IProgressMonitor.class)))
            .thenReturn(created);
        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(runtime),
            mock(IConfigurationProjectManager.class), epm, mock(IExternalObjectProjectManager.class),
            mock(IV8ProjectManager.class));
        Map<String, Object> args = new HashMap<>();
        args.put("name", "Ext1");
        args.put("type", "extension");
        args.put("version", String.valueOf(runtime));
        args.put("parentConfigurationName", "Parent");
        Map<String, Object> result = tool.call(args);
        ArgumentCaptor<InputStream> content = ArgumentCaptor.forClass(InputStream.class);
        verify(mdo).create(content.capture(), eq(true), any(IProgressMonitor.class));
        return new Object[] {new String(content.getValue().readAllBytes(), StandardCharsets.UTF_8), result};
    }

    private static String parentMdoWithCompatibility(String mode) {
        return PARENT_CONFIG_MDO.replace("  <languages ",
            "  <compatibilityMode>" + mode + "</compatibilityMode>\n  <languages ");
    }

    /**
     * 10.10.2026: проект расширения с version 8.5.1 к конфигурации в режиме 8.3.27 получал
     * configurationExtensionCompatibilityMode 8.5.1, и deploy_project падал «Режим совместимости
     * расширения конфигурации больше режима совместимости основной конфигурации».
     */
    @Test
    @SuppressWarnings("unchecked")
    public void call_extension_versionAboveParentCompatibility_loweredWithWarning() throws Exception {
        Object[] r = createExtension(parentMdoWithCompatibility("8.3.27"), Version.V8_5_1);
        String written = (String) r[0];
        Map<String, Object> result = (Map<String, Object>) r[1];

        assertTrue(written, written.contains(
            "<configurationExtensionCompatibilityMode>8.3.27</configurationExtensionCompatibilityMode>"));
        assertEquals("8.3.27", result.get("extensionCompatibilityMode"));
        String warning = (String) result.get("warning");
        assertTrue("о понижении — предупреждение: " + warning,
            warning != null && warning.contains("8.3.27") && warning.contains("8.5.1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void call_extension_versionNotAboveParent_keptWithoutWarning() throws Exception {
        Object[] r = createExtension(parentMdoWithCompatibility("8.3.27"), Version.V8_3_22);
        assertTrue((String) r[0], ((String) r[0]).contains(
            "<configurationExtensionCompatibilityMode>8.3.22</configurationExtensionCompatibilityMode>"));
        Map<String, Object> result = (Map<String, Object>) r[1];
        assertEquals("8.3.22", result.get("extensionCompatibilityMode"));
        assertEquals(null, result.get("warning"));
    }

    /** Режим родителя не прочитан — версия как запрошено (прежнее поведение). */
    @Test
    @SuppressWarnings("unchecked")
    public void extensionCopiesAllControlledParentValues() throws Exception {
        String parent = PARENT_CONFIG_MDO.replace("<name>Parent</name>",
            "<name>Parent</name><defaultRunMode>OrdinaryApplication</defaultRunMode>"
            + "<usePurposes>PersonalComputer</usePurposes><usePurposes>MobileDevice</usePurposes>");
        String xml = (String) createExtension(parent, Version.V8_3_22)[0];
        assertTrue(xml.contains("<defaultRunMode>OrdinaryApplication</defaultRunMode>"));
        assertTrue(xml.contains("<usePurposes>PersonalComputer</usePurposes>"));
        assertTrue(xml.contains("<usePurposes>MobileDevice</usePurposes>"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void call_extension_parentWithoutCompatibilityMode_keepsRequested() throws Exception {
        Object[] r = createExtension(PARENT_CONFIG_MDO, Version.V8_5_1);
        assertFalse(((String) r[0]).contains("<defaultRunMode>"));
        assertFalse(((String) r[0]).contains("<usePurposes>"));
        assertTrue((String) r[0], ((String) r[0]).contains(
            "<configurationExtensionCompatibilityMode>8.5.1</configurationExtensionCompatibilityMode>"));
        assertEquals(null, ((Map<String, Object>) r[1]).get("warning"));
    }

    @Test
    public void call_extensionWithoutParentLanguage_warns() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IExtensionProjectManager epm = mock(IExtensionProjectManager.class);

        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject newProject = mock(IProject.class);
        when(newProject.exists()).thenReturn(false);
        when(root.getProject("Ext2")).thenReturn(newProject);
        IProject parent = mock(IProject.class);
        when(parent.exists()).thenReturn(true);
        when(parent.isOpen()).thenReturn(true);
        when(root.getProject("Parent")).thenReturn(parent);
        // parent has no readable Configuration.mdo -> language uuid cannot be resolved
        IFile parentMdo = mock(IFile.class);
        when(parentMdo.exists()).thenReturn(false);
        when(parent.getFile("src/Configuration/Configuration.mdo")).thenReturn(parentMdo);

        IProject created = mock(IProject.class);
        when(created.getName()).thenReturn("Ext2");
        when(created.getLocation()).thenReturn(new org.eclipse.core.runtime.Path("C:/ws/Ext2"));
        IFile mdo = stubExtensionConfigMdo(created);
        when(epm.create(eq("Ext2"), eq(Version.V8_3_22), (Configuration) any(), eq(parent), any(IProgressMonitor.class)))
            .thenReturn(created);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            mock(IConfigurationProjectManager.class), epm, mock(IExternalObjectProjectManager.class),
            mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Ext2");
        args.put("type", "extension");
        args.put("version", String.valueOf(Version.V8_3_22));
        args.put("parentConfigurationName", "Parent");

        Map<String, Object> result = tool.call(args);
        verify(mdo).create(any(InputStream.class), eq(true), any(IProgressMonitor.class));
        assertEquals(Boolean.TRUE, result.get("configurationMdoWritten"));
        assertTrue("a warning must be reported when the parent language cannot be resolved",
            result.get("warning") instanceof String);
    }

    @Test
    public void call_createsExternalObjectProject_requiresParent() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IExternalObjectProjectManager xpm = mock(IExternalObjectProjectManager.class);

        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject newProject = mock(IProject.class);
        when(newProject.exists()).thenReturn(false);
        when(root.getProject("Ext1")).thenReturn(newProject);
        IProject parent = mock(IProject.class);
        when(parent.exists()).thenReturn(true);
        when(parent.isOpen()).thenReturn(true);
        when(root.getProject("Parent")).thenReturn(parent);

        IProject created = mock(IProject.class);
        when(created.getName()).thenReturn("Ext1");
        when(created.getLocation()).thenReturn(new org.eclipse.core.runtime.Path("C:/ws/Ext1"));
        when(xpm.create(eq("Ext1"), eq(Version.V8_3_22), (MdObject) any(), eq(parent), any(IProgressMonitor.class)))
            .thenReturn(created);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            mock(IConfigurationProjectManager.class), mock(IExtensionProjectManager.class), xpm,
            mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Ext1");
        args.put("type", "external-object");
        args.put("version", String.valueOf(Version.V8_3_22));
        args.put("parentConfigurationName", "Parent");

        Map<String, Object> result = tool.call(args);
        verify(xpm).create(eq("Ext1"), eq(Version.V8_3_22), (MdObject) any(), eq(parent), any(IProgressMonitor.class));
        assertEquals("external-object", result.get("type"));
    }

    @Test
    public void call_extensionWithoutParent_throws() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject placeholder = mock(IProject.class);
        when(placeholder.exists()).thenReturn(false);
        when(root.getProject("Ext1")).thenReturn(placeholder);
        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            mock(IConfigurationProjectManager.class), mock(IExtensionProjectManager.class),
            mock(IExternalObjectProjectManager.class), mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Ext1"); args.put("type", "extension"); args.put("version", String.valueOf(Version.V8_3_22));
        try { tool.call(args); fail("expected ToolException"); }
        catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_duplicateName_throws() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject existing = mock(IProject.class);
        when(existing.exists()).thenReturn(true);
        when(root.getProject("Dup")).thenReturn(existing);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            mock(IConfigurationProjectManager.class), mock(IExtensionProjectManager.class),
            mock(IExternalObjectProjectManager.class), mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "Dup"); args.put("type", "configuration"); args.put("version", String.valueOf(Version.V8_3_22));
        try { tool.call(args); fail("expected ToolException"); }
        catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_unknownVersion_throws() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        IProject placeholder = mock(IProject.class);
        when(placeholder.exists()).thenReturn(false);
        when(root.getProject("X")).thenReturn(placeholder);

        CreateProjectTool tool = new CreateProjectTool(
            ws, () -> root, registryWith(Version.V8_3_22),
            mock(IConfigurationProjectManager.class), mock(IExtensionProjectManager.class),
            mock(IExternalObjectProjectManager.class), mock(IV8ProjectManager.class));

        Map<String, Object> args = new HashMap<>();
        args.put("name", "X"); args.put("type", "configuration"); args.put("version", "9.9.9");
        try { tool.call(args); fail("expected ToolException"); }
        catch (ToolException e) { /* ok */ }
    }

    @Test
    public void metadata_isCorrect() throws Exception {
        IWorkspace ws = workspaceThatRunsRunnable();
        CreateProjectTool tool = new CreateProjectTool(ws, () -> mock(IWorkspaceRoot.class),
            mock(IRuntimeRegistry.class),
            mock(IConfigurationProjectManager.class), mock(IExtensionProjectManager.class),
            mock(IExternalObjectProjectManager.class), mock(IV8ProjectManager.class));
        assertEquals("create_project", tool.name());
    }
}
