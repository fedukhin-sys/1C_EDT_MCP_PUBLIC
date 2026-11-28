package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import jakarta.inject.Inject;
import java.util.Map;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Штатное обновление ранее заимствованной формы по запросу клиента. */
public final class UpdateBorrowedFormTool extends BorrowedFormTool {

    @Override public boolean destructive() { return true; }
    private final IBmModelManager models;

    @Inject public UpdateBorrowedFormTool(IV8ProjectManager projects, IBmModelManager models) {
        super(projects);
        this.models = models;
    }

    @Override public String name() { return "update_borrowed_form"; }
    @Override public String description() { return "Merge parent changes into a borrowed form using EDT."; }
    @Override public Object call(Map<String, Object> args) throws ToolException { return inspect(args, models); }
}
