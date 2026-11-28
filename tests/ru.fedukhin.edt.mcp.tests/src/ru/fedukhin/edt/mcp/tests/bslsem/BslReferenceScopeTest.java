package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslReferenceScope;

public class BslReferenceScopeTest {
    @Test public void scopeContainsOnlySelectedProjects() {
        var wanted = URI.createURI("platform:/resource/P/src/M.bsl");
        var foreign = URI.createURI("platform:/resource/Q/src/M.bsl");
        var scope = BslReferenceScope.select(List.of(wanted, foreign), Set.of("P"));
        assertEquals(Set.of(wanted), scope.sources());
        assertFalse(scope.widened());
    }
    @Test public void unclassifiableUri_fallsBackToFullScope() {
        var wanted = URI.createURI("platform:/resource/P/src/M.bsl");
        var foreign = URI.createURI("platform:/resource/Q/src/M.bsl");
        var opaque = URI.createURI("unknown:/M");
        var scope = BslReferenceScope.select(List.of(wanted, foreign, opaque), Set.of("P"));
        assertEquals(Set.of(wanted, foreign, opaque), scope.sources());
        assertTrue(scope.widened());
        assertTrue(BslReferenceScope.select(List.of(foreign), Set.of()).widened());
    }
}
