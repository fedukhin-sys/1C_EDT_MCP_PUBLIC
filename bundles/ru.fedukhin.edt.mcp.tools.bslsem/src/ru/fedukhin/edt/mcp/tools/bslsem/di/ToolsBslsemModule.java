package ru.fedukhin.edt.mcp.tools.bslsem.di;

import com._1c.g5.wiring.AbstractServiceAwareModule;
import org.eclipse.core.runtime.Plugin;
import ru.fedukhin.edt.mcp.tools.bslsem.GetModuleStructureTool;
import ru.fedukhin.edt.mcp.tools.bslsem.SearchCodeTool;

/** Инструменты навигации по коду в проекте 1C:EDT. */
public final class ToolsBslsemModule extends AbstractServiceAwareModule {
    public ToolsBslsemModule(Plugin plugin) { super(plugin); }

    @Override protected void doConfigure() {
        bind(SearchCodeTool.class);
        bind(ru.fedukhin.edt.mcp.tools.bslsem.GetCallHierarchyTool.class);
        bind(ru.fedukhin.edt.mcp.tools.bslsem.FindReferencesTool.class);
        bind(ru.fedukhin.edt.mcp.tools.bslsem.GoToDefinitionTool.class);
        bind(ru.fedukhin.edt.mcp.tools.bslsem.GetSymbolInfoTool.class);
        bind(ru.fedukhin.edt.mcp.tools.bslsem.ValidateQueryTool.class);
        bind(GetModuleStructureTool.class);
    }
}
