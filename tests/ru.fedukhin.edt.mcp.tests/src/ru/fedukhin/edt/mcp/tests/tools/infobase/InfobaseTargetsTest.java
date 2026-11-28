package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.util.List;
import java.util.Optional;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseGuard;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseTargets;

public class InfobaseTargetsTest {

    private final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
    private final InfobaseRegistry registry = mock(InfobaseRegistry.class);
    private final IInfobaseAssociationManager associations = mock(IInfobaseAssociationManager.class);
    private final IV8ProjectManager projects = mock(IV8ProjectManager.class);
    private final InfobaseTargets targets = new InfobaseTargets(() -> root, registry, associations, projects);

    @Test
    public void syncInfobases_unloadedModelCannotDeclareProjectUnbound() throws Exception {
        IProject project = project("UTDemo.Tests");
        org.junit.Assert.assertThrows(ToolException.class, () -> targets.syncInfobases(project));
        var extension = extension(null, "UTDemo.Tests", "Tests");
        when(projects.getProject(project)).thenReturn(extension);
        org.junit.Assert.assertThrows(ToolException.class, () -> targets.syncInfobases(project));
    }

    @Test
    public void syncInfobases_loadedExtensionUsesAllParentBindings() throws Exception {
        IProject parent = project("UTDemo");
        IExtensionProject extension = extension(parent, "UTDemo.Tests", "Tests");
        when(projects.getProject(extension.getProject())).thenReturn(extension);
        when(projects.getProject(parent)).thenReturn(mock(IConfigurationProject.class));
        var a = infobase("A");
        var b = infobase("B");
        associate(parent, a, b);
        assertEquals(List.of(a, b), targets.syncInfobases(extension.getProject()));
    }

    private static IProject project(String name) {
        IProject p = mock(IProject.class);
        when(p.getName()).thenReturn(name);
        when(p.exists()).thenReturn(true);
        when(p.isOpen()).thenReturn(true);
        return p;
    }

    private static InfobaseReference infobase(String name) {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getName()).thenReturn(name);
        return ref;
    }

    private void associate(IProject project, InfobaseReference... refs) throws Exception {
        IInfobaseAssociation a = mock(IInfobaseAssociation.class);
        when(a.getInfobases()).thenReturn(List.of(refs));
        when(a.getDefaultInfobase()).thenReturn(refs.length == 0 ? null : refs[0]);
        when(associations.getAssociation(project)).thenReturn(Optional.of(a));
    }

    private static IExtensionProject extension(IProject parent, String projectName, String extensionName) {
        IExtensionProject ext = mock(IExtensionProject.class);
        IProject p = project(projectName);
        when(ext.getProject()).thenReturn(p);
        when(ext.getParentProject()).thenReturn(parent);
        Configuration c = mock(Configuration.class);
        when(c.getName()).thenReturn(extensionName);
        when(ext.getConfiguration()).thenReturn(c);
        return ext;
    }

    @Test
    public void writeUsesParentAssociationOnlyForUnboundExtension() throws Exception {
        IProject parent = project("UTDemo");
        IExtensionProject extension = extension(parent, "UTDemo.Tests", "Tests");
        IProject child = extension.getProject();
        when(projects.getProject(child)).thenReturn(extension);
        associate(parent, infobase("UT-Demo"));
        var branch = ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none();

        var inherited = InfobaseGuard.checkWrite(child, "UT-Demo", associations, projects, false, branch);
        assertEquals("UTDemo", inherited.owner());
        assertTrue(inherited.warning().isEmpty());
        try {
            InfobaseGuard.checkWrite(child, "Foreign", associations, projects, false, branch);
            fail("ожидался отказ по связи родителя");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("UTDemo"));
        }

        associate(child, infobase("Own"));
        var own = InfobaseGuard.checkWrite(child, "Own", associations, projects, false, branch);
        assertEquals("UTDemo.Tests", own.owner());
        assertTrue(own.warning().isEmpty());
    }

    @Test
    public void resolve_withoutName_takesDefaultAssociation() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference ib = infobase("Beta");
        associate(beta, ib);

        InfobaseTargets.Target t = targets.resolve(beta, null, false);

        assertSame(ib, t.infobase());
        assertNull(t.warning());
    }

    @Test
    public void resolve_withoutAssociation_explainsHowToFix() throws Exception {
        IProject beta = project("Beta");
        when(associations.getAssociation(beta)).thenReturn(Optional.empty());
        try {
            targets.resolve(beta, null, false);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("associate_infobase"));
        }
    }

    @Test
    public void resolve_foreignName_refusedWithoutFlag() throws Exception {
        IProject beta = project("Beta");
        associate(beta, infobase("Beta"));
        InfobaseReference other = infobase("Alpha");
        when(registry.findByName("Alpha")).thenReturn(Optional.of(other));
        try {
            targets.resolve(beta, "Alpha", false);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowForeignInfobase"));
        }
        assertSame(other, targets.resolve(beta, "Alpha", true).infobase());
    }

    @Test
    public void configurationProject_rejectsExtensionProject() {
        IProject ext = project("Beta.Склад");
        when(projects.getProject(ext)).thenReturn(mock(IExtensionProject.class));
        try {
            targets.configurationProject(ext);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("расширения"));
        }
    }

    /**
     * Fix round 7 (R7-3): «проект ← база» — только проекты конфигурации и расширений. Состояние проекта внешних
     * отчётов и обработок EDT хранит у родительской конфигурации, и сброс по нему задел бы родителя.
     */
    @Test
    public void configurationOrExtensionProject_acceptsBoth_refusesExternalObjectsAndUnknown() throws Exception {
        IProject beta = project("Beta");
        IConfigurationProject conf = mock(IConfigurationProject.class);
        when(projects.getProject(beta)).thenReturn(conf);
        IProject sklad = project("Beta.Склад");
        IExtensionProject ext = mock(IExtensionProject.class);
        when(projects.getProject(sklad)).thenReturn(ext);
        IProject reports = project("Beta.Отчёты");
        when(projects.getProject(reports)).thenReturn(mock(IExternalObjectProject.class));
        IProject unknown = project("Нечто");

        assertSame(conf, targets.configurationOrExtensionProject(beta));
        assertSame(ext, targets.configurationOrExtensionProject(sklad));
        for (IProject refused : List.of(reports, unknown)) {
            try {
                targets.configurationOrExtensionProject(refused);
                fail("expected ToolException for " + refused.getName());
            } catch (ToolException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("'" + refused.getName() + "'"));
                assertTrue(e.getMessage(), e.getMessage().contains("только проект конфигурации или проект расширения"));
            }
        }
        try {
            targets.configurationOrExtensionProject(reports);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("внешних отчётов и обработок"));
        }
    }

    @Test
    public void configurationProject_acceptsConfiguration() throws Exception {
        IProject beta = project("Beta");
        IConfigurationProject conf = mock(IConfigurationProject.class);
        when(projects.getProject(beta)).thenReturn(conf);

        assertSame(conf, targets.configurationProject(beta));
    }

    @Test
    public void extensionProjects_filterByParent_andMatchNameIgnoringCase() throws Exception {
        IProject beta = project("Beta");
        IProject alpha = project("Alpha");
        IExtensionProject sklad = extension(beta, "Beta.Склад", "Beta_Склад");
        IExtensionProject foreign = extension(alpha, "Alpha.Логистика", "Логистика");
        when(projects.getProjects(IExtensionProject.class)).thenReturn(List.of(sklad, foreign));

        assertEquals(List.of(sklad), targets.extensionProjects(beta));
        assertSame(sklad, targets.extensionProject(beta, "BETA_СКЛАД").orElseThrow());
        assertTrue(targets.extensionProject(beta, "Логистика").isEmpty());
    }

    @Test
    public void associatedInfobases_listsNames() throws Exception {
        IProject beta = project("Beta");
        associate(beta, infobase("Beta"));

        assertEquals(List.of("Beta"), targets.associatedInfobases(beta));
    }

    /**
     * L2: EDT 2026.1 связывает базу только с одним проектом — с конфигурацией; проект расширения своей
     * связи не имеет и не может получить («Infobase X is already associated with project P»). Проект
     * расширения принадлежит базе, если связан с ней явно или не связан ни с одной (тогда он следует за
     * родительской конфигурацией); связанный только с другими базами — не принадлежит.
     */
    @Test
    public void belongsTo_explicitAssociationOrNone_butNotOnlyOtherInfobases() throws Exception {
        InfobaseReference betaIb = infobase("Beta");
        IProject inherits = project("Beta.Склад");
        when(associations.getAssociation(inherits)).thenReturn(Optional.empty());
        IProject explicit = project("Beta.Тест");
        associate(explicit, betaIb);
        IProject foreign = project("Beta.Чужое");
        associate(foreign, infobase("Alpha"));

        assertTrue("без своей связи — следует за родительской конфигурацией", targets.belongsTo(inherits, betaIb));
        assertTrue(targets.belongsTo(explicit, betaIb));
        assertFalse("связан только с другой базой", targets.belongsTo(foreign, betaIb));
    }

    /** Родитель проекта расширения без своей связи. */
    private IProject extensionWithoutOwnAssociation(String name, IProject parent) throws Exception {
        IProject extProject = project(name);
        IExtensionProject ext = mock(IExtensionProject.class);
        when(ext.getProject()).thenReturn(extProject);
        when(ext.getParentProject()).thenReturn(parent);
        when(projects.getProject(extProject)).thenReturn(ext);
        when(associations.getAssociation(extProject)).thenReturn(Optional.empty());
        return extProject;
    }

    /** L2: примитив на проекте расширения без своей связи берёт базу родительской конфигурации. */
    @Test
    public void resolve_extensionWithoutOwnAssociation_takesParentsDefaultInfobase() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference ib = infobase("Beta");
        associate(beta, ib);
        IProject sklad = extensionWithoutOwnAssociation("Beta.Склад", beta);

        InfobaseTargets.Target t = targets.resolve(sklad, null, false);

        assertSame(ib, t.infobase());
        assertNull(t.warning());
    }

    /**
     * Явное имя базы у проекта расширения без своей связи сверяется со связями родителя: своя база —
     * без ложного «не связан ни с одной базой», чужая — отказ, как у проекта конфигурации.
     */
    @Test
    public void resolve_extensionWithoutOwnAssociation_explicitNameCheckedAgainstParent() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference ib = infobase("Beta");
        associate(beta, ib);
        IProject sklad = extensionWithoutOwnAssociation("Beta.Склад", beta);
        when(registry.findByName("Beta")).thenReturn(Optional.of(ib));
        InfobaseReference alpha = infobase("Alpha");
        when(registry.findByName("Alpha")).thenReturn(Optional.of(alpha));

        InfobaseTargets.Target own = targets.resolve(sklad, "Beta", false);
        assertSame(ib, own.infobase());
        assertNull("своя база родителя — без предупреждения: " + own.warning(), own.warning());

        try {
            targets.resolve(sklad, "Alpha", false);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowForeignInfobase"));
            assertTrue(e.getMessage(), e.getMessage().contains("родительской конфигурацией 'Beta'"));
        }
        InfobaseTargets.Target foreign = targets.resolve(sklad, "Alpha", true);
        assertSame(alpha, foreign.infobase());
        assertTrue(foreign.warning(), foreign.warning().contains("allowForeignInfobase"));
    }

    @Test
    public void resolve_extensionWithoutOwnAssociation_parentUnassociated_explains() throws Exception {
        IProject beta = project("Beta");
        when(associations.getAssociation(beta)).thenReturn(Optional.empty());
        IProject sklad = extensionWithoutOwnAssociation("Beta.Склад", beta);
        try {
            targets.resolve(sklad, null, false);
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("родительской конфигурацией 'Beta'"));
            assertTrue(e.getMessage(), e.getMessage().contains("associate_infobase"));
        }
    }

    /** Проект расширения, связанный с базой сам, работает со своей связью. */
    @Test
    public void resolve_extensionWithOwnAssociation_usesOwn() throws Exception {
        IProject beta = project("Beta");
        associate(beta, infobase("Beta"));
        IProject test = project("Beta.Тест");
        IExtensionProject ext = mock(IExtensionProject.class);
        when(ext.getParentProject()).thenReturn(beta);
        when(projects.getProject(test)).thenReturn(ext);
        InfobaseReference testIb = infobase("BetaTest");
        associate(test, testIb);

        assertSame(testIb, targets.resolve(test, null, false).infobase());
    }

    @Test
    public void openProject_rejectsClosed() {
        IProject closed = project("Closed");
        when(closed.isOpen()).thenReturn(false);
        when(root.getProject("Closed")).thenReturn(closed);
        try {
            targets.openProject("Closed");
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Closed"));
        }
    }

    /**
     * Случай МАКС / МАКСБОТ (dep.F2): два проекта расширений одной конфигурации несут расширение с одним именем
     * (МАКСБОТ — копия). Молча первый не берётся: чужой проект был бы перезаписан содержимым базы.
     */
    @Test
    public void twoProjectsWithSameExtensionName_refused() throws Exception {
        IProject beta = project("Beta");
        IExtensionProject max = extension(beta, "МАКС", "МАКС");
        IExtensionProject maxBot = extension(beta, "МАКСБОТ", "МАКС");
        when(projects.getProjects(IExtensionProject.class)).thenReturn(List.of(max, maxBot));

        try {
            targets.extensionProject(beta, "МАКС");
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("МАКС"));
            assertTrue(e.getMessage(), e.getMessage().contains("МАКСБОТ"));
            assertTrue(e.getMessage(), e.getMessage().contains("несколько проектов"));
        }
    }

    // ---------------------------------------------------------------- T80: контекст git-ветки

    private static final com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext FEATURE =
        com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext.of("refs/heads/feature/x");

    private InfobaseTargets branchTargets(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext branch) {
        return new InfobaseTargets(() -> root, registry, associations, projects, branch);
    }

    private IInfobaseAssociation association(InfobaseReference... refs) {
        IInfobaseAssociation a = mock(IInfobaseAssociation.class);
        when(a.getInfobases()).thenReturn(List.of(refs));
        when(a.getDefaultInfobase()).thenReturn(refs.length == 0 ? null : refs[0]);
        return a;
    }

    /** Основная база берётся из контекста текущей ветки, а не из того, что отдаёт чтение без контекста. */
    @Test
    public void resolve_readsCurrentBranchContext() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference onBranch = infobase("BetaFeature");
        InfobaseReference onDefault = infobase("BetaMain");
        IInfobaseAssociation branchAssociation = association(onBranch);
        IInfobaseAssociation defaultAssociation = association(onDefault);
        when(associations.getAssociation(beta, FEATURE)).thenReturn(Optional.of(branchAssociation));
        when(associations.getAssociation(beta)).thenReturn(Optional.of(defaultAssociation));

        InfobaseTargets.Target t = branchTargets(
            ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> FEATURE)).resolve(beta, null, false);

        assertSame(onBranch, t.infobase());
    }

    /** Имя базы сверяется со связями ветки: база другой ветки считается чужой. */
    @Test
    public void resolve_namedInfobaseCheckedAgainstBranch() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference onBranch = infobase("BetaFeature");
        InfobaseReference onDefault = infobase("BetaMain");
        IInfobaseAssociation branchAssociation = association(onBranch);
        IInfobaseAssociation defaultAssociation = association(onDefault);
        when(associations.getAssociation(beta, FEATURE)).thenReturn(Optional.of(branchAssociation));
        when(associations.getAssociation(beta)).thenReturn(Optional.of(defaultAssociation));
        when(registry.findByName("BetaMain")).thenReturn(Optional.of(onDefault));
        InfobaseTargets t = branchTargets(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> FEATURE));
        try {
            t.resolve(beta, "BetaMain", false);
            fail("база другой ветки: ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("BetaFeature"));
        }
    }

    /** Ветку определить не удалось, база не названа: деплой не направляется в базу, возможно чужой ветки. */
    @Test
    public void resolve_branchUnknown_withoutName_refused() throws Exception {
        IProject beta = project("Beta");
        associate(beta, infobase("BetaMain"));
        InfobaseTargets t = branchTargets(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> {
            throw new com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException("нет");
        }));
        try {
            t.resolve(beta, null, false);
            fail("ветка неизвестна: ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Передайте infobase"));
        }
    }

    /** База названа явно: работа идёт, но предупреждение говорит, что ветка не учтена. */
    @Test
    public void resolve_branchUnknown_withName_warns() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference main = infobase("BetaMain");
        associate(beta, main);
        when(registry.findByName("BetaMain")).thenReturn(Optional.of(main));
        InfobaseTargets t = branchTargets(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> {
            throw new com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException("нет");
        }));
        InfobaseTargets.Target target = t.resolve(beta, "BetaMain", false);
        assertSame(main, target.infobase());
        assertTrue(String.valueOf(target.warning()), target.warning().contains("без учёта ветки"));
    }

    @Test
    public void associate_writesDefaultToBranchContext() throws Exception {
        IProject beta = project("Beta");
        InfobaseReference main = infobase("BetaMain");
        branchTargets(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> FEATURE))
            .associate(beta, main, true);
        org.mockito.Mockito.verify(associations).setDefaultInfobase(beta, main, FEATURE);
        org.mockito.Mockito.verify(associations).associate(beta, main,
            com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationSettings.notSynchronized(FEATURE));
    }
}
