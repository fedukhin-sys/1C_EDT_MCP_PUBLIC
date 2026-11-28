package ru.fedukhin.edt.mcp.tests.tools.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.client.internal.InfobaseLookup;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchConfigService;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchPreflight;
import ru.fedukhin.edt.mcp.tools.infobase.internal.EdtApplicationState;

/** Предпроверка запуска: что не определилось, не падает исключением, а становится причиной в {@code updateError}. */
public class LaunchPreflightTest {

    private static ILaunchConfiguration config(String project, String application, String clientType)
            throws Exception {
        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getAttribute(eq(LaunchConfigService.ATTR_PROJECT_NAME), anyString())).thenReturn(project);
        when(cfg.getAttribute(eq(LaunchConfigService.ATTR_APPLICATION_ID), anyString())).thenReturn(application);
        when(cfg.getAttribute(eq(LaunchConfigService.ATTR_CLIENT_TYPE), anyString())).thenReturn(clientType);
        return cfg;
    }

    private static LaunchPreflight plain() {
        return new LaunchPreflight(mock(InfobaseLookup.class), name -> null, p -> List.of(), (p, ib) -> null);
    }

    private static IProject project(String name) {
        IProject p = mock(IProject.class);
        when(p.getName()).thenReturn(name);
        IFolder src = mock(IFolder.class);
        when(p.getFolder("src")).thenReturn(src);
        when(src.isSynchronized(IResource.DEPTH_INFINITE)).thenReturn(true);
        return p;
    }

    private static final String APP = UUID.randomUUID().toString();

    /** Предпроверка с одной базой, основным проектом {@code main} и заданными расширениями и состояниями. */
    private static LaunchPreflight with(IProject main, LaunchPreflight.ExtensionLister lister,
                                        java.util.function.Function<String, EdtApplicationState.Result> states) {
        InfobaseReference ib = mock(InfobaseReference.class);
        when(ib.getName()).thenReturn("Демо");
        InfobaseLookup lookup = mock(InfobaseLookup.class);
        when(lookup.findByUuid(UUID.fromString(APP))).thenReturn(Optional.of(ib));
        return new LaunchPreflight(lookup, name -> main, lister, (p, i) -> states.apply(p.getName()));
    }

    private static EdtApplicationState.Result st(String state) {
        return new EdtApplicationState.Result(state, null);
    }

    @Test
    public void dirtyExtension_withCleanConfiguration_isReportedByName() throws Exception {
        IProject main = project("Основной");
        IProject ext = project("Расширение1");
        LaunchPreflight.Target t = with(main, c -> List.of(ext),
            n -> st(n.equals("Расширение1") ? "INCREMENTAL_UPDATE_REQUIRED" : "UPDATED"))
            .inspect(config("Основной", APP, "x.ThinClient"));
        assertEquals("INCREMENTAL_UPDATE_REQUIRED", t.updateState());
        assertEquals("Расширение1", t.stateProject());
    }

    @Test
    public void extensionListFailure_isUnknown() throws Exception {
        IProject main = project("Основной");
        LaunchPreflight.Target t = with(main, c -> { throw new IllegalStateException("нет менеджера"); },
            n -> st("UPDATED")).inspect(config("Основной", APP, "x.ThinClient"));
        assertNull(t.updateState());
        assertTrue(t.updateError(), t.updateError().contains("список расширений"));
    }

    @Test
    public void extensionStateUnknown_isUnknownNamingProject() throws Exception {
        IProject main = project("Основной");
        IProject ext = project("Расширение1");
        LaunchPreflight.Target t = with(main, c -> List.of(ext),
            n -> n.equals("Расширение1") ? new EdtApplicationState.Result(null, "сбой") : st("UPDATED"))
            .inspect(config("Основной", APP, "x.ThinClient"));
        assertNull(t.updateState());
        assertEquals("Расширение1", t.stateProject());
    }

    @Test
    public void externalEditInExtensionInvalidatesCachedUpdatedState() throws Exception {
        IProject main = project("Основной");
        IProject extension = project("Расширение");
        when(extension.getFolder("src").isSynchronized(IResource.DEPTH_INFINITE)).thenReturn(false);
        var target = with(main, p -> List.of(extension), name -> st("UPDATED"))
            .inspect(config("Основной", APP, "x.ThinClient"));
        assertNull(target.updateState());
        assertEquals("Расширение", target.stateProject());
        assertTrue(target.updateError().contains("src"));
    }

    @Test
    public void allClean_isUpdated() throws Exception {
        IProject main = project("Основной");
        LaunchPreflight.Target t = with(main, c -> List.of(project("Р")), n -> st("UPDATED"))
            .inspect(config("Основной", APP, "x.ThinClient"));
        assertEquals("UPDATED", t.updateState());
    }

    @Test
    public void noProject_unknownWithReason() throws Exception {
        LaunchPreflight.Target t = plain()
            .inspect(config("", "", "x.ThinClient"));
        assertNull(t.updateState());
        assertNotNull(t.updateError());
        assertTrue(t.updateError(), t.updateError().contains("проект"));
    }

    @Test
    public void applicationIsNotUuid_infobaseUnknown() throws Exception {
        LaunchPreflight.Target t = plain()
            .inspect(config("Проект", "не-uuid", "x.ThinClient"));
        assertNull(t.infobase());
        assertNull(t.updateState());
        assertTrue(t.updateError(), t.updateError().contains("ATTR_APPLICATION_ID"));
    }

    @Test
    public void webClient_isRecognised() throws Exception {
        LaunchPreflight.Target t = plain()
            .inspect(config("Проект", "", "com._1c.g5.componentTypes.WebClient"));
        assertEquals(true, t.webClient());
    }
}
