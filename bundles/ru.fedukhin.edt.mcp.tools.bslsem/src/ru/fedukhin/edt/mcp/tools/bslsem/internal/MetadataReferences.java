package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.wiring.ServiceAccess;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bslsem.SearchCodeTool;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

/** Ссылки модели и текстовые кандидаты обращений к менеджерам в модулях BSL. */
public final class MetadataReferences {
    private static final Map<String,String> MANAGERS = Map.ofEntries(
        Map.entry("Catalog","Catalogs|Справочники"), Map.entry("Document","Documents|Документы"),
        Map.entry("Enum","Enums|Перечисления"), Map.entry("Constant","Constants|Константы"),
        Map.entry("Report","Reports|Отчеты"), Map.entry("DataProcessor","DataProcessors|Обработки"),
        Map.entry("InformationRegister","InformationRegisters|РегистрыСведений"),
        Map.entry("AccumulationRegister","AccumulationRegisters|РегистрыНакопления"),
        Map.entry("AccountingRegister","AccountingRegisters|РегистрыБухгалтерии"),
        Map.entry("CalculationRegister","CalculationRegisters|РегистрыРасчета"),
        Map.entry("ChartOfAccounts","ChartsOfAccounts|ПланыСчетов"),
        Map.entry("ChartOfCharacteristicTypes","ChartsOfCharacteristicTypes|ПланыВидовХарактеристик"),
        Map.entry("ChartOfCalculationTypes","ChartsOfCalculationTypes|ПланыВидовРасчета"),
        Map.entry("ExchangePlan","ExchangePlans|ПланыОбмена"), Map.entry("Task","Tasks|Задачи"),
        Map.entry("BusinessProcess","BusinessProcesses|БизнесПроцессы"));
    private MetadataReferences() { }

    public static String managerPattern(String fqn) {
        String[] parts = fqn.split("\\.", -1);
        if (parts.length != 2 || !MANAGERS.containsKey(parts[0]) || parts[1].isBlank()) return null;
        return "(?<![\\w.])(?:" + MANAGERS.get(parts[0]) + ")\\h*\\.\\h*" + Pattern.quote(parts[1]) + "(?!\\w)";
    }

    public static Map<String,Object> find(IProject base, String fqn, Set<IProject> projects, int limit, IProgressMonitor monitor)
            throws ToolException {
        var manager = ServiceAccess.get(IBmModelManager.class);
        if (manager == null) return NavigationGate.partial("modelUnavailable");
        URI target = manager.executeReadOnlyTask(base, txn -> {
            var obj = txn.getTopObjectByFqn(fqn);
            return obj == null ? null : obj.bmGetUri();
        });
        if (target == null) throw new ToolException("Объект метаданных не найден: " + fqn);
        var rows = new ArrayList<Map<String,Object>>();
        int total = 0;
        for (var project : projects) {
            if (monitor.isCanceled()) break;
            total += manager.executeReadOnlyTask(project, (IBmSingleNamespaceTask<Integer>) txn -> {
                int count = 0;
                var namespace = manager.getBmNamespace(project);
                for (var ref : txn.getReferences(target)) {
                    if (monitor.isCanceled()) break;
                    if (!namespace.equals(ref.getNamespace())) continue;
                    var source = ref.getObject();
                    if (source == null || source.bmGetTopObject() == null) continue;
                    count++;
                    if (rows.size() < limit) {
                        var row = new LinkedHashMap<String,Object>();
                        row.put("project", project.getName());
                        row.put("fqn", source.bmGetTopObject().bmGetFqn());
                        row.put("feature", ref.getFeature().getName());
                        row.put("uri", source.bmGetUriAsString());
                        row.put("source", "model");
                        rows.add(row);
                    }
                }
                return count;
            });
        }
        String pattern = managerPattern(fqn);
        boolean interrupted = false;
        long end = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        if (pattern != null && rows.size() < limit) {
            var search = new SearchCodeTool();
            for (var project : projects) {
                long remaining = end - System.nanoTime();
                if (remaining <= 0 || monitor.isCanceled()) { interrupted = true; break; }
                var candidates = search.search(project, Map.of("query",pattern,"regex",true,"limit",limit - rows.size()),
                    new EditorBuffers(), Duration.ofNanos(remaining));
                total += ((Number)candidates.get("total")).intValue();
                interrupted |= !Boolean.TRUE.equals(candidates.get("complete"));
                for (Object item : (List<?>)candidates.get("matches")) {
                    if (item instanceof Map<?,?> match) rows.add(Map.of("project", project.getName(),
                        "path", match.get("path"), "line", match.get("line"), "source", "managerTextCandidate"));
                }
                if (rows.size() >= limit) break;
            }
        }
        return Map.of("references", rows, "total", total, "truncated", total > rows.size(),
            "projects", projects.stream().map(IProject::getName).sorted().toList(),
            "complete", false, "countIsLowerBound", true, "reason",
            interrupted || monitor.isCanceled() ? "timeout" : "dynamicCallsNotIndexed");
    }
}
