package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import org.eclipse.core.resources.IProject;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext;

/** T80: контекст связей берётся у провайдера платформы; на старой ветке EDT его нет, и это не ошибка. */
public class BranchContextTest {

    /** Провайдер с тем же методом, что у {@code IInfobaseAssociationContextProvider}. */
    public static class FakeProvider {
        public InfobaseAssociationContext answer = InfobaseAssociationContext.of("refs/heads/feature/x");
        public InfobaseAssociationException failure;

        public InfobaseAssociationContext get(IProject project) throws InfobaseAssociationException {
            if (failure != null) {
                throw failure;
            }
            return answer;
        }
    }

    private static IProject project() {
        IProject p = mock(IProject.class);
        when(p.getName()).thenReturn("Proj");
        return p;
    }

    private static BranchContext with(FakeProvider provider) {
        return BranchContext.reflective(name -> FakeProvider.class, type -> provider);
    }

    @Test
    public void oldBranch_fallsBackToEmpty() {
        BranchContext noClass = BranchContext.reflective(name -> {
            throw new ClassNotFoundException(name);
        }, type -> null);
        BranchContext.Current current = noClass.current(project());
        assertFalse(current.hasBranch());
        assertNull("старая ветка без провайдера не проблема", current.problem());
        assertTrue(String.valueOf(current.note()), current.note().contains("IInfobaseAssociationContextProvider"));
        assertEquals("default", current.label());
        assertEquals(InfobaseAssociationContext.empty(), current.context());
    }

    @Test
    public void oldBranch_linkageErrorOrMissingMethod_fallsBackToEmpty() {
        BranchContext linkage = BranchContext.reflective(name -> {
            throw new NoClassDefFoundError(name);
        }, type -> null);
        assertNull(linkage.current(project()).problem());
        assertFalse(linkage.current(project()).hasBranch());

        BranchContext noMethod = BranchContext.reflective(name -> Object.class, type -> new Object());
        assertNull(noMethod.current(project()).problem());
        assertFalse(noMethod.current(project()).hasBranch());
    }

    @Test
    public void currentBranch_comesFromProvider() {
        BranchContext.Current current = with(new FakeProvider()).current(project());
        assertTrue(current.hasBranch());
        assertNull(current.problem());
        assertEquals("refs/heads/feature/x", current.label());
    }

    @Test
    public void noGit_providerGivesDefaultContext() {
        FakeProvider provider = new FakeProvider();
        provider.answer = InfobaseAssociationContext.empty();
        BranchContext.Current current = with(provider).current(project());
        assertFalse(current.hasBranch());
        assertNull(current.problem());
    }

    @Test
    public void providerFails_isProblemNotDefaultContext() {
        FakeProvider provider = new FakeProvider();
        provider.failure = new InfobaseAssociationException("репозиторий занят");
        BranchContext.Current current = with(provider).current(project());
        assertFalse(current.hasBranch());
        assertTrue(String.valueOf(current.problem()), current.problem().contains("репозиторий занят"));
        assertTrue(current.problem(), current.problem().contains("Proj"));
    }

    @Test
    public void serviceUnavailable_isProblem() {
        BranchContext throwing = BranchContext.reflective(name -> FakeProvider.class, type -> {
            throw new IllegalStateException("сервис не поднят");
        });
        assertTrue(throwing.current(project()).problem().contains("сервис не поднят"));
        BranchContext missing = BranchContext.reflective(name -> FakeProvider.class, type -> null);
        assertTrue(missing.current(project()).problem().contains("не найден"));
    }

    /** На старой ветке EDT у контекста нет {@code getContext}: LinkageError - ветки нет, не падение. */
    @Test
    public void missingGetContextMeansNoBranch() {
        assertFalse(BranchContext.Current.keyOf(() -> {
            throw new NoSuchMethodError("getContext");
        }).isPresent());
        assertTrue(BranchContext.Current.keyOf(() -> java.util.Optional.of("refs/heads/x")).isPresent());
        assertFalse(new BranchContext.Current(InfobaseAssociationContext.empty(), null).hasBranch());
        assertTrue(new BranchContext.Current(InfobaseAssociationContext.of("refs/heads/x"), null).hasBranch());
    }
}
