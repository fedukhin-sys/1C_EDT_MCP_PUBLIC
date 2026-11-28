package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.util.List;
import com._1c.g5.v8.dt.refactoring.core.DeletionForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringRunner;

public class MdRefactoringRunnerTest {
    @Test public void dryRun_doesNotPerform() throws Exception {
        IRefactoring ref = mock(IRefactoring.class);
        when(ref.getStatus()).thenReturn(new RefactoringStatus());
        when(ref.getTitle()).thenReturn("Переименование");
        var result = MdRefactoringRunner.run(List.of(ref), true);
        assertFalse(result.performed());
        assertTrue(result.problems().isEmpty());
        verify(ref, never()).perform();
    }

    @Test public void errorProblem_refusedBeforeAnyOperation() {
        var first = mock(IRefactoring.class);
        var blocked = mock(IRefactoring.class);
        when(first.getStatus()).thenReturn(new RefactoringStatus());
        var status = new RefactoringStatus();
        status.addProblem(mock(DeletionForbiddenProblem.class));
        when(blocked.getStatus()).thenReturn(status);
        assertThrows(ToolException.class, () -> MdRefactoringRunner.run(List.of(first, blocked), false));
        verify(first, never()).perform();
        verify(blocked, never()).perform();
    }
}
