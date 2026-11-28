package ru.fedukhin.edt.mcp.tools.md.internal;

import java.nio.file.Path;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Имена метаданных EDT и пути внутри проекта. Внешние объекты не входят в Configuration. */
public final class MdFqnResolver {
    public static final Map<String, String> EXTERNAL_FOLDERS = Map.of(
        "ExternalDataProcessor", "ExternalDataProcessors", "ExternalReport", "ExternalReports");
    // Формы этих регистров доступны, создание через MdObjectRegistry не поддерживается.
    public static final Map<String, String> REGISTER_FOLDERS = Map.of(
        "AccountingRegister", "AccountingRegisters", "CalculationRegister", "CalculationRegisters");

    private MdFqnResolver() {}

    public record Resolved(String kind, String name, String formName, String folder, Path mdoPath,
            Path formPath, Path formModulePath, Path dcsPath, boolean external) {
        public Path templateDirectory(String templateName) throws ToolException {
            return mdoPath.getParent().resolve("Templates").resolve(segment(templateName));
        }
    }

    public static Resolved parse(String fqn) throws ToolException {
        String[] parts = fqn == null ? new String[0] : fqn.split("\\.", -1);
        if (parts.length != 2 && (parts.length != 4 || !"Form".equals(parts[2]) || "CommonForm".equals(parts[0]))) {
            throw new ToolException("Ожидается FQN Kind.Name, CommonForm.Name или Kind.Name.Form.Name");
        }
        String kind = parts[0];
        boolean external = EXTERNAL_FOLDERS.containsKey(kind);
        String folder = external ? EXTERNAL_FOLDERS.get(kind) : MdObjectRegistry.folderName(kind);
        if (folder == null) folder = REGISTER_FOLDERS.get(kind);
        if (folder == null) throw new ToolException("unknown kind '" + kind + "'");
        String name = segment(parts[1]);
        Path owner = Path.of("src", folder, name);
        String formName = null;
        Path formDir = null;
        if (parts.length == 4) {
            formName = segment(parts[3]);
            formDir = owner.resolve("Forms").resolve(formName);
        } else if ("CommonForm".equals(kind)) {
            formName = name;
            formDir = owner;
        }
        return new Resolved(kind, name, formName, folder, owner.resolve(name + ".mdo"),
            formDir == null ? null : formDir.resolve("Form.form"), formDir == null ? null : formDir.resolve("Module.bsl"),
            null, external);
    }

    public static Resolved report(String fqn, String templateName) throws ToolException {
        Resolved owner = parse(fqn);
        if (owner.formName() != null || (!"Report".equals(owner.kind()) && !"ExternalReport".equals(owner.kind()))) {
            throw new ToolException("reportFqn must be 'Report.<Name>' or 'ExternalReport.<Name>'");
        }
        Path dcs = owner.templateDirectory(templateName).resolve("Template.dcs");
        return new Resolved(owner.kind(), owner.name(), null, owner.folder(), owner.mdoPath(), null, null, dcs, owner.external());
    }

    /** Переносимый путь Eclipse IProject.getFile(String) и публичного ответа MCP. */
    public static String portable(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static String segment(String name) throws ToolException {
        MdNames.requireValid(name);
        return name;
    }
}
