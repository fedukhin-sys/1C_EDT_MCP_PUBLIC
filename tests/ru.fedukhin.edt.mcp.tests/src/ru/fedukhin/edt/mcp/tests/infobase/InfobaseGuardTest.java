package ru.fedukhin.edt.mcp.tests.infobase;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseGuard;

/**
 * Список информационных баз общий на пользователя, поэтому deploy_project и
 * run_tests могут увести расширение в чужую базу по одной опечатке. Сверка с
 * ассоциацией проекта — единственное, что от этого защищает: маршрутизация по
 * портам тут бессильна, ошибка происходит внутри правильной инстанции.
 */
public class InfobaseGuardTest {

    private static Optional<Set<String>> linked(String... names) {
        return Optional.of(new LinkedHashSet<>(List.of(names)));
    }

    @Test
    public void matchingAssociation_passesWithoutWarning() throws Exception {
        Optional<String> w = InfobaseGuard.check("DemoExt", "DemoBase", linked("DemoBase"), false);
        assertTrue("совпадение — молча пропускаем", w.isEmpty());
    }

    /** Проект может быть связан с несколькими базами — любая из них законна. */
    @Test
    public void anyAssociatedInfobase_passes() throws Exception {
        Optional<String> w = InfobaseGuard.check("DemoExt", "DemoBase2", linked("DemoBase", "DemoBase2"), false);
        assertTrue(w.isEmpty());
    }

    @Test
    public void mismatchedAssociation_isRefused() {
        try {
            InfobaseGuard.check("DemoExt", "OtherBase", linked("DemoBase"), false);
            fail("ожидался отказ: база не та, с которой связан проект");
        } catch (ToolException e) {
            assertTrue("в тексте должны быть обе базы, было: " + e.getMessage(),
                    e.getMessage().contains("OtherBase") && e.getMessage().contains("DemoBase"));
            assertTrue("должен подсказывать обходной путь, было: " + e.getMessage(),
                    e.getMessage().contains("allowForeignInfobase"));
        }
    }

    @Test
    public void mismatchedAssociation_passesWhenExplicitlyAllowed() throws Exception {
        Optional<String> w = InfobaseGuard.check("DemoExt", "OtherBase", linked("DemoBase"), true);
        assertTrue("при явном разрешении должно остаться предупреждение", w.isPresent());
        assertTrue(w.get().contains("OtherBase"));
    }

    /**
     * Блокировать при незаданной ассоциации нельзя: это сломало бы существующие
     * рабочие процессы, где связь просто не проставлена. Но предупредить надо —
     * пользователь должен знать, что защита не работает.
     */
    @Test
    public void emptyAssociation_passesWithWarning() throws Exception {
        Optional<String> w = InfobaseGuard.check("DemoExt", "OtherBase", Optional.of(Set.of()), false);
        assertTrue(w.isPresent());
        assertTrue("подсказывает, чем починить, было: " + w.get(),
                w.get().contains("associate_infobase"));
    }

    /** T104: без связи EDT поднимает агент заново на каждом шаге; предупреждение называет эту цену. */
    @Test
    public void emptyAssociation_warningExplainsSlowDeploy() throws Exception {
        String w = InfobaseGuard.check("DemoExt", "OtherBase", Optional.of(Set.of()), false).orElseThrow();
        assertTrue(w, w.contains("17"));
        assertTrue(w, w.contains("агент"));
        assertTrue(w, w.contains("associate_infobase"));
    }

    /**
     * «Спросить не удалось» ≠ «ассоциации нет». В первом случае молчим: иначе
     * каждый деплой в среде без менеджера ассоциаций тащил бы предупреждение,
     * которого пользователь не заказывал.
     */
    @Test
    public void unknownAssociation_isSilent() throws Exception {
        assertTrue(InfobaseGuard.check("DemoExt", "OtherBase", Optional.empty(), false).isEmpty());
        assertTrue(InfobaseGuard.check("DemoExt", "OtherBase", null, false).isEmpty());
    }

    /** Недоступный менеджер ассоциаций не должен ронять операцию. */
    @Test
    public void associatedNames_onNullManager_isUnknown() {
        assertTrue("это именно «неизвестно», а не «ассоциаций нет»",
                InfobaseGuard.associatedNames(null, null).isEmpty());
    }

    // ---------------------------------------------------------------- T80: контекст git-ветки

    private static org.eclipse.core.resources.IProject project() {
        return org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
    }

    private static com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation association(String name) {
        com._1c.g5.v8.dt.platform.services.model.InfobaseReference ref =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.model.InfobaseReference.class);
        org.mockito.Mockito.when(ref.getName()).thenReturn(name);
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation a =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation.class);
        org.mockito.Mockito.doReturn(List.of(ref)).when(a).getInfobases();
        return a;
    }

    @Test public void sameNameDifferentRegistrationRefused() throws Exception {
        var project = project();
        var assoc = org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        var binding = association("Демо");
        var linked = binding.getInfobases().iterator().next();
        var other = org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.model.InfobaseReference.class);
        org.mockito.Mockito.when(linked.getUuid()).thenReturn(java.util.UUID.randomUUID());
        org.mockito.Mockito.when(other.getName()).thenReturn("Демо");
        org.mockito.Mockito.when(other.getUuid()).thenReturn(java.util.UUID.randomUUID());
        org.mockito.Mockito.when(assoc.getAssociation(project)).thenReturn(Optional.of(binding));
        var branch = ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none();
        org.junit.Assert.assertThrows(ToolException.class,
            () -> InfobaseGuard.checkWrite(project, "Демо", other, assoc, null, false, branch));
        assertTrue(InfobaseGuard.checkWrite(project, "Демо", linked, assoc, null, false, branch).warning().isEmpty());
    }

    /**
     * Сверка идёт по связям той ветки, на которой проект стоит в момент вызова: проверка под замком снова
     * спрашивает контекст, и переключение ветки между сверкой в вызове и замком не пропускает чужую базу.
     */
    @Test
    public void guardRechecksUnderLock() throws Exception {
        com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext mainBranch =
            com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext.of("refs/heads/main");
        com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext feature =
            com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext.of("refs/heads/feature/x");
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        org.eclipse.core.resources.IProject project = project();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation onMain = association("BaseMain");
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation onFeature = association("BaseFeature");
        org.mockito.Mockito.when(assoc.getAssociation(project, mainBranch)).thenReturn(Optional.of(onMain));
        org.mockito.Mockito.when(assoc.getAssociation(project, feature)).thenReturn(Optional.of(onFeature));
        java.util.concurrent.atomic.AtomicReference<com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext> now =
            new java.util.concurrent.atomic.AtomicReference<>(mainBranch);
        ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext branch =
            ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> now.get());

        Optional<Set<String>> inCall = InfobaseGuard.associatedNames(assoc, project, branch);
        assertTrue(InfobaseGuard.check("P", "BaseMain", inCall, false).isEmpty());

        now.set(feature);   // ветку переключили до взятия замка
        Optional<Set<String>> underLock = InfobaseGuard.associatedNames(assoc, project, branch);
        try {
            InfobaseGuard.check("P", "BaseMain", underLock, false);
            fail("под замком проект уже на другой ветке: база прежней ветки чужая");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("BaseFeature"));
        }
    }

    /** Ветки нет или она неизвестна: штатное чтение без контекста, защита не отключается. */
    @Test
    public void noBranchContext_readsPlainAssociation() throws Exception {
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        org.eclipse.core.resources.IProject project = project();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation plain = association("Base");
        org.mockito.Mockito.when(assoc.getAssociation(project)).thenReturn(Optional.of(plain));
        Optional<Set<String>> names = InfobaseGuard.associatedNames(assoc, project,
            ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none());
        assertTrue(names.get().contains("Base"));
    }

    /** Ветка проекта не определена: отказ без allowForeignInfobase, с флагом работа идёт с предупреждением. */
    @Test
    public void checkProject_branchUnknown_refusedUnlessForeignAllowed() throws Exception {
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        org.eclipse.core.resources.IProject project = project();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation plain = association("Base");
        org.mockito.Mockito.when(assoc.getAssociation(project)).thenReturn(Optional.of(plain));
        ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext broken =
            ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.of(p -> {
                throw new com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException("нет");
            });
        try {
            InfobaseGuard.checkProject("P", "Base", assoc, project, false, broken);
            fail("ветка неизвестна: ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("allowForeignInfobase"));
        }
        Optional<String> warning = InfobaseGuard.checkProject("P", "Base", assoc, project, true, broken);
        assertTrue(warning.orElse(""), warning.orElse("").contains("без учёта ветки"));
    }

    @Test
    public void checkProject_knownBranch_behavesAsCheck() throws Exception {
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager assoc =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        org.eclipse.core.resources.IProject project = project();
        com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation plain = association("Base");
        org.mockito.Mockito.when(assoc.getAssociation(project)).thenReturn(Optional.of(plain));
        assertTrue(InfobaseGuard.checkProject("P", "Base", assoc, project, false,
            ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext.none()).isEmpty());
    }
}
