package ru.fedukhin.edt.mcp.tools.form.internal;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.form.generator.IFormGenerator;
import com._1c.g5.v8.dt.form.model.FormWindowOpeningMode;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Создание двух связанных верхнеуровневых объектов по правилам мастера EDT. */
public record CommonFormCreator(IModelObjectFactory metadata, IFormGenerator generator, ITopObjectFqnGenerator names) {
    public static CommonFormCreator forProject() throws ToolException {
        var registry = IResourceServiceProvider.Registry.INSTANCE;
        var mdo = registry.getResourceServiceProvider(URI.createURI("Object.mdo"));
        var form = registry.getResourceServiceProvider(URI.createURI("Form.form"));
        if (mdo == null || form == null) throw new ToolException("Недоступны сервисы метаданных или форм EDT");
        return new CommonFormCreator(mdo.get(IModelObjectFactory.class), form.get(IFormGenerator.class),
                mdo.get(ITopObjectFqnGenerator.class));
    }

    public void create(IBmTransaction txn, IV8Project project, String name, String openingMode) throws ToolException {
        String fqn = "CommonForm." + name;
        if (txn.getTopObjectByFqn(fqn) != null) throw new ToolException("Общая форма уже существует: " + fqn);
        if (!(txn.getTopObjectByFqn("Configuration") instanceof Configuration cfg)) {
            throw new ToolException("Недоступен корень конфигурации проекта");
        }
        CommonForm md = metadata.create(MdClassPackage.Literals.COMMON_FORM, project);
        md.setName(name);
        var language = project.getDefaultLanguage();
        var layout = generator.generateForm(cfg, md, FormType.GENERIC, project.getScriptVariant(),
                language == null ? null : language.getLanguageCode(), project.getVersion(), null, 1,
                project.getInterfaceCompatibilityMode());
        if (layout == null) throw new ToolException("Генератор EDT не вернул управляемую форму");
        if (openingMode != null) layout.setWindowOpeningMode(FormWindowOpeningMode.get(openingMode));
        cfg.getCommonForms().add(md);
        txn.attachTopObject((IBmObject) md, fqn);
        metadata.fillDefaultReferences(md);
        layout.setMdForm(md);
        txn.attachTopObject(layout, names.generateExternalPropertyFqn(md, MdClassPackage.Literals.BASIC_FORM__FORM));
    }
}
