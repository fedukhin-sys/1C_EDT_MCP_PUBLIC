package ru.fedukhin.edt.mcp.tools.bslsem;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.QueryInputs;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.QueryValidationService;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.SourceText;

public final class ValidateQueryTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    @Override public String name() { return "validate_query"; }
    @Override public String description() {
        return "Validate QL against project metadata. Use query, path+method, form+attribute or dcs+dataset. Check verdict and complete.";
    }
    @Override public Map<String,Object> inputSchema() {
        var properties = new LinkedHashMap<String,Object>();
        Map.of("project","Open EDT project","query","Query text","path","Project-relative BSL path","method","BSL method name",
            "form","Project-relative .form path","attribute","Dynamic list attribute","dcs","Project-relative .dcs path",
            "dataset","Name of the DCS query data set").forEach((name, desc) ->
                properties.put(name, Map.of("type","string","description",desc)));
        return Map.of("type","object","properties",properties,"additionalProperties",false,"required",List.of("project"));
    }

    @Override public Object call(Map<String,Object> args) throws ToolException {
        var project = SourceText.project(args.get("project"));
        try {
            return Bounded.call(() -> check(project, QueryInputs.read(project,args)),
                Instant.now().plus(Duration.ofSeconds(60)),"validate_query");
        } catch (ToolException e) {
            throw e;
        } catch (Bounded.TimedOut e) {
            throw new ToolException("Проверка запросов не завершилась за 60 секунд", e);
        } catch (Exception | LinkageError e) {
            throw new ToolException("Недоступна проверка запросов EDT (" + e.getClass().getSimpleName() + ")", e);
        }
    }

    private Map<String,Object> check(IProject project, List<QueryInputs.Input> inputs) throws ToolException {
        var service = new QueryValidationService();
        var results = new ArrayList<Map<String,Object>>();
        var errors = new ArrayList<Map<String,Object>>();
        var unresolved = new ArrayList<Map<String,String>>();
        var columns = new ArrayList<String>();
        boolean ready = true, complete = true, invalid = false;
        for (var input : inputs) {
            if (Thread.currentThread().isInterrupted()) throw new ToolException("Проверка отменена");
            var check = service.validate(project,input.text());
            String verdict = check.verdict(input.complete());
            boolean finished = verdict != null && !verdict.equals("PARTIAL") && check.unresolvedSources.isEmpty();
            var row = new LinkedHashMap<String,Object>();
            row.put("sourceLine",input.line());
            row.put("staticLiteral",input.complete());
            row.put("language",check.language);
            row.put("verdict",verdict);
            row.put("complete",finished);
            row.put("modelReady",check.modelReady);
            row.put("resolvedInProject",check.modelReady ? project.getName() : null);
            row.put("errors",check.errors);
            row.put("unresolvedSources",check.unresolvedSources);
            row.put("columns",check.columns);
            if (inputs.size() == 1) return row;
            results.add(row);
            ready &= check.modelReady;
            complete &= finished;
            invalid |= "INVALID".equals(verdict);
            for (var error : check.errors) {
                var located = new LinkedHashMap<>(error);
                located.put("sourceLine",input.line());
                errors.add(located);
            }
            unresolved.addAll(check.unresolvedSources);
            columns.addAll(check.columns);
        }
        var group = new LinkedHashMap<String,Object>();
        group.put("results",results);
        group.put("errors",errors);
        group.put("columns",columns);
        group.put("unresolvedSources",unresolved);
        group.put("verdict",ready ? (invalid ? "INVALID" : complete ? "VALID" : "PARTIAL") : null);
        group.put("complete",complete);
        group.put("modelReady",ready);
        group.put("resolvedInProject",ready ? project.getName() : null);
        return group;
    }
}
