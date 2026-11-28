package ru.fedukhin.edt.mcp.tools.md;

import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdNames;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.ParsedType;
import ru.fedukhin.edt.mcp.tools.md.internal.TypeStringParser;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;

/**
 * {@code add_attribute} — добавляет attribute/dimension/resource к MdObject.
 *
 * <p>Args: {@code { project, fqn, name, type (string|string[]), role?, synonym?, comment? }}.
 * <p>Result: {@code { fqn, attributeName, role, type }}.
 *
 * <p>Все supported kinds (Catalog/Document/Register-kinds) роутятся через
 * {@link MdoFileEditor} (DOM-edit). Старая BM-route (через AttributeFactory) удалена в v1.10.2,
 * т.к. для REF-типов Dimension она писала пустой {@code <type/>} (Bug #2).
 */
public final class AddAttributeTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    /** Register-kinds — для них роль обязательна и определяет XML-tag. */
    private static final Set<String> REGISTER_KINDS =
            Set.of("AccumulationRegister", "InformationRegister");

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final MdObjectRegistry        registry;
    private final TypeStringParser        parser;
    private final MdoFileEditor           mdoEditor;

    @Inject
    public AddAttributeTool(MdObjectRegistry registry, TypeStringParser parser, MdoFileEditor mdoEditor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(), registry, parser, mdoEditor);
    }

    /** Test seam. */
    public AddAttributeTool(Supplier<IWorkspaceRoot> rootSupplier,
                            MdObjectRegistry registry, TypeStringParser parser, MdoFileEditor mdoEditor) {
        this.rootSupplier = rootSupplier;
        this.registry     = registry;
        this.parser       = parser;
        this.mdoEditor    = mdoEditor;
    }

    @Override public String name()        { return "add_attribute"; }

    @Override
    public String unknownArgumentHint(String argumentName) {
        return ("synonym".equals(argumentName) || "comment".equals(argumentName))
            ? "add_attribute не записывает synonym/comment: после создания задайте их через set_md_property"
            : null;
    }
    @Override public String description() {
        return "Add an attribute, dimension or resource. Set captions with set_md_property.";
    }

    /**
     * {@code synonym}/{@code comment} здесь НЕ объявлены намеренно: они были в схеме, но
     * {@link #call} их никогда не читал — клиент передавал значения и молча их терял.
     * Рабочий путь — {@code set_md_property} (умеет synonym/comment на
     * Attribute/Dimension/Resource через BM). Если аргументы всё же пришли, ArgumentGuard отказывает
     * на неизвестное имя ещё до вызова, а {@link #unknownArgumentHint} называет рабочий путь.
     */
    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> strType = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project", ToolProperty.described(strType, "EDT workspace project name"));
        props.put("fqn",     ToolProperty.described(strType, "Fully qualified metadata name"));
        props.put("name",    ToolProperty.described(strType, "Name of the metadata item"));
        props.put("type",    ToolProperty.described(Map.of(), "1C type expression"));
        props.put("role",    ToolProperty.described(strType, "Attribute role, such as a dimension or resource"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "fqn", "name", "type"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String fqn         = requireString(args, "fqn");
        String name        = requireString(args, "name");
        Object typeArg     = args.get("type");
        String role        = args.get("role") instanceof String s ? s : null;

        int dot = fqn.indexOf('.');
        if (dot <= 0) {
            throw new ToolException("fqn '" + fqn + "' must be in form Kind.Name");
        }
        String kind = fqn.substring(0, dot);

        var kindMeta = registry.get(kind);
        if (kindMeta == null || !kindMeta.supportsAttributes()) {
            throw new ToolException("kind '" + kind + "' does not support attributes");
        }

        // Папка — из реестра (единая точка правды), а не из локальной копии карты:
        // расхождение таких копий и было корнем находки Task 6.
        String folder = kindMeta.folderName();
        if (folder == null) {
            throw new ToolException("kind '" + kind + "' is registered but has no DOM-folder mapping");
        }

        // Parse type for validation + fallback re-stringify
        List<ParsedType> parsed;
        if (typeArg instanceof String s) {
            parsed = List.of(parser.parseOne(s));
        } else if (typeArg instanceof List<?> list) {
            String[] arr = list.stream()
                    .filter(x -> x instanceof String)
                    .map(x -> (String) x)
                    .toArray(String[]::new);
            parsed = parser.parseMany(arr);
        } else {
            throw new ToolException("'type' must be a string or array of strings");
        }

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        String ownerName = fqn.substring(dot + 1);
        String mdoRel = "src/" + folder + "/" + ownerName + "/" + ownerName + ".mdo";
        IFile mdoFile = waitForMdo(project, mdoRel, /* maxMillis */ 3000);
        if (!mdoFile.exists()) {
            throw new ToolException("parent MdObject '.mdo' not found at " + mdoRel);
        }

        List<String> typeExprList = collectTypeExpressions(typeArg, parsed);
        // Составной тип с неограниченной строкой отказ до записи; ссылка на объект, которого нет в проекте, предупреждение.
        TypeStringParser.requireBoundedStringInComposite(typeExprList);
        MdNames.warnUnresolvedRefs(project, registry, typeExprList);
        String effectiveRole;
        if (REGISTER_KINDS.contains(kind)) {
            if (role == null) {
                throw new ToolException(
                        "register kinds require 'role' parameter: \"Attribute\" | \"Dimension\" | \"Resource\"");
            }
            if (!(role.equals("Attribute") || role.equals("Dimension") || role.equals("Resource"))) {
                throw new ToolException("unknown role '" + role + "' for kind " + kind);
            }
            mdoEditor.addRegisterAttribute(mdoFile,
                    new MdoFileEditor.RegisterAttrSpec(role, name, typeExprList));
            effectiveRole = role;
        } else {
            if (role != null && !"Attribute".equals(role)) {
                throw new ToolException("kind '" + kind + "' supports only role=Attribute");
            }
            mdoEditor.addMdObjectAttribute(mdoFile,
                    new MdoFileEditor.MdAttributeSpec(name, typeExprList));
            effectiveRole = "Attribute";
        }
        mdoEditor.warnIfNotInModel(project, fqn, switch (effectiveRole) {
            case "Dimension" -> "getDimensions";
            case "Resource" -> "getResources";
            default -> "getAttributes";
        }, name);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fqn",           fqn);
        result.put("attributeName", name);
        result.put("role",          effectiveRole);
        result.put("type",          typeArg);
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(mdoFile, result);
        return result;
    }

    /**
     * Polling helper для Bug #3 race-condition: после create_md_object .mdo появляется
     * на диске асинхронно (BmPersistentExecutor + GlobalEditingContext). Делаем retry
     * с backoff до {@code maxMillis}, между попытками — refreshLocal на project.
     */
    private static IFile waitForMdo(IProject project, String relPath, long maxMillis) {
        long deadline = System.currentTimeMillis() + maxMillis;
        long sleep = 50L;
        IFile file;
        while (true) {
            BmSyncWaiter.refresh(project);
            file = project.getFile(relPath);
            if (file != null && file.exists()) return file;
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) return file; // return whatever for the .exists() check
            long actual = Math.min(sleep, remaining);
            try { Thread.sleep(actual); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return file;
            }
            sleep = Math.min(sleep * 2, 1600L);
        }
    }

    private static List<String> collectTypeExpressions(Object typeArg, List<ParsedType> parsed) {
        if (typeArg instanceof String s) {
            return List.of(s);
        }
        if (typeArg instanceof List<?> list) {
            List<String> out = new java.util.ArrayList<>();
            for (Object o : list) {
                if (o instanceof String s) out.add(s);
            }
            if (!out.isEmpty()) return out;
        }
        if (parsed != null && !parsed.isEmpty()) {
            List<String> out = new java.util.ArrayList<>(parsed.size());
            for (ParsedType t : parsed) out.add(stringifyParsed(t));
            return out;
        }
        return List.of("String");
    }

    private static String stringifyParsed(ParsedType t) {
        String base;
        switch (t.kind()) {
            case STRING:  base = "String";  break;
            case NUMBER:  base = "Number";  break;
            case DATE:          return "Date";
            case BOOLEAN:       return "Boolean";
            case ANY_REF:       return "AnyRef";
            case UUID:          return "UUID";
            case VALUE_STORAGE: return "ValueStorage";
            case REF:           return t.refKind() + "Ref." + t.refName();
            default:            return t.kind().toString();
        }
        if (t.length() != null && t.precision() != null) return base + "(" + t.length() + "," + t.precision() + ")";
        if (t.length() != null)                           return base + "(" + t.length() + ")";
        return base;
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
