package ru.fedukhin.edt.mcp.tests.tools.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.client.internal.LaunchConfigService;

public class LaunchConfigServiceTest {

    private static ILaunchManager managerWith(ILaunchConfiguration... configs) throws Exception {
        ILaunchManager manager = mock(ILaunchManager.class);
        ILaunchConfigurationType type = mock(ILaunchConfigurationType.class);
        when(manager.getLaunchConfigurationType(LaunchConfigService.RUNTIME_CLIENT_TYPE_ID))
            .thenReturn(type);
        when(manager.getLaunchConfigurations(type)).thenReturn(configs);
        return manager;
    }

    private static ILaunchConfiguration named(String name) {
        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getName()).thenReturn(name);
        return cfg;
    }

    @Test public void diagnosticUserFollowsInfobaseAndProfileAccessMode() throws Exception {
        var access = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessManager.class);
        var settings = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAccessSettings.class);
        var ref = mock(com._1c.g5.v8.dt.platform.services.model.InfobaseReference.class);
        var profile = mock(ILaunchConfiguration.class);
        var service = new LaunchConfigService(mock(ILaunchManager.class), access);
        when(profile.getAttribute(LaunchConfigService.ATTR_USE_INFOBASE_ACCESS, true)).thenReturn(true);
        when(access.resolveSettings(ref)).thenReturn(settings);
        when(settings.access()).thenReturn(com._1c.g5.v8.dt.platform.services.model.InfobaseAccess.INFOBASE);
        when(settings.userName()).thenReturn("ТестовыйПользователь");
        assertEquals("ТестовыйПользователь", service.diagnosticUser(profile, ref));
        when(settings.access()).thenReturn(com._1c.g5.v8.dt.platform.services.model.InfobaseAccess.OS);
        org.junit.Assert.assertNull(service.diagnosticUser(profile, ref));
        when(profile.getAttribute(LaunchConfigService.ATTR_USE_INFOBASE_ACCESS, true)).thenReturn(false);
        when(profile.getAttribute(LaunchConfigService.ATTR_LAUNCH_USER_NAME, "")).thenReturn("Профиль");
        assertEquals("Профиль", service.diagnosticUser(profile, ref));
        when(profile.getAttribute(LaunchConfigService.ATTR_OS_INFOBASE_ACCESS, false)).thenReturn(true);
        org.junit.Assert.assertNull(service.diagnosticUser(profile, ref));
        org.mockito.Mockito.verify(settings, org.mockito.Mockito.never()).password();
    }

    @Test
    public void list_returnsOnlyRuntimeClientConfigs() throws Exception {
        ILaunchConfiguration a = named("A");
        ILaunchConfiguration b = named("B");
        LaunchConfigService service = new LaunchConfigService(managerWith(a, b));

        List<ILaunchConfiguration> got = service.list();

        assertEquals(2, got.size());
        assertSame(a, got.get(0));
        assertSame(b, got.get(1));
    }

    @Test
    public void list_typeNotRegistered_throwsWithTypeId() throws Exception {
        ILaunchManager manager = mock(ILaunchManager.class);
        when(manager.getLaunchConfigurationType(LaunchConfigService.RUNTIME_CLIENT_TYPE_ID))
            .thenReturn(null);
        try {
            new LaunchConfigService(manager).list();
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains(LaunchConfigService.RUNTIME_CLIENT_TYPE_ID));
        }
    }

    @Test
    public void findByName_exactMatch() throws Exception {
        ILaunchConfiguration target = named("Upiter Тонкий клиент");
        LaunchConfigService service = new LaunchConfigService(managerWith(named("Другая"), target));

        assertSame(target, service.findByName("Upiter Тонкий клиент"));
    }

    @Test
    public void findByName_miss_errorListsAvailableNames() throws Exception {
        LaunchConfigService service = new LaunchConfigService(managerWith(named("Upiter Тонкий клиент")));
        try {
            service.findByName("Нет такой");
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue("сообщение должно перечислять доступные конфигурации: " + e.getMessage(),
                e.getMessage().contains("Upiter Тонкий клиент"));
        }
    }

    @Test
    public void launch_completes_returnsLaunch() throws Exception {
        ILaunchConfiguration cfg = named("Cfg");
        ILaunch launch = mock(ILaunch.class);
        when(cfg.launch(eq("run"), any(IProgressMonitor.class))).thenReturn(launch);
        LaunchConfigService service = new LaunchConfigService(mock(ILaunchManager.class));

        ILaunch got = service.launch(cfg, "run", new org.eclipse.core.runtime.NullProgressMonitor()).launch();

        assertSame(launch, got);
    }

    /** EDT отменяет монитор и возвращается без исключения (сбой обновления базы): это видно в итоге. */
    @Test
    public void launch_monitorCanceledByEdt_isReported() throws Exception {
        ILaunchConfiguration cfg = named("Cancel");
        when(cfg.launch(eq("run"), any(IProgressMonitor.class))).thenAnswer(inv -> {
            inv.<IProgressMonitor>getArgument(1).setCanceled(true);
            return mock(ILaunch.class);
        });
        LaunchConfigService service = new LaunchConfigService(mock(ILaunchManager.class));

        LaunchConfigService.Attempt attempt = service.launch(cfg, "run", new org.eclipse.core.runtime.NullProgressMonitor());

        org.junit.Assert.assertNotNull(attempt.launch());
        assertTrue(attempt.monitorCanceled());
    }

    @Test
    public void cancellationRequestedByJobIsSeparateFromEdtAbandonment() throws Exception {
        ILaunchConfiguration cfg = named("Cancel");
        var job = new org.eclipse.core.runtime.NullProgressMonitor();
        ILaunch launch = mock(ILaunch.class);
        when(cfg.launch(eq("run"), any(IProgressMonitor.class))).thenAnswer(inv -> {
            job.setCanceled(true);
            assertTrue(inv.<IProgressMonitor>getArgument(1).isCanceled());
            return launch;
        });
        var attempt = new LaunchConfigService(mock(ILaunchManager.class)).launch(cfg, "run", job);
        assertSame(launch, attempt.launch());
        assertFalse(attempt.monitorCanceled());
    }

    @Test
    public void launch_delegateThrows_wrappedAsToolException() throws Exception {
        ILaunchConfiguration cfg = named("Broken");
        when(cfg.launch(eq("run"), any(IProgressMonitor.class)))
            .thenThrow(new IllegalStateException("boom"));
        LaunchConfigService service = new LaunchConfigService(mock(ILaunchManager.class));
        try {
            service.launch(cfg, "run", new org.eclipse.core.runtime.NullProgressMonitor());
            fail("expected ToolException");
        } catch (ToolException e) {
            assertTrue(e.getMessage().contains("boom"));
        }
    }
}
