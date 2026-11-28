package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.SourceObjectLinkProvider;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.EObjectAtOffsetHelper;
import org.eclipse.xtext.resource.XtextResource;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.BslMethodReferences.Declaration;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

public final class BslCallHierarchy {
    private BslCallHierarchy() { }

    public static Map<String,Object> find(IFile file, String method, Set<IProject> projects, boolean incoming,
            int depth, int limit, IProgressMonitor monitor) throws Exception {
        var start = new Declaration(file, method);
        var graph = CallLevels.walk(start, incoming, depth, limit, (level, remaining) -> incoming
            ? incoming(level, projects, remaining, monitor) : outgoing(level, remaining, monitor));
        var rows = graph.depths().entrySet().stream().map(e -> Map.of("from", e.getKey().from().location(),
            "to", e.getKey().to().location(), "depth", e.getValue())).toList();
        return Map.of("root", start.location(), "edges", rows, "direction", incoming ? "incoming" : "outgoing",
            "depth", Math.min(depth,5), "expanded", graph.expanded(), "truncated", graph.truncated(),
            "complete", false, "countIsLowerBound", true, "reason",
            graph.partialReason() == null ? "dynamicCallsNotIndexed" : graph.partialReason());
    }

    private static CallLevels.Layer<Declaration> incoming(Set<Declaration> level, Set<IProject> projects,
            int remaining, IProgressMonitor monitor) throws Exception {
        var hits = BslMethodReferences.incoming(level, projects, 1000, monitor);
        var edges = new LinkedHashSet<CallLevels.Edge<Declaration>>();
        var workspace = ResourcesPlugin.getWorkspace().getRoot();
        for (var row : hits.rows()) {
            if ("extensionAnnotation".equals(row.get("source")) || !(row.get("caller") instanceof String caller)) continue;
            IFile file = workspace.getProject((String)row.get("project")).getFile((String)row.get("path"));
            var target = (Map<?,?>)row.get("target");
            var to = new Declaration(workspace.getProject((String)target.get("project")).getFile((String)target.get("path")),
                (String)target.get("name"));
            edges.add(new CallLevels.Edge<>(new Declaration(file, caller), to));
            if (edges.size() > remaining) break;
        }
        return new CallLevels.Layer<>(new ArrayList<>(edges), hits.total() > hits.rows().size() ? "limit" : hits.reason());
    }

    private static CallLevels.Layer<Declaration> outgoing(Set<Declaration> level, int remaining, IProgressMonitor monitor)
            throws Exception {
        var edges = new LinkedHashSet<CallLevels.Edge<Declaration>>();
        String partial = null;
        for (var entry : level) {
            var loaded = new BslModuleLoader().load(entry.file(), SourceText.read(entry.file(), new EditorBuffers()));
            if (loaded.isEmpty()) { partial = "astUnavailable"; continue; }
            try (var ast = loaded.get()) {
                var method = BslMethodReferences.method(ast, entry.name(), true);
                var helper = ast.injector().getInstance(EObjectAtOffsetHelper.class);
                for (var it = method.eAllContents(); it.hasNext();) {
                    if (BslMethodReferences.stopped(monitor)) return new CallLevels.Layer<>(new ArrayList<>(edges), "timeout");
                    if (!(it.next() instanceof Invocation call) || call.getMethodAccess() == null) continue;
                    var access = call.getMethodAccess();
                    var node = NodeModelUtils.findActualNodeFor(access);
                    if (node == null) continue;
                    EObject target = access instanceof StaticFeatureAccess
                        ? BslMethodReferences.method(ast, access.getName(), false) : null;
                    if (target == null) target = helper.resolveCrossReferencedElementAt((XtextResource)ast.resource(), node.getEndOffset() - 1);
                    target = BslSymbolLookup.resolvedTarget(ast, access, target);
                    if (target == null || target.eIsProxy()) continue;
                    var uri = target instanceof SourceObjectLinkProvider link ? link.getSourceUri()
                        : target instanceof Method ? EcoreUtil.getURI(target) : null;
                    if (uri == null || !uri.isPlatformResource() || !"bsl".equalsIgnoreCase(uri.fileExtension())) continue;
                    var other = BslMethodReferences.file(uri);
                    if (!other.isAccessible()) { partial = "astUnavailable"; continue; }
                    edges.add(new CallLevels.Edge<>(entry, new Declaration(other, access.getName())));
                    if (edges.size() > remaining) return new CallLevels.Layer<>(new ArrayList<>(edges), "limit");
                }
            }
        }
        return new CallLevels.Layer<>(new ArrayList<>(edges), partial);
    }
}
