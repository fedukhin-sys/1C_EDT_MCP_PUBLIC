package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.refactoring.core.CleanReferenceProblem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Сначала проверяет все операции, включая зависимые расширения, затем применяет их в исходном порядке EDT. */
public final class MdRefactoringRunner {
    private MdRefactoringRunner() {}

    public record Result(List<String> items, List<String> problems, boolean performed) {}

    public static Result run(Collection<IRefactoring> operations, boolean dryRun) throws ToolException {
        if (operations == null || operations.isEmpty()) throw new ToolException("EDT не предложила ни одной операции рефакторинга");
        List<String> items = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (IRefactoring operation : operations) {
            var status = operation.getStatus();
            if (status == null) throw new ToolException("EDT не вернула состояние рефакторинга");
            for (var problem : status.getProblems()) problems.add(describe(problem));
            for (var item : operation.getItems()) {
                String selection = item.isOptional() ? (item.isChecked() ? " [выбрано]" : " [пропущено]") : "";
                String name = item.getName();
                if (name == null || name.isBlank()) name = item.getClass().getSimpleName();
                items.add(name + selection);
            }
        }
        if (!dryRun) {
            if (!problems.isEmpty()) throw new ToolException("EDT отклонила рефакторинг: " + String.join(", ", problems));
            for (IRefactoring operation : operations) operation.perform();
        }
        return new Result(List.copyOf(items), List.copyOf(problems), !dryRun);
    }

    private static String describe(IRefactoringProblem problem) {
        String type = problem.getClass().getSimpleName();
        if (problem instanceof CleanReferenceProblem reference) {
            var feature = reference.getReference();
            String name = feature == null ? "?" : feature.getName();
            return type + " (" + reference.getReferencingObjectId() + "." + name + ")";
        }
        if (problem.getObject() instanceof IBmObject obj) {
            return type + " (" + Objects.toString(obj.bmGetFqn(), Long.toString(obj.bmGetId())) + ")";
        }
        return type;
    }
}
