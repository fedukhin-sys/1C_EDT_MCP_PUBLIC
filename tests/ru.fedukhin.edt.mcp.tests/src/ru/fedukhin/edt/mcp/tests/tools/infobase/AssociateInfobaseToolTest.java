package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationSettings;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.AssociateInfobaseTool;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

public class AssociateInfobaseToolTest {

    @Test
    public void call_happy_associatesAndSetsDefault() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.findByName("Demo")).thenReturn(Optional.of(ref));
        IInfobaseAssociationManager assoc = mock(IInfobaseAssociationManager.class);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "MyConf"); args.put("infobase", "Demo");
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) new AssociateInfobaseTool(() -> root, registry, assoc).call(args);
        assertEquals("MyConf", result.get("project"));
        assertEquals("Demo", result.get("infobase"));
        assertTrue((Boolean) result.get("default"));
        verify(assoc).associate(eq(project), eq(ref), any(InfobaseAssociationSettings.class));
        verify(assoc).setDefaultInfobase(eq(project), eq(ref), any(InfobaseAssociationContext.class));
    }

    @Test
    public void call_setDefaultFalse_doesNotCallSetDefault() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("MyConf")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.findByName("Demo")).thenReturn(Optional.of(ref));
        IInfobaseAssociationManager assoc = mock(IInfobaseAssociationManager.class);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "MyConf"); args.put("infobase", "Demo"); args.put("setDefault", false);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) new AssociateInfobaseTool(() -> root, registry, assoc).call(args);
        assertFalse((Boolean) result.get("default"));
        verify(assoc, never()).setDefaultInfobase(any(), any(), any());
    }

    @Test
    public void call_projectNotOpen_throws() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(false);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("X")).thenReturn(project);

        Map<String, Object> args = new HashMap<>();
        args.put("project", "X"); args.put("infobase", "Demo");
        try {
            new AssociateInfobaseTool(() -> root, mock(InfobaseRegistry.class),
                                      mock(IInfobaseAssociationManager.class)).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_infobaseNotFound_throws() {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("X")).thenReturn(project);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.findByName("Missing")).thenReturn(Optional.empty());

        Map<String, Object> args = new HashMap<>();
        args.put("project", "X"); args.put("infobase", "Missing");
        try {
            new AssociateInfobaseTool(() -> root, registry, mock(IInfobaseAssociationManager.class)).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    @Test
    public void call_associateThrows_propagated() throws Exception {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true); when(project.isOpen()).thenReturn(true);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("X")).thenReturn(project);
        InfobaseReference ref = mock(InfobaseReference.class);
        InfobaseRegistry registry = mock(InfobaseRegistry.class);
        when(registry.findByName("Demo")).thenReturn(Optional.of(ref));
        IInfobaseAssociationManager assoc = mock(IInfobaseAssociationManager.class);
        org.mockito.Mockito.doThrow(new InfobaseAssociationException("nope"))
            .when(assoc).associate(eq(project), eq(ref), any(InfobaseAssociationSettings.class));

        Map<String, Object> args = new HashMap<>();
        args.put("project", "X"); args.put("infobase", "Demo");
        try {
            new AssociateInfobaseTool(() -> root, registry, assoc).call(args);
            fail("expected ToolException");
        } catch (ToolException e) { /* ok */ }
    }

    // ---------------------------------------------------------------- T80: контекст git-ветки

    private static final class Env {
        final IProject project = mock(IProject.class);
        final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        final InfobaseReference ref = mock(InfobaseReference.class);
        final InfobaseRegistry registry = mock(InfobaseRegistry.class);
        final IInfobaseAssociationManager assoc = mock(IInfobaseAssociationManager.class);

        Env() {
            when(project.exists()).thenReturn(true);
            when(project.isOpen()).thenReturn(true);
            when(root.getProject("MyConf")).thenReturn(project);
            when(registry.findByName("Demo")).thenReturn(Optional.of(ref));
        }

        Map<String, Object> call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext branch) throws Exception {
            Map<String, Object> args = new HashMap<>();
            args.put("project", "MyConf"); args.put("infobase", "Demo");
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) new AssociateInfobaseTool(() -> root, registry, assoc, branch)
                .call(args);
            return result;
        }
    }

    /** Основная база пишется в контекст текущей ветки (полный ref), а не в контекст по умолчанию. */
    @Test
    public void associate_usesCurrentBranchContext() throws Exception {
        Env env = new Env();
        InfobaseAssociationContext feature = InfobaseAssociationContext.of("refs/heads/feature/x");

        Map<String, Object> result = env.call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> feature));

        verify(env.assoc).setDefaultInfobase(env.project, env.ref, feature);
        // связь пишется в тот же контекст, иначе setDefaultInfobase не найдёт в нём базу
        verify(env.assoc).associate(env.project, env.ref, InfobaseAssociationSettings.notSynchronized(feature));
        assertEquals("refs/heads/feature/x", result.get("context"));
    }

    @Test
    public void noGit_usesDefaultContext() throws Exception {
        Env env = new Env();

        Map<String, Object> result = env.call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none());

        verify(env.assoc).setDefaultInfobase(env.project, env.ref, InfobaseAssociationContext.empty());
        assertEquals("default", result.get("context"));
    }

    /** Ветку определить не удалось: связь не пишется, чтобы основная база не ушла в контекст не той ветки. */
    @Test
    public void branchUnknown_refusedWithoutAnyWrite() throws Exception {
        Env env = new Env();
        try {
            env.call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> {
                throw new InfobaseAssociationException("репозиторий занят");
            }));
            fail("ветка неизвестна: ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("репозиторий занят"));
            assertTrue(e.getMessage(), e.getMessage().contains("не записана"));
        }
        verify(env.assoc, never()).associate(any(), any(), any());
        verify(env.assoc, never()).setDefaultInfobase(any(), any(), any());
    }

    /** Платформа отвергла основную базу контекста: понятный отказ, а не сырое IllegalArgumentException. */
    @Test
    public void setDefaultRejected_isClearRefusal() throws Exception {
        Env env = new Env();
        org.mockito.Mockito.doThrow(new IllegalArgumentException("not associated"))
            .when(env.assoc).setDefaultInfobase(any(), any(), any());
        try {
            env.call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none());
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не назначена"));
        }
    }

    /** Повторный вызов идемпотентен и ничего не отвязывает. */
    @Test
    public void repeatedCall_isIdempotent_andNeverDissociates() throws Exception {
        Env env = new Env();
        env.call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none());
        env.call(ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none());
        verify(env.assoc, org.mockito.Mockito.times(2)).setDefaultInfobase(env.project, env.ref,
            InfobaseAssociationContext.empty());
        verify(env.assoc, never()).dissociate(any(), any(), any());
    }
    @Test public void credentialsAreStoredBeforeAssociation() throws Exception {
        Env env = new Env();
        var ops = mock(ru.fedukhin.edt.mcp.tools.infobase.internal.ThickClientOps.class);
        var tool = new AssociateInfobaseTool(() -> env.root, env.registry, env.assoc,
            ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none(), null, ops);
        tool.call(Map.of("project", "MyConf", "infobase", "Demo", "user", "tester", "password", "test"));
        var order = org.mockito.Mockito.inOrder(ops, env.assoc);
        order.verify(ops).storeCredentials(env.ref, "tester", "test");
        order.verify(env.assoc).associate(eq(env.project), eq(env.ref), any(InfobaseAssociationSettings.class));
    }

    @Test public void dependentProjectsInheritTheParentsAssociation() throws Exception {
        for (var kind : java.util.List.of(com._1c.g5.v8.dt.core.platform.IExtensionProject.class,
                com._1c.g5.v8.dt.core.platform.IExternalObjectProject.class)) {
            Env env = new Env();
            var parent = mock(IProject.class);
            when(parent.getName()).thenReturn("Base");
            when(parent.isOpen()).thenReturn(true);
            var association = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation.class);
            org.mockito.Mockito.doReturn(java.util.List.of(env.ref)).when(association).getInfobases();
            when(env.ref.getName()).thenReturn("Demo");
            when(association.getDefaultInfobase()).thenReturn(env.ref);
            when(env.assoc.getAssociation(parent)).thenReturn(Optional.of(association));
            var projects = mock(com._1c.g5.v8.dt.core.platform.IV8ProjectManager.class);
            var dependent = mock(kind);
            when(dependent.getParentProject()).thenReturn(parent);
            when(projects.getProject(env.project)).thenReturn(dependent);
            var tool = new AssociateInfobaseTool(() -> env.root, env.registry, env.assoc,
                ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none(), projects, null);
            var result = tool.call(Map.of("project", "MyConf", "infobase", "Demo"));
            assertEquals(true, result.get("inherited"));
            assertEquals(true, result.get("default"));
            when(association.getDefaultInfobase()).thenReturn(null);
            try {
                tool.call(Map.of("project", "MyConf", "infobase", "Demo"));
                org.junit.Assert.fail("смена основной базы требует вызова для родителя");
            } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
                org.junit.Assert.assertTrue(e.getMessage(), e.getMessage().contains("setDefault=false"));
            }
            assertEquals("Base", result.get("via"));
            verify(env.assoc, never()).associate(any(), any(), any());
        }
    }

}
