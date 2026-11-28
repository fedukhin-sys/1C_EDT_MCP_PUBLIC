package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.PostWriteMarkers;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;
import ru.fedukhin.edt.mcp.tools.md.internal.CommandOptions;
import ru.fedukhin.edt.mcp.tools.md.internal.CommonModuleOptions;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectFactory;
import ru.fedukhin.edt.mcp.tools.md.internal.MdNames;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectKind;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.ModuleFileBootstrap;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRights;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;

/**
 * {@code create_md_object} — создаёт новый top-level MdObject в проекте.
 *
 * <p>Args: {@code { project, kind, name, synonym?, comment?, rights? }}; {@code rights} только для kind=Role.
 * <p>Result: {@code { fqn, kind, name, modulePath?, rightsFile?, rightsApplied? }}.
 *
 * <p>Роль создаётся вместе с файлом прав {@code Rights.rights} (T79, A14): без него падает загрузка
 * конфигурации. Набор прав разрешается целиком до первой записи, в ответе число применённого по файлу на диске.
 */
public final class CreateMdObjectTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final MdObjectFactory         factory;
    private final MdObjectRegistry        registry;
    private final ModuleFileBootstrap     moduleBootstrap;
    private final IBmModelManager         bmModelManager;
    private final MdoFileEditor           mdoEditor;

    @Inject
    public CreateMdObjectTool(MdObjectFactory factory, MdObjectRegistry registry,
                              ModuleFileBootstrap moduleBootstrap,
                              IBmModelManager bmModelManager,
                              MdoFileEditor mdoEditor) {
        this(() -> ResourcesPlugin.getWorkspace().getRoot(),
                factory, registry, moduleBootstrap, bmModelManager, mdoEditor);
    }

    /** Test seam. */
    public CreateMdObjectTool(Supplier<IWorkspaceRoot> rootSupplier,
                              MdObjectFactory factory, MdObjectRegistry registry,
                              ModuleFileBootstrap moduleBootstrap,
                              IBmModelManager bmModelManager,
                              MdoFileEditor mdoEditor) {
        this.rootSupplier    = rootSupplier;
        this.factory         = factory;
        this.registry        = registry;
        this.moduleBootstrap = moduleBootstrap;
        this.bmModelManager  = bmModelManager;
        this.mdoEditor       = mdoEditor;
    }

    /** Test seam (no bmModelManager / mdoEditor — sync/post-fix are no-ops). */
    public CreateMdObjectTool(Supplier<IWorkspaceRoot> rootSupplier,
                              MdObjectFactory factory, MdObjectRegistry registry,
                              ModuleFileBootstrap moduleBootstrap) {
        this(rootSupplier, factory, registry, moduleBootstrap, null, null);
    }

    @Override public String name()        { return "create_md_object"; }
    @Override public String description() {
        return "Create metadata with EDT defaults. Role supports grants and RLS.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> strType = Map.of("type", "string");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("waitMarkers", PostWriteMarkers.option());
        props.put("project", ToolProperty.described(strType, "EDT workspace project name"));
        props.put("kind",    ToolProperty.described(strType, "Metadata object kind"));
        props.put("name",    ToolProperty.described(strType, "Name of the metadata item"));
        props.put("synonym", ToolProperty.described(strType, "Localized display name"));
        props.put("comment", ToolProperty.described(strType, "Metadata comment"));
        props.put("uuid", Map.of("type", "string", "format", "uuid",
                "description", "Object only, excludes producedTypes."));
        props.put("context", ToolProperty.described(CommonModuleOptions.contextSchema(), "Execution contexts for a common module"));
        props.put("returnValuesReuse", ToolProperty.described(Map.of("type", "string", "enum", List.of("DontUse", "DuringRequest", "DuringSession")),
            "Common module return-value reuse mode"));
        props.put("group", ToolProperty.described(strType, "Metadata group for this object"));
        props.put("parameterType", ToolProperty.described(strType, "1C type of the metadata parameter"));
        props.put("parameterUseMode", ToolProperty.described(Map.of("type", "string", "enum", List.of("Single", "Multiple")),
            "Functional option parameter use mode"));
        props.put("rights", rightsSchema());
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("project", "kind", "name"));
        schema.put("additionalProperties", false);
        return schema;
    }

    /** Схема {@code rights}: список {@code {object, rights[], conditions{}}}. */
    private static Map<String, Object> rightsSchema() {
        Map<String, Object> strType = Map.of("type", "string");
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "object");
        Map<String, Object> itemProps = new LinkedHashMap<>();
        itemProps.put("object", Map.of("type", "string", "description", "Kind.Name"));
        itemProps.put("rights", Map.of("type", "array", "items", strType));
        itemProps.put("conditions", Map.of("type", "object", "description", "right -> RLS"));
        item.put("properties", itemProps);
        item.put("required", List.of("object", "rights"));
        item.put("additionalProperties", false);
        Map<String, Object> rights = new LinkedHashMap<>();
        rights.put("type", "array");
        rights.put("items", item);
        rights.put("description", "Role grants.");
        return rights;
    }

    @Override
    public Object call(Map<String, Object> args) throws ToolException {
        String projectName = requireString(args, "project");
        String kind        = requireString(args, "kind");
        String name        = requireString(args, "name");
        CommonModuleOptions moduleOptions = args.containsKey("context") || args.containsKey("returnValuesReuse")
                ? CommonModuleOptions.parse(kind, args) : CommonModuleOptions.EMPTY;
        var commandOptions = CommandOptions.parse(kind,
                args.containsKey("group") ? requireString(args, "group") : null,
                args.containsKey("parameterType") ? requireString(args, "parameterType") : null,
                args.containsKey("parameterUseMode") ? requireString(args, "parameterUseMode") : null);
        java.util.UUID uuid = args.containsKey("uuid") ? parseUuid(requireString(args, "uuid")) : null;
        String synonym     = args.get("synonym") instanceof String s ? s : null;
        String comment     = args.get("comment") instanceof String s ? s : null;

        IProject project = rootSupplier.get().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new ToolException("project '" + projectName + "' not found or not open");
        }

        // Реестр знает и те kind'ы, что доступны только для чтения и заимствования: EMF-фабрика
        // создаст любой, но объект выйдет битым без сопутствующих артефактов (CommonForm без
        // Form.form, CommonPicture без картинки). Отбиваем до мутации BM — иначе в конфигурацию
        // попадёт мусор.
        MdObjectKind requested = registry.get(kind);
        if (requested != null && !requested.creatable()) {
            throw new ToolException("kind '" + kind + "' cannot be created from scratch; "
                + "it is supported for reading and for borrow_md_object only");
        }

        // Роль: весь набор прав и место для файла разрешаются ДО первой записи. Запись по частям оставила бы
        // право выданным без RLS, а чужой Rights.rights с тем же путём затёрся бы молча.
        boolean role = "Role".equals(kind);
        List<RoleRights.Grant> grants = List.of();
        if (args.get("rights") != null) {
            if (!role) {
                throw new ToolException("'rights' допустим только для kind=Role, а запрошен " + kind);
            }
            grants = RoleRights.parse(args.get("rights"), fqn -> objectInProject(project, fqn));
        }
        if ("CommonCommand".equals(kind)) {
            MdNames.requireValid(name);
            String path = "src/" + requested.folderName() + "/" + name + "/" + requested.moduleFileName();
            IFile module = project.getFile(path);
            BmSyncWaiter.refresh(module);
            if (module.exists()) throw new ToolException("Модуль команды уже существует: " + path);
        }
        String rightsRel = null;
        if (role) {
            rightsRel = RoleRights.relativePath(requested.folderName(), name);
            IFile existing = project.getFile(rightsRel);
            if (existing != null && existing.exists()) {
                throw new ToolException("файл '" + rightsRel + "' уже существует (остаток от удалённой роли или "
                    + "чужая правка): не затирается. Удалите его или выберите другое имя. Роль не создана");
            }
        }

        String fqn = commandOptions == null ? factory.create(project, kind, name, synonym, comment, uuid, moduleOptions)
                : factory.create(project, kind, name, synonym, comment, uuid, moduleOptions, commandOptions);

        // Bug #3 (race-condition create→add_attribute): MdObjectFactory мутирует BM
        // через глобальный контекст, который сериализует .mdo асинхронно (Global Editing
        // Context.execute() возвращает до того, как .mdo появился на диске). Без явного
        // ожидания следующий немедленный add_attribute получал mdoFile.exists()=false.
        // Ожидание модели уже сделал BmPersistentExecutor внутри factory.create (с предупреждением): второй раз не ждём.

        MdObjectKind kindMeta = registry.get(kind);
        String mdoRel = null;
        boolean mdoOnDisk = true;
        if (kindMeta != null && kindMeta.folderName() != null) {
            mdoRel = "src/" + kindMeta.folderName() + "/" + name + "/" + name + ".mdo";
            // awaitStableFile, а не просто awaitFile: сериализатор EDT создаёт файл до того,
            // как допишет его, и следующий инструмент мог прочитать половину XML.
            mdoOnDisk = BmSyncWaiter.awaitStableFile(project, mdoRel, BmSyncWaiter.DEFAULT_MAX_MILLIS);
        }

        // Post-write cosmetic fixes: EDT XML-serializer пропускает default'ы enum'ов,
        // и в результате некоторые тэги в .mdo отсутствуют, хотя BM-модель их выставила.
        // Для InfReg дописываем <writeMode>Independent</writeMode>.
        if ("InformationRegister".equals(kind) && mdoEditor != null && mdoRel != null) {
            IFile mdoFile = project.getFile(mdoRel);
            if (mdoFile != null && mdoFile.exists()) {
                try { mdoEditor.ensureInfRegWriteMode(mdoFile); }
                catch (ToolException ignored) { /* best-effort, deploy не страдает */ }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fqn",  fqn);
        result.put("kind", kind);
        result.put("name", name);

        if (role) {
            applyRights(project, rightsRel, grants, result);
        }

        if (kindMeta != null && kindMeta.hasModule()) {
            String modulePath = moduleBootstrap.ensureModuleBsl(project, kindMeta, fqn);
            result.put("modulePath", modulePath);
        }

        // Паттерн BUG-18: молчаливый «успех» после неудавшегося ожидания посылает агента
        // делать следующий вызов по пути, которого ещё нет.
        if (!mdoOnDisk) {
            result.put("warning", "object was created in the BM model, but '" + mdoRel
                + "' had not appeared on disk within " + BmSyncWaiter.DEFAULT_MAX_MILLIS
                + " ms — EDT serialises .mdo asynchronously. A follow-up tool call may report "
                + "the file as missing; retry it, or re-read the object with get_md_object.");
        }

        if (uuid != null) {
            result.put("uuid", uuid.toString());
            result.merge("warning", "Задан UUID объекта. Идентификаторы producedTypes генерируются отдельно.",
                    (first, next) -> first + " | " + next);
        }
        if (Boolean.TRUE.equals(args.get("waitMarkers"))) PostWriteMarkers.collect(mdoRel == null || !mdoOnDisk ? null : project.getFile(mdoRel), result);
        return result;
    }

    private static java.util.UUID parseUuid(String value) throws ToolException {
        try {
            java.util.UUID uuid = java.util.UUID.fromString(value);
            if (uuid.toString().equalsIgnoreCase(value)) return uuid;
        } catch (IllegalArgumentException ignored) {
            // Короткие группы UUID.fromString тоже принимает. В MCP допустима только полная запись.
        }
        throw new ToolException("uuid: ожидается UUID в формате 8-4-4-4-12");
    }

    /** Объект {@code Вид.Имя} лежит в проекте как {@code src/<Папка>/<Имя>/<Имя>.mdo}. */
    private boolean objectInProject(IProject project, String fqn) {
        int dot = fqn.indexOf('.');
        MdObjectKind kind = registry.get(fqn.substring(0, dot));
        if (kind == null || kind.folderName() == null) {
            return false;
        }
        String name = fqn.substring(dot + 1);
        IFile mdo = project.getFile("src/" + kind.folderName() + "/" + name + "/" + name + ".mdo");
        return mdo != null && mdo.exists();
    }

    /**
     * Пишет Rights.rights и сверяет записанное с диском. Роль в модели уже создана: сбой записи не откатывает её,
     * а остаётся предупреждением с указанием, чего не хватает (без файла загрузка конфигурации падает).
     */
    private void applyRights(IProject project, String rightsRel, List<RoleRights.Grant> grants,
                             Map<String, Object> result) {
        if (mdoEditor == null) {
            ToolWarnings.add("файл прав '" + rightsRel + "' не создан: нет редактора файлов. Создайте его вручную, "
                + "иначе, по заявлению аналогов, загрузка конфигурации с этой ролью может упасть");
            return;
        }
        try {
            RoleRights.Counts onDisk = mdoEditor.createRoleRights(project.getFile(rightsRel), grants);
            result.put("rightsFile", rightsRel);
            result.put("rightsApplied", onDisk.toMap());
            if (!onDisk.equals(RoleRights.expected(grants))) {
                ToolWarnings.add("в '" + rightsRel + "' на диске " + onDisk + ", а запрошено "
                    + RoleRights.expected(grants) + ": перечитайте файл прав");
            }
            if (!grants.isEmpty()) {
                // setForAttributesByDefault=false: права на реквизиты не выдаются по умолчанию вместе с правом на объект.
                Map<String, Object> flags = new LinkedHashMap<>();
                flags.put("setForNewObjects", false);
                flags.put("setForAttributesByDefault", false);
                flags.put("independentRightsOfChildObjects", false);
                result.put("rightsFlags", flags);
                ToolWarnings.add("права записаны в '" + rightsRel + "', но EDT их не проверяла (имена прав сверены "
                    + "по таблице плагина): проверьте check_list_markers и деплой. Флаги setForNewObjects, "
                    + "setForAttributesByDefault и independentRightsOfChildObjects записаны как false");
            }
        } catch (ToolException e) {
            ToolWarnings.add("роль создана, но файл прав '" + rightsRel + "' не записан или не подтверждён ("
                + e.getMessage() + "). Без него, по заявлению аналогов, может падать загрузка конфигурации (на 8.3.27 не воспроизвелось): создайте "
                + "файл и проверьте роль");
        }
    }

    private static String requireString(Map<String, Object> args, String key) throws ToolException {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new ToolException("'" + key + "' must be a non-empty string");
        }
        return (String) v;
    }
}
