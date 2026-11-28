package ru.fedukhin.edt.mcp.tools.md;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringRequest;
import ru.fedukhin.edt.mcp.tools.md.internal.MdRefactoringWorkflow;

/** Общий контракт двух операций штатного рефакторинга. */
public abstract class MdRefactoringTool implements IMcpTool {
    private final boolean rename;
    private final MdRefactoringWorkflow workflow;

    MdRefactoringTool(boolean rename, MdRefactoringWorkflow workflow) {
        this.rename = rename;
        this.workflow = workflow;
    }

    @Override public String name() { return rename ? "rename_md_object" : "delete_md_object"; }
    @Override public String description() {
        return (rename ? "Rename" : "Delete") + " a top-level metadata object via EDT. First call with dryRun=true. Review items, textAudit and problems. Then pass previewToken to apply. Poll get_job_status.";
    }

    @Override public Map<String, Object> inputSchema() {
        var props = new LinkedHashMap<String, Object>();
        var str = Map.of("type", "string");
        props.put("project", ToolProperty.described(str, "EDT workspace project name"));
        props.put("fqn", ToolProperty.described(str, "Fully qualified metadata name"));
        if (rename) props.put("newName", ToolProperty.described(str, "New object or attribute name"));
        props.put("dryRun", Map.of("type", "boolean", "description", "Preview the refactoring and obtain a previewToken"));
        props.put("previewToken", ToolProperty.described(str, "Token returned by the reviewed dry run"));
        props.put("waitSeconds", ToolProperty.described(Map.of("type", "integer", "minimum", 0, "maximum", 240),
            "Seconds to wait for the operation"));
        return Map.of("type", "object", "properties", props, "required", rename
                ? List.of("project", "fqn", "newName") : List.of("project", "fqn"), "additionalProperties", false);
    }

    @Override public Object call(Map<String, Object> args) throws ToolException {
        return workflow.run(name(), MdRefactoringRequest.parse(args, rename), args);
    }
}
