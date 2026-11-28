package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.wiring.ServiceAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.eclipse.search.core.text.TextSearchEngine;
import org.eclipse.search.core.text.TextSearchRequestor;
import org.eclipse.search.core.text.TextSearchMatchAccess;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceProxyVisitor;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.resource.IResourceDescriptions;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.findrefs.IReferenceFinder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

/** На уровне графа один запрос к индексу для всех деклараций, включая заимствованные модули. */
public final class BslMethodReferences {
    record Declaration(IFile file, String name) {
        Map<String,Object> location() {
            return Map.of("project", file.getProject().getName(), "path", file.getProjectRelativePath().toPortableString(), "name", name);
        }
    }
    record Hit(Declaration target, URI site) { }
    record Occurrences(List<Map<String,Object>> rows, int total, boolean widened, String reason) { }

    private BslMethodReferences() { }

    public static Map<String,Object> find(IFile file, String name, Set<IProject> projects, int limit, IProgressMonitor monitor)
            throws Exception {
        var found = incoming(Set.of(new Declaration(file, name)), projects, limit, monitor);
        return Map.of("references", found.rows(), "total", found.total(), "complete", false, "countIsLowerBound", true,
            "reason", found.reason(), "truncated", found.total() > found.rows().size(), "scopeWidened", found.widened(),
            "projects", projects.stream().map(IProject::getName).sorted().toList());
    }

    static Occurrences incoming(Set<Declaration> frontier, Set<IProject> projects, int limit, IProgressMonitor monitor)
            throws Exception {
        var targets = new LinkedHashMap<URI,Declaration>();
        var found = new LinkedHashMap<Hit,String>();
        boolean incomplete = false;
        for (var entry : frontier) {
            var files = new ArrayList<IFile>();
            files.add(entry.file());
            files.addAll(AdoptedModules.copies(entry.file(), projects, monitor));
            for (var file : files) {
                var loaded = new BslModuleLoader().load(file, SourceText.read(file, new EditorBuffers()));
                if (loaded.isEmpty()) { incomplete = true; continue; }
                try (var ast = loaded.get()) {
                    if (!file.equals(entry.file())) {
                        for (var candidate : ast.module().allMethods()) for (var pragma : candidate.getPragmas()) {
                            var node = org.eclipse.xtext.nodemodel.util.NodeModelUtils.findActualNodeFor(pragma);
                            if (node != null && entry.name().equalsIgnoreCase(AdoptedModules.interceptedName(node.getText())))
                                found.put(new Hit(entry, EcoreUtil.getURI(pragma)), "extensionAnnotation");
                        }
                    }
                    var method = method(ast, entry.name(), file.equals(entry.file()));
                    if (method == null) continue;
                    targets.put(EcoreUtil.getURI(method), entry);
                    for (var it = ast.module().eAllContents(); it.hasNext() && !stopped(monitor);) {
                        if (it.next() instanceof Invocation call && call.getMethodAccess() instanceof StaticFeatureAccess access
                                && entry.name().equalsIgnoreCase(access.getName()))
                            found.put(new Hit(entry, EcoreUtil.getURI(access)), "localAst");
                    }
                }
            }
        }
        if (targets.isEmpty()) return new Occurrences(List.of(), 0, false, "astUnavailable");
        var provider = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(targets.keySet().iterator().next().trimFragment());
        var manager = ServiceAccess.get(IBmModelManager.class);
        var finder = provider == null ? null : provider.get(IReferenceFinder.class);
        boolean widened = false;
        if (manager != null && finder != null && !stopped(monitor)) {
            var scope = candidateModules(projects, frontier, monitor);
            widened = manager.executeReadOnlyTask(txn -> {
                Set<URI> sources = scope.sources();
                if (stopped(monitor)) return scope.widened();
                if (scope.widened()) {
                    sources = new LinkedHashSet<>();
                    for (var desc : provider.get(IResourceDescriptions.class).getAllResourceDescriptions()) sources.add(desc.getURI());
                }
                finder.findReferences(targets.keySet(), sources, null, ref -> {
                    var uri = ref.getSourceEObjectUri();
                    var target = targets.get(ref.getTargetEObjectUri());
                    if (target == null && frontier.size() == 1) target = frontier.iterator().next();
                    if (target == null || uri == null || !uri.isPlatformResource() || uri.segmentCount() < 3) return;
                    var file = file(uri);
                    if (projects.contains(file.getProject()) && "bsl".equalsIgnoreCase(file.getFileExtension()))
                        found.putIfAbsent(new Hit(target, uri), "index");
                }, monitor);
                return scope.widened();
            });
        } else incomplete = true;
        var groups = new TreeMap<URI,List<Hit>>(Comparator.comparing(URI::toString));
        for (var hit : found.keySet()) groups.computeIfAbsent(hit.site().trimFragment(), ignored -> new ArrayList<>()).add(hit);
        var rows = new ArrayList<Map<String,Object>>();
        for (var group : groups.entrySet()) {
            if (rows.size() >= limit || stopped(monitor)) break;
            var file = file(group.getKey());
            if (!file.isAccessible()) { incomplete = true; continue; }
            var loaded = new BslModuleLoader().load(file, SourceText.read(file, new EditorBuffers()));
            if (loaded.isEmpty()) { incomplete = true; continue; }
            try (var ast = loaded.get()) {
                group.getValue().sort(Comparator.comparing(hit -> hit.site().toString()));
                for (var hit : group.getValue()) {
                    if (rows.size() >= limit) break;
                    var source = ast.resource().getEObject(hit.site().fragment());
                    if (source == null) { incomplete = true; continue; }
                    var row = BslSymbolLookup.location(source);
                    row.put("target", hit.target().location());
                    row.put("source", found.get(hit));
                    var caller = EcoreUtil2.getContainerOfType(source, Method.class);
                    if (caller != null) row.put("caller", caller.getName());
                    rows.add(row);
                }
            }
        }
        return new Occurrences(rows, found.size(), widened, stopped(monitor) ? "timeout"
            : incomplete ? "indexOrAstUnavailable" : "dynamicCallsNotIndexed");
    }

    private static BslReferenceScope candidateModules(Set<IProject> projects, Set<Declaration> methods, IProgressMonitor monitor)
            throws Exception {
        var files = new ArrayList<IFile>();
        var names = new LinkedHashSet<String>();
        for (var project : projects) {
            names.add(project.getName());
            var root = project.getLocation().toFile().toPath().toRealPath();
            project.accept((IResourceProxyVisitor) item -> {
                if (stopped(monitor)) return false;
                if (item.getType() == IResource.PROJECT) return true;
                if (item.getName().startsWith(".") || item.isDerived()) return false;
                if (item.getType() != IResource.FILE) return true;
                if (!item.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".bsl")) return false;
                var file = (IFile)item.requestResource();
                try {
                    if (file.getLocation() != null && file.getLocation().toFile().toPath().toRealPath().startsWith(root)) files.add(file);
                } catch (java.io.IOException unavailable) {
                    // Отсутствующий файл также нельзя раскрыть из ссылки индекса.
                }
                return false;
            }, IResource.NONE);
        }
        var pattern = Pattern.compile(methods.stream().map(d -> Pattern.quote(d.name())).distinct()
            .collect(Collectors.joining("|")), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        Set<URI> candidates = java.util.concurrent.ConcurrentHashMap.newKeySet();
        var status = TextSearchEngine.createDefault().search(files.toArray(IFile[]::new), new TextSearchRequestor() {
            @Override public boolean canRunInParallel() { return true; }
            @Override public boolean acceptPatternMatch(TextSearchMatchAccess match) {
                candidates.add(URI.createPlatformResourceURI(match.getFile().getFullPath().toPortableString(), true));
                return false;
            }
        }, pattern, monitor);
        return status.isOK() ? BslReferenceScope.select(candidates, names) : new BslReferenceScope(Set.of(), true);
    }

    static boolean stopped(IProgressMonitor monitor) { return monitor.isCanceled() || Thread.currentThread().isInterrupted(); }

    static IFile file(URI uri) {
        return ResourcesPlugin.getWorkspace().getRoot().getFile(new Path(uri.toPlatformString(true)));
    }

    static Method method(BslModuleLoader.Loaded ast, String name, boolean required) throws ToolException {
        var methods = ast.module().allMethods().stream().filter(m -> name.equalsIgnoreCase(m.getName())).toList();
        if (methods.isEmpty() && !required) return null;
        if (methods.size() != 1) throw new ToolException("В модуле найдено методов с именем " + name + ": " + methods.size());
        return methods.get(0);
    }
}
