package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.bsl.common.IBslPreferences;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.SourceObjectLinkProvider;
import com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.resource.TypesComputer;
import com._1c.g5.v8.dt.bsl.typesystem.BslTypeSystemProvider;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.EObjectAtOffsetHelper;
import org.eclipse.xtext.resource.XtextResource;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

/** Объекты Xtext читаются до освобождения ресурса. Клиенту возвращаются только значения и координаты. */
public final class BslSymbolLookup {
    private BslSymbolLookup() { }

    public static Map<String, Object> at(IFile file, int line, int column, boolean includeTypes) throws ToolException {
        String text = SourceText.read(file, new EditorBuffers());
        int offset = BslPosition.offset(text, line, column);
        var loaded = new BslModuleLoader().load(file, text);
        if (loaded.isEmpty()) return NavigationGate.partial("astUnavailable");
        try (var ast = loaded.get()) {
            var resource = (XtextResource) ast.resource();
            var result = new LinkedHashMap<String, Object>();
            result.put("complete", true);
            result.put("countIsLowerBound", false);
            result.put(includeTypes ? "symbol" : "definition", null);
            if (offset == text.length()) return result;
            var node = NodeModelUtils.findLeafNodeAtOffset(resource.getParseResult().getRootNode(), offset);
            if (node == null || node.isHidden()) return result;
            var helper = ast.injector().getInstance(EObjectAtOffsetHelper.class);
            var expression = helper.resolveContainedElementAt(resource, offset);
            var target = helper.resolveCrossReferencedElementAt(resource, offset);
            if (target == null && expression instanceof NamedElement named && node.getText().equalsIgnoreCase(named.getName()))
                target = expression;
            if (target != null && target.eIsProxy()) target = null;
            var definition = sourceLocation(ast, expression, target);
            if (!includeTypes) {
                if (definition != null) result.put("definition", definition);
                else if (expression instanceof FeatureAccess) return NavigationGate.partial("unresolvedReference");
                return result;
            }
            if (expression == null) return result;
            var info = new LinkedHashMap<String, Object>();
            info.put("kind", expression.eClass().getName());
            if (target instanceof NamedElement named) info.put("name", named.getName());
            else if (expression instanceof FeatureAccess access) info.put("name", access.getName());
            if (definition != null) info.put("definition", definition);
            var provider = ast.injector().getInstance(BslTypeSystemProvider.class);
            var system = provider.getTypeSystem();
            if (system == null) system = provider.getTypeSystem(BslTypeSystemProvider.BslTypeSystemKind.TREE);
            var envs = ast.injector().getInstance(IBslPreferences.class).getLoadEnvs(expression);
            if (system != null && envs != null && !envs.isEmpty()) {
                system.installTypeSystem(ast.module(), Thread.currentThread()::isInterrupted);
                var types = ast.injector().getInstance(TypesComputer.class);
                var value = expression.eContainer() instanceof Invocation call && call.getMethodAccess() == expression ? call : expression;
                var names = new ArrayList<String>();
                for (var type : types.computeTypes(value, envs)) {
                    String name = McoreUtil.getTypeNameRu(type);
                    if (name == null || name.isBlank()) name = McoreUtil.getTypeName(type);
                    if (name != null && !names.contains(name)) names.add(name);
                }
                info.put("types", names);
            } else result.putAll(NavigationGate.partial("typeSystemUnavailable"));
            result.put("symbol", info);
            return result;
        }
    }

    static Map<String, Object> sourceLocation(BslModuleLoader.Loaded ast, EObject expression, EObject target) throws ToolException {
        target = resolvedTarget(ast, expression, target);
        if (target == null || target.eIsProxy()) return null;
        if (!(target instanceof SourceObjectLinkProvider link) || link.getSourceUri() == null) return location(target);
        var uri = link.getSourceUri();
        if (!uri.isPlatformResource() || !"bsl".equalsIgnoreCase(uri.fileExtension()) || uri.fragment() == null)
            return location(target);
        var root = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot();
        var path = new org.eclipse.core.runtime.Path(uri.toPlatformString(true));
        var otherFile = root.getFile(path);
        if (!otherFile.isAccessible()) return null;
        if (uri.trimFragment().equals(ast.resource().getURI())) {
            var declaration = ast.resource().getEObject(uri.fragment());
            return declaration == null ? null : location(declaration);
        }
        var loaded = new BslModuleLoader().load(otherFile, SourceText.read(otherFile, new EditorBuffers()));
        if (loaded.isEmpty()) return null;
        try (var other = loaded.get()) {
            var declaration = other.resource().getEObject(uri.fragment());
            return declaration == null ? null : location(declaration);
        }
    }

    static EObject resolvedTarget(BslModuleLoader.Loaded ast, EObject expression, EObject target) {
        if (target == null && expression instanceof DynamicFeatureAccess access) {
            var envs = ast.injector().getInstance(IBslPreferences.class).getLoadEnvs(access);
            if (envs != null && !envs.isEmpty()) {
                var entries = ast.injector().getInstance(DynamicFeatureAccessComputer.class).getLastObject(access, envs, true);
                if (entries != null && !entries.isEmpty()) target = entries.get(entries.size() - 1).getFeature();
            }
        }
        return target;
    }

    static Map<String, Object> location(EObject target) {
        var location = new LinkedHashMap<String, Object>();
        var uri = EcoreUtil.getURI(target);
        location.put("uri", uri.toString());
        if (target instanceof NamedElement named) location.put("name", named.getName());
        location.put("kind", target.eClass().getName());
        if (uri.isPlatformResource() && uri.segmentCount() >= 3) {
            var relative = new org.eclipse.core.runtime.Path(uri.toPlatformString(true));
            location.put("project", relative.segment(0));
            location.put("path", relative.removeFirstSegments(1).toPortableString());
        }
        var node = NodeModelUtils.getNode(target);
        if (node != null) {
            var point = NodeModelUtils.getLineAndColumn(node, node.getOffset());
            location.put("line", point.getLine());
            location.put("column", point.getColumn());
        }
        return location;
    }
}
