package ru.fedukhin.edt.mcp.tests.tools.debug;

import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.IBreakpointManager;
import org.eclipse.debug.core.model.IBreakpoint;
import org.junit.Test;
import com._1c.g5.v8.dt.debug.core.model.breakpoints.IBslExceptionBreakpoint;
import ru.fedukhin.edt.mcp.tools.debug.internal.ExceptionBreakpointService;

/**
 * Тесты {@link ExceptionBreakpointService} — идемпотентность поиска уже установленного
 * catch-all и снятие breakpoint'а.
 *
 * <p>Путь создания нового breakpoint'а здесь не покрыт намеренно: он инстанцирует
 * непубличный EDT-класс {@code BslExceptionBreakpoint} рефлексией и создаёт marker на
 * реальном ресурсе workspace — это территория live-smoke, а не юнит-теста.
 */
public class ExceptionBreakpointServiceTest {

    /** Breakpoint, который одновременно IBreakpoint и IBslExceptionBreakpoint — как в EDT. */
    private static IBslExceptionBreakpoint exceptionBreakpoint(boolean catchAll) throws CoreException {
        IBslExceptionBreakpoint bp = mock(IBslExceptionBreakpoint.class,
                withSettings().extraInterfaces(IBreakpoint.class));
        when(bp.isCatchAllExceptions()).thenReturn(catchAll);
        return bp;
    }

    private static ExceptionBreakpointService serviceWith(IBreakpointManager manager) {
        return new ExceptionBreakpointService(manager, () -> mock(IWorkspaceRoot.class));
    }

    @Test
    public void installCatchAll_existingCatchAll_isReusedNotRecreated() throws Exception {
        IBslExceptionBreakpoint existing = exceptionBreakpoint(true);
        IBreakpointManager manager = mock(IBreakpointManager.class);
        when(manager.getBreakpoints()).thenReturn(new IBreakpoint[] { (IBreakpoint) existing });

        IBreakpoint result = serviceWith(manager).installCatchAll();

        assertSame("повторный debug_client не должен плодить catch-all", existing, result);
        verify(manager, never()).addBreakpoint(any());
    }

    @Test
    public void installCatchAll_ignoresNonCatchAllExceptionBreakpoints() throws Exception {
        // Точечный exception breakpoint пользователя не должен приниматься за наш catch-all.
        IBslExceptionBreakpoint narrow = exceptionBreakpoint(false);
        IBreakpointManager manager = mock(IBreakpointManager.class);
        when(manager.getBreakpoints()).thenReturn(new IBreakpoint[] { (IBreakpoint) narrow });

        try {
            IBreakpoint result = serviceWith(manager).installCatchAll();
            org.junit.Assert.assertNotSame(narrow, result);
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException expected) {
            // Пойдя мимо existing, сервис ушёл в путь создания (рефлексия + marker на
            // ресурсе) и упал на моках — это и подтверждает, что narrow не был переиспользован.
        }
        verify(narrow).isCatchAllExceptions();
    }

    @Test
    public void installCatchAll_skipsBreakpointWithUnreadableMarker() throws Exception {
        // isCatchAllExceptions() читает marker; если marker уже удалён — CoreException.
        // Такой breakpoint надо пропустить, а не ронять весь debug_client.
        IBslExceptionBreakpoint broken = mock(IBslExceptionBreakpoint.class,
                withSettings().extraInterfaces(IBreakpoint.class));
        when(broken.isCatchAllExceptions())
                .thenThrow(new CoreException(new Status(IStatus.ERROR, "test", "marker gone")));
        IBreakpointManager manager = mock(IBreakpointManager.class);
        when(manager.getBreakpoints()).thenReturn(new IBreakpoint[] { (IBreakpoint) broken });

        try {
            serviceWith(manager).installCatchAll();
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException expected) {
            // дошли до пути создания — значит, битый breakpoint не подобран как готовый
        }
        verify(broken).isCatchAllExceptions();
    }

    /**
     * Сервис с подменённым созданием: настоящее идёт через закрытый класс EDT и маркер на реальном ресурсе.
     * Реестр точек менеджера ведётся здесь, чтобы повторная установка видела прежнюю точку.
     */
    private static final class Fixture {
        final java.util.List<IBreakpoint> registered = new java.util.ArrayList<>();
        final IBreakpointManager manager = mock(IBreakpointManager.class);
        int created;
        final ExceptionBreakpointService service;

        Fixture() throws Exception {
            when(manager.getBreakpoints()).thenAnswer(inv -> registered.toArray(new IBreakpoint[0]));
            doAnswer(inv -> {
                registered.remove((IBreakpoint) inv.getArgument(0));
                return null;
            }).when(manager).removeBreakpoint(any(), anyBoolean());
            service = new ExceptionBreakpointService(manager, () -> mock(IWorkspaceRoot.class)) {
                @Override
                protected IBreakpoint createCatchAll() {
                    created++;
                    IBreakpoint bp = mock(IBreakpoint.class);
                    registered.add(bp);
                    return bp;
                }
            };
        }
    }

    @Test
    public void remove_ownedBreakpoint_deletesBreakpointAndItsMarker() throws Exception {
        Fixture f = new Fixture();
        IBreakpoint bp = f.service.installCatchAll();

        f.service.remove(bp);

        verify(f.manager).removeBreakpoint(bp, true);
    }

    @Test
    public void twoSessions_firstEnd_keepsStopOnError() throws Exception {
        Fixture f = new Fixture();
        IBreakpoint forA = f.service.installCatchAll();
        IBreakpoint forB = f.service.installCatchAll();
        assertSame("одна общая точка на обе сессии", forA, forB);
        org.junit.Assert.assertEquals(1, f.created);

        f.service.remove(forA);   // первая сессия закончилась
        verify(f.manager, never()).removeBreakpoint(any(), anyBoolean());

        f.service.remove(forB);   // последняя владелица ушла
        verify(f.manager).removeBreakpoint(forA, true);
    }

    @Test
    public void userBreakpoint_notRemovedOnEnd() throws Exception {
        Fixture f = new Fixture();
        IBslExceptionBreakpoint users = exceptionBreakpoint(true);
        f.registered.add((IBreakpoint) users);

        IBreakpoint got = f.service.installCatchAll();
        assertSame("точка пользователя переиспользуется", users, got);
        org.junit.Assert.assertEquals("своя не создавалась", 0, f.created);

        f.service.remove(got);    // конец сессии

        verify(f.manager, never()).removeBreakpoint(any(), anyBoolean());
    }

    @Test
    public void ownedBreakpointDeletedByUser_nextInstallCreatesFresh() throws Exception {
        Fixture f = new Fixture();
        IBreakpoint first = f.service.installCatchAll();
        f.registered.clear();   // пользователь удалил точку в окне

        IBreakpoint second = f.service.installCatchAll();

        org.junit.Assert.assertNotSame(first, second);
        org.junit.Assert.assertEquals(2, f.created);
    }

    @Test
    public void remove_null_isNoOp() throws Exception {
        IBreakpointManager manager = mock(IBreakpointManager.class);

        serviceWith(manager).remove(null);

        verify(manager, never()).removeBreakpoint(any(), anyBoolean());
    }

    @Test
    public void remove_managerThrows_isSwallowed() throws Exception {
        // remove() зовётся с путей уборки (stop_debug, откат неудачного запуска) —
        // сбой удаления marker'а не должен подменять исходную ошибку.
        Fixture f = new Fixture();
        IBreakpoint bp = f.service.installCatchAll();
        doThrow(new CoreException(new Status(IStatus.ERROR, "test", "boom")))
                .when(f.manager).removeBreakpoint(eq(bp), anyBoolean());

        f.service.remove(bp);   // не должно бросить

        verify(f.manager).removeBreakpoint(bp, true);
    }
}
