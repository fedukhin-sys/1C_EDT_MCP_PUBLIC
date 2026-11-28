package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Одна операция над верхнеуровневым объектом. Для удаления новое имя отсутствует. */
public record MdRefactoringRequest(String project, String fqn, String newName) {
    public static MdRefactoringRequest parse(Map<String, Object> args, boolean rename) throws ToolException {
        String project = required(args, "project");
        String fqn = required(args, "fqn");
        String[] parts = fqn.split("\\.", -1);
        if (parts.length != 2) throw new ToolException("Ожидается FQN верхнего объекта Kind.Name");
        MdNames.requireValid(parts[0]);
        MdNames.requireValid(parts[1]);
        String newName = rename ? required(args, "newName") : null;
        if (rename) {
            MdNames.requireValid(newName);
            if (newName.equalsIgnoreCase(parts[1])) throw new ToolException("Имена совпадают без учёта регистра");
        }
        return new MdRefactoringRequest(project, fqn, newName);
    }

    private static String required(Map<String, Object> args, String key) throws ToolException {
        if (args.get(key) instanceof String s && !s.isBlank()) return s;
        throw new ToolException("Требуется непустая строка " + key);
    }

    public String name() { return fqn.substring(fqn.indexOf('.') + 1); }
    public String kind() { return fqn.substring(0, fqn.indexOf('.')); }
    public String newFqn() { return kind() + "." + newName; }
    public boolean rename() { return newName != null; }
}
