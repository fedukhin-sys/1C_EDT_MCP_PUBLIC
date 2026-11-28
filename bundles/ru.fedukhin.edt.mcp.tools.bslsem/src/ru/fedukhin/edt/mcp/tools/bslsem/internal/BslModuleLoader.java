package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.google.inject.Injector;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.XtextResource;

/** AST доступен до закрытия результата. Объекты модели за пределы вызова не передаются. */
public final class BslModuleLoader {
    public record Loaded(Module module, Resource resource, ResourceSet set, Injector injector) implements AutoCloseable {
        @Override public void close() { release(resource, set); }
    }

    public Optional<Loaded> load(IFile file, String text) throws ru.fedukhin.edt.mcp.core.api.ToolException {
        ResourceSet set = null;
        Resource resource = null;
        boolean keep = false;
        try {
            var ui = Platform.getBundle("com._1c.g5.v8.dt.bsl.ui");
            var bm = Platform.getBundle("com._1c.g5.v8.dt.bm.xtext");
            if (ui == null || bm == null) return Optional.empty();
            var activator = ui.loadClass("com._1c.g5.v8.dt.bsl.ui.internal.BslActivator");
            var plugin = activator.getMethod("getInstance").invoke(null);
            if (plugin == null) return Optional.empty();
            var injector = (Injector)activator.getMethod("getInjector", String.class)
                .invoke(plugin, "com._1c.g5.v8.dt.bsl.Bsl");
            var provider = bm.loadClass("com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider");
            set = (ResourceSet)provider.getMethod("get", IProject.class).invoke(injector.getInstance(provider), file.getProject());
            var uri = URI.createPlatformResourceURI(file.getFullPath().toPortableString(), true);
            if (set.getResource(uri, false) != null) return Optional.empty();
            resource = injector.getInstance(IResourceFactory.class).createResource(uri);
            set.getResources().add(resource);
            try (var input = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))) {
                resource.load(input, Map.of(XtextResource.OPTION_ENCODING, "UTF-8"));
            }
            if (resource.getContents().isEmpty() || !(resource.getContents().get(0) instanceof Module module)
                    || !resource.getErrors().isEmpty()) return Optional.empty();
            keep = true;
            return Optional.of(new Loaded(module, resource, set, injector));
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | LinkageError e) {
            throw new ru.fedukhin.edt.mcp.core.api.ToolException(
                "Сервис AST EDT недоступен (" + e.getClass().getSimpleName() + ")", e);
        } finally {
            if (!keep && resource != null) release(resource, set);
        }
    }

    private static void release(Resource resource, ResourceSet set) {
        try { resource.unload(); }
        finally {
            var items = set.getResources();
            for (int i = items.size() - 1; i >= 0; i--) {
                if (items.get(i) == resource) items.remove(i);
            }
        }
    }
}
