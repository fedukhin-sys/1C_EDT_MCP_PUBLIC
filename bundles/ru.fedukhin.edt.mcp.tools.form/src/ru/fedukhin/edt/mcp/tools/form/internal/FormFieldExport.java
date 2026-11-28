package ru.fedukhin.edt.mcp.tools.form.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.form.service.extension.IFormExtensionService;
import jakarta.inject.Inject;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Вердикт экспортёра EDT для пути, разрешённого в пространстве имён расширения. */
public class FormFieldExport {
    private final IBmModelManager models;
    private final IV8ProjectManager projects;
    private final IDerivedDataManagerProvider derived;

    @Inject
    public FormFieldExport(IBmModelManager models, IV8ProjectManager projects, IDerivedDataManagerProvider derived) {
        this.models = models;
        this.projects = projects;
        this.derived = derived;
    }

    public boolean skipsPath(IProject project, String fqn, FormFileEditor.FieldSpec spec) throws ToolException {
        var resource = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(URI.createURI("Form.form"));
        var service = resource == null ? null : resource.get(IFormExtensionService.class);
        var v8 = projects.getProject(project);
        if (service == null || v8 == null || v8.getVersion() == null) throw new ToolException("Недоступен экспортёр форм EDT");
        var calculations = derived.get(project);
        try {
            if (calculations == null || !calculations.waitAllComputations(15000L)) {
                throw new ToolException("Истекло ожидание разрешения путей данных в модели EDT");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("Проверка пути к данным прервана", e);
        }
        var version = v8.getVersion();
        return FormReader.readModel(models, project, fqn, form -> {
            var all = form.eAllContents();
            while (all.hasNext()) {
                if (all.next() instanceof FormField field && spec.name().equals(field.getName())) {
                    var path = field.getDataPath();
                    if (path == null || !spec.dataPath().equals(String.join(".", path.getSegments()))) return null;
                    return service.shouldSkipForExport(form, field, FormPackage.Literals.DATA_ITEM__DATA_PATH, version);
                }
            }
            return null;
        });
    }
}
