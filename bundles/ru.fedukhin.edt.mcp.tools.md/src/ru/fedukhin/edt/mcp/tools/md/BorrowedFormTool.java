package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.wiring.ServiceAccess;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.FormAdoptionStripper;
import ru.fedukhin.edt.mcp.tools.md.internal.FormReferenceCollector;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectBorrower;
import ru.fedukhin.edt.mcp.tools.md.internal.NestedAdoption;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

/** Общая проверка исходной формы и её заимствованной копии. */
public abstract class BorrowedFormTool implements IMcpTool {
    private final IV8ProjectManager projects;

    protected BorrowedFormTool(IV8ProjectManager projects) {
        this.projects = projects;
    }

    @Override public final Map<String, Object> inputSchema() {
        var string = Map.of("type", "string");
        return Map.of("type", "object", "properties", Map.of(
                "project", ToolProperty.described(string, "EDT workspace project name"),
                "formFqn", ToolProperty.described(string, "Fully qualified form name")),
                "required", List.of("project", "formFqn"), "additionalProperties", false);
    }

    Object inspect(Map<String, Object> args, IBmModelManager update) throws ToolException {
        if (!(args.get("project") instanceof String name) || name.isBlank()
                || !(args.get("formFqn") instanceof String fqn)) throw new ToolException("Укажите project и formFqn");
        var resolved = MdFqnResolver.parse(fqn);
        if (resolved.formPath() == null) throw new ToolException("Ожидается FQN формы");
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (!project.isAccessible() || !(projects.getProject(project) instanceof IExtensionProject ext)
                || ext.getParent() == null) throw new ToolException("Требуется открытое расширение с основной конфигурацией");
        IPath path = org.eclipse.core.runtime.Path.fromPortableString(MdFqnResolver.portable(resolved.formPath()));
        IFile source = ext.getParent().getProject().getFile(path);
        IFile baseline = project.getFile(path.removeLastSegments(1).append("BaseForm/Form.form"));
        String mdo = MdFqnResolver.portable(resolved.mdoPath());
        IFile owner = project.getFile(mdo);
        IFile baseOwner = source.getProject().getFile(mdo);
        IFile overlay = project.getFile(path);
        IFile module = project.getFile(path.removeLastSegments(1).append("Module.bsl"));
        var locked = update == null ? List.of(source, baseline, owner, baseOwner)
                : List.of(source, baseline, owner, baseOwner, overlay, module);
        return FileEditLocks.withLocks(locked, () -> {
            if (!source.exists() || !baseline.exists()) throw new ToolException("Не найдена форма основы или её заимствованный BaseForm: " + fqn);
            var current = XmlFiles.read(source);
            FormAdoptionStripper.strip(current);
            boolean sameOwner = false;
            if (owner.exists() && baseOwner.exists()) {
                var original = XmlFiles.read(baseOwner).getDocumentElement();
                var adopted = XmlFiles.read(owner).getDocumentElement();
                sameOwner = sameIdentity(original, adopted, "CommonForm".equals(resolved.kind()) ? null : resolved.formName());
            }
            boolean fresh = sameOwner && XmlFiles.sameContent(current, XmlFiles.read(baseline));
            boolean updated = false;
            if (update != null && !fresh) {
                if (!sameOwner) throw new ToolException("UUID заимствованной формы не соответствует форме основы");
                var buffers = new EditorBuffers();
                for (IFile file : List.of(source, baseline, owner, baseOwner, overlay, module)) {
                    if (file.exists()) buffers.requireSaved(file);
                }
                updateModel(update, ext, resolved, current);
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
                do {
                    if (XmlFiles.sameContent(current, XmlFiles.read(baseline))) {
                        fresh = true;
                        break;
                    }
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ToolException("Прервано ожидание сохранения обновлённой формы", e);
                    }
                } while (System.nanoTime() < deadline);
                if (!fresh) throw new ToolException("EDT не подтвердил обновление BaseForm: " + fqn);
                updated = true;
            }
            var report = new java.util.LinkedHashMap<String, Object>();
            report.put("project", name);
            report.put("formFqn", fqn);
            report.put("baseProject", source.getProject().getName());
            report.put("fresh", fresh);
            if (update != null) report.put("updated", updated);
            return report;
        });
    }

    private void updateModel(IBmModelManager models, IExtensionProject extension, MdFqnResolver.Resolved form, org.w3c.dom.Document current)
            throws ToolException {
        var base = extension.getParent().getProject();
        EObject source = models.executeReadOnlyTask(base, (IBmSingleNamespaceTask<EObject>) tx -> {
            EObject owner = (EObject) tx.getTopObjectByFqn(form.kind() + "." + form.name());
            if (owner instanceof BasicForm common) return common.getForm();
            if (owner == null) return null;
            var forms = owner.eClass().getEStructuralFeature("forms");
            if (forms != null && owner.eGet(forms) instanceof Iterable<?> items) {
                for (Object item : items) {
                    if (item instanceof BasicForm element && form.formName().equals(element.getName())) return element.getForm();
                }
            }
            return null;
        });
        var api = ServiceAccess.get(IModelObjectAdopter.class);
        if (source == null || api == null || !api.isAdoptable(source) || !api.isUpdatable(source, extension)) {
            throw new ToolException("EDT не поддерживает обновление этой заимствованной формы");
        }
        var dependencies = FormReferenceCollector.collect(current).dependencies(style ->
                base.getFile("src/StyleItems/" + style + "/" + style + ".mdo").exists());
        var borrower = new MdObjectBorrower(projects, models);
        for (String dependency : dependencies) borrower.ensureReference(extension.getProject(), dependency);
        try {
            api.updateAdopted(source, extension, new NullProgressMonitor());
        } catch (CoreException e) {
            throw new ToolException("Ошибка обновления заимствованной формы: " + e.getMessage(), e);
        }
    }

    public static boolean sameIdentity(org.w3c.dom.Element source, org.w3c.dom.Element adopted, String nestedForm) {
        return NestedAdoption.sameSource(adopted, source) && (nestedForm == null
                || NestedAdoption.sameSource(BorrowFormTool.findFormElementByName(adopted, nestedForm),
                        BorrowFormTool.findFormElementByName(source, nestedForm)));
    }

}
