package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.operations.IProjectOperationApi;
import com._1c.g5.v8.dt.core.operations.ProjectPipelineJob;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.wiring.ServiceAccess;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.Locale;
import java.util.stream.Collectors;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.OperationCanceledException;
import org.w3c.dom.Element;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.tools.infobase.internal.BranchContext;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringWorkflow.Preview;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringWorkflow.ProjectIdentity;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;

/** Адаптер штатных сервисов EDT. Подготавливает рефакторинг после закрытия читающей BM-транзакции. */
final class EdtMdRefactoring implements MdRefactoringWorkflow.Backend {
    private static final Path CONFIG = Path.of("src/Configuration/Configuration.mdo");
    private final IBmModelManager models = service(IBmModelManager.class);
    private final IV8ProjectManager projects = service(IV8ProjectManager.class);
    private final IMdRefactoringService refactoring = service(IMdRefactoringService.class);
    private final IProjectOperationApi projectOperations = service(IProjectOperationApi.class);
    private final ModelReadiness readiness = new ModelReadiness(models, service(IDerivedDataManagerProvider.class));

    EdtMdRefactoring() throws ToolException {}

    private static <T> T service(Class<T> type) throws ToolException {
        T value;
        try { value = ServiceAccess.get(type); }
        catch (RuntimeException e) { throw new ToolException("Сервис EDT недоступен: " + type.getSimpleName(), e); }
        if (value == null) throw new ToolException("В EDT недоступен сервис " + type.getSimpleName());
        return value;
    }

    private record Target(MdObject object, UUID uuid, String source, Set<String> exports, boolean duplicate) {}
    private record Prepared(Preview preview, Collection<IRefactoring> operations) {}

    @Override public Preview preview(MdRefactoringRequest request) throws ToolException {
        IProject project = project(request);
        var scope = scope(project);
        requireReady(scope);
        return prepare(request, project, scope).preview();
    }

    private IProject project(MdRefactoringRequest request) throws ToolException {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(request.project());
        if (!project.isAccessible() || projects.getProject(project) == null) {
            throw new ToolException("Проект EDT недоступен: " + request.project());
        }
        return project;
    }

    private List<IProject> scope(IProject project) {
        List<IProject> scope = new ArrayList<>();
        scope.add(project);
        for (var dependent : projects.getProjects(IDependentProject.class)) {
            if (project.equals(dependent.getParentProject())) scope.add(dependent.getProject());
        }
        return List.copyOf(scope);
    }

    private void requireReady(List<IProject> scope) throws ToolException {
        for (IProject member : scope) {
            if (!readiness.isReady(member) && (!readiness.awaitSettled(member, 5000) || !readiness.isReady(member))) throw new ToolException("Модель или производные данные не готовы: " + member.getName());
        }
    }

    private Map<String, Path> locations(List<IProject> scope) throws ToolException {
        Map<String, Path> locations = new LinkedHashMap<>();
        for (var member : scope) {
            if (!member.isAccessible() || member.getLocation() == null) throw new ToolException("Проект недоступен: " + member.getName());
            locations.put(member.getName(), member.getLocation().toFile().toPath().toAbsolutePath().normalize());
        }
        return locations;
    }

    private Prepared prepare(MdRefactoringRequest request, IProject project, List<IProject> scope) throws ToolException {
        var gate = EditGate.forModel(models);
        if (request.rename()) gate.requireEditable(project, request.fqn());
        else gate.requireDeletable(project, request.fqn());
        IResourceLookup lookup = service(IResourceLookup.class);
        Target target = models.executeReadOnlyTask(project, (IBmSingleNamespaceTask<Target>) txn -> {
            if (!(txn.getTopObjectByFqn(request.fqn()) instanceof MdObject object)) return null;
            boolean duplicate = request.rename() && txn.getTopObjectsByFqnIgnoreCase(request.newFqn()).hasNext();
            var file = lookup.getPlatformResource(object);
            String source = file != null && project.equals(file.getProject()) ? file.getProjectRelativePath().toPortableString() : null;
            Set<String> exports = Set.of();
            if (!request.rename() && object instanceof com._1c.g5.v8.dt.metadata.mdclass.CommonModule module && module.isGlobal()) {
                var ast = module.getModule();
                exports = ast == null ? null : ast.allMethods().stream().filter(m -> m.isExport())
                        .map(m -> m.getName().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
            }
            return new Target(object, object.getUuid(), source, exports, duplicate);
        });
        if (target == null || target.uuid() == null) throw new ToolException("Не найден объект с UUID: " + request.fqn());
        if (target.duplicate()) throw new ToolException("Объект с новым именем уже существует: " + request.newFqn());
        String source = target.source();
        if (source == null) source = MdFqnResolver.portable(MdFqnResolver.parse(request.fqn()).mdoPath());
        Map<String, Path> locations = locations(scope);
        Path root = locations.get(request.project());
        Path file = root.resolve(source).normalize();
        if (!file.startsWith(root.resolve("src")) || !file.getFileName().toString().equals(request.name() + ".mdo")
                || !file.getParent().getFileName().toString().equals(request.name()) || !hasUuid(file, target.uuid())) {
            throw new ToolException("Файл объекта и UUID модели расходятся: " + request.fqn());
        }
        if (request.rename() && MdRefactoringFiles.nameOccupied(file.getParent().getParent(), request.newName())) {
            throw new ToolException("Каталог с новым именем уже существует: " + request.newName());
        }
        var operations = request.rename() ? refactoring.createMdObjectRenameRefactoring(target.object(), request.newName())
                : List.of(refactoring.createMdObjectDeleteRefactoring(List.of(target.object())));
        var impact = MdRefactoringRunner.run(operations, true);
        var text = scan(scope, locations, request.name(), target.exports() == null ? Set.of() : target.exports());
        var problems = new ArrayList<>(impact.problems());
        String ownDirectory = MdFqnResolver.portable(Path.of(source).getParent()) + "/";
        if (!request.rename() && "CommonModule".equals(request.kind())) {
            if (target.exports() == null) problems.add("EDT не вернула методы глобального модуля для проверки вызовов");
            if (java.util.stream.Stream.concat(text.qualifiedCalls().stream(), text.globalCalls().stream())
                    .anyMatch(m -> !m.project().equals(request.project()) || !m.path().startsWith(ownDirectory))) {
                problems.add("В другом исходнике BSL есть обращение по имени модуля или его глобального метода. Проверьте qualifiedCalls и globalCalls");
            }
            if (!text.scheduledJobs().isEmpty()) problems.add("Регламентное задание ссылается на метод модуля: " + text.scheduledJobs());
        }
        Map<String, ProjectIdentity> roots = new LinkedHashMap<>();
        for (IProject member : scope) {
            var branch = BranchContext.platform().current(member);
            if (branch.problem() != null) problems.add(branch.problem());
            roots.put(member.getName(), new ProjectIdentity(locations.get(member.getName()).toString(), branch.label()));
        }
        return new Prepared(new Preview(request, target.uuid(), Map.copyOf(roots), source, MdRefactoringFiles.snapshot(file.getParent()), target.exports() == null ? Set.of() : target.exports(),
                impact.items().stream().sorted().toList(), problems.stream().sorted().toList(), text), operations);
    }

    private static MdRefactoringTextAudit.Result scan(List<IProject> scope, Map<String, Path> paths, String name, Set<String> exports) throws ToolException {
        var limitations = new java.util.TreeSet<String>();
        for (var member : scope) {
            var src = member.getFolder("src");
            try {
                src.accept((org.eclipse.core.resources.IResourceProxyVisitor) proxy -> {
                    if (proxy.isLinked()) {
                        limitations.add(member.getName() + ": в src есть связанные ресурсы Eclipse");
                        return false;
                    }
                    return true;
                }, org.eclipse.core.resources.IResource.NONE);
            } catch (org.eclipse.core.runtime.CoreException e) {
                limitations.add(member.getName() + ": дерево ресурсов src недоступно");
            }
        }
        var dirty = new java.util.TreeSet<>(OpenEditors.dirtySources(scope));
        try { dirty.addAll(FileBuffersGateway.dirtySources(scope)); }
        catch (NoClassDefFoundError e) { /* На этой ветке нет файловых буферов Eclipse. */ }
        if (!dirty.isEmpty()) limitations.add("Несохранённые исходники: " + String.join(", ", dirty));
        var result = MdRefactoringTextAudit.scan(paths, name, exports);
        if (limitations.isEmpty()) return result;
        limitations.addAll(result.limitations());
        return new MdRefactoringTextAudit.Result(result.matches(), result.qualifiedCalls(), result.globalCalls(), result.scheduledJobs(), false,
                List.copyOf(limitations), result.fingerprint());
    }

    private static boolean hasUuid(Path file, UUID uuid) throws ToolException {
        return Files.isRegularFile(file) && uuid.toString().equalsIgnoreCase(XmlFiles.read(file).getDocumentElement().getAttribute("uuid"));
    }

    @Override public void apply(Preview expected, JobContext ctx) throws Exception {
        var request = expected.request();
        IProject project = project(request);
        var scope = scope(project);
        requireReady(scope);
        ToolException[] rejected = new ToolException[1];
        boolean[] performed = {false};
        projectOperations.performExclusiveOperation(() -> {
            try {
                var current = prepare(request, project, scope(project));
                if (!current.preview().equals(expected) || !current.preview().applicable()) {
                    throw new ToolException("Изменились объект, ссылки или затронутые проекты. Повторите dryRun=true");
                }
                if (ctx.monitor().isCanceled()) throw new OperationCanceledException();
                ctx.put("outcome", "unknown");
                MdRefactoringRunner.run(current.operations(), false);
                performed[0] = true;
            } catch (ToolException e) {
                rejected[0] = e;
            }
        }, ProjectPipelineJob.BUILD, ctx.monitor(), scope.toArray(IProject[]::new));
        if (rejected[0] != null) throw rejected[0];
        if (!performed[0]) throw new ToolException("EDT не подтвердила выполнение");
        for (var member : scope) {
            models.waitModelSynchronization(member);
            Path config = member.getLocation().toFile().toPath().resolve(CONFIG);
            if (!Files.isRegularFile(config)) continue;
            boolean affected = project.equals(member) || containsFqn(XmlFiles.read(config).getDocumentElement(), request.fqn());
            if (affected && !models.forceExport(projects.getProject(member).getDtProject(), "Configuration")) {
                throw new ToolException("Не подтверждён экспорт контейнера " + member.getName());
            }
        }
        verifyDiskAndModel(expected, project, ctx);
        for (var member : scope) {
            Path config = member.getLocation().toFile().toPath().resolve(CONFIG);
            if (!member.equals(project) && Files.isRegularFile(config) && containsFqn(XmlFiles.read(config).getDocumentElement(), request.fqn())) {
                throw new ToolException("Старая ссылка осталась в Configuration.mdo проекта " + member.getName());
            }
        }
        var remaining = scan(scope, locations(scope), request.name(), expected.globalMethods());
        ctx.put("remainingText", remaining);
        if (!remaining.complete()) throw new ToolException("Проверка исходников после рефакторинга неполна");
        if ("CommonModule".equals(request.kind()) && (!remaining.qualifiedCalls().isEmpty() || !remaining.globalCalls().isEmpty() || !remaining.scheduledJobs().isEmpty())) {
            throw new ToolException("Сохранились вызовы или привязки заданий к старому модулю. Подробности в remainingText");
        }
        var staleReferences = MdRefactoringFiles.staleReferences(remaining, locations(scope), request.fqn());
        if (!staleReferences.isEmpty()) {
            ctx.put("staleReferences", staleReferences);
            throw new ToolException("В сохранённых метаданных остались ссылки на " + request.fqn());
        }
        ctx.put("outcome", "verified");
        ctx.put("fqn", request.fqn());
        if (request.rename()) ctx.put("newFqn", request.newFqn());
    }

    private void verifyDiskAndModel(Preview expected, IProject project, JobContext ctx) throws Exception {
        var request = expected.request();
        Path root = project.getLocation().toFile().toPath();
        Path oldDirectory = root.resolve(expected.source()).getParent();
        Path config = root.resolve(CONFIG);
        boolean external = projects.getProject(project) instanceof IExternalObjectProject;
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(35).toNanos();
        do {
            if (ctx.monitor().isCanceled()) throw new OperationCanceledException();
            boolean disk = !Files.exists(oldDirectory);
            if (disk && request.rename()) {
                Path next = oldDirectory.resolveSibling(request.newName()).resolve(request.newName() + ".mdo");
                disk = hasUuid(next, expected.uuid()) && expected.targetFiles().files().stream().allMatch(path ->
                        Files.isRegularFile(next.getParent().resolve(path.equals(request.name() + ".mdo")
                                ? request.newName() + ".mdo" : path)));
            }
            if (disk && !external) {
                var container = XmlFiles.read(config).getDocumentElement();
                disk = !containsFqn(container, request.fqn()) && (!request.rename() || containsFqn(container, request.newFqn()));
            }
            if (disk && models.executeReadOnlyTask(project, (IBmSingleNamespaceTask<Boolean>) txn ->
                    txn.getTopObjectByFqn(request.fqn()) == null && (!request.rename()
                        || (txn.getTopObjectByFqn(request.newFqn()) instanceof MdObject next && expected.uuid().equals(next.getUuid()))))) return;
            Thread.sleep(250);
        } while (System.nanoTime() < deadline);
        throw new ToolException("Не удалось подтвердить результат в модели и на диске: " + request.fqn());
    }

    private static boolean containsFqn(Element root, String fqn) {
        for (var node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element el && fqn.equals(el.getTextContent().trim())) return true;
        }
        return false;
    }
}
