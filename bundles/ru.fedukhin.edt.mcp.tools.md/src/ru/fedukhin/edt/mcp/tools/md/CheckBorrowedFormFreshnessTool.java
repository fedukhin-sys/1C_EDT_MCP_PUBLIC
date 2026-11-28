package ru.fedukhin.edt.mcp.tools.md;

import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import jakarta.inject.Inject;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Сравнивает заимствованную версию формы с текущей формой основы. */
public final class CheckBorrowedFormFreshnessTool extends BorrowedFormTool {

    @Override public boolean readOnly() { return true; }
    @Inject public CheckBorrowedFormFreshnessTool(IV8ProjectManager projects) {
        super(projects);
    }

    @Override public String name() { return "check_borrowed_form_freshness"; }
    @Override public String description() { return "Compare the borrowed baseline to its parent form."; }
    @Override public Object call(Map<String, Object> args) throws ToolException { return inspect(args, null); }
}
