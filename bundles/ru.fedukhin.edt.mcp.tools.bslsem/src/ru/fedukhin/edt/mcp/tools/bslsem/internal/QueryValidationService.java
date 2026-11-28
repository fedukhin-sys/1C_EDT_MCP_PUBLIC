package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.ql.dcs.resource.QlDcsResource;
import com._1c.g5.v8.dt.ql.model.MultiPartCommonExpression;
import com._1c.g5.v8.dt.ql.model.QuerySchemaOperator;
import com._1c.g5.v8.dt.ql.model.QuerySchemaNestedQuery;
import com._1c.g5.v8.dt.ql.model.QuerySchemaSelectQuery;
import com._1c.g5.v8.dt.ql.model.QuerySchemaTable;
import com._1c.g5.v8.dt.ql.model.QuerySchemaTempTableDescription;
import com._1c.g5.v8.dt.ql.model.UnresolvedDbView;
import com._1c.g5.v8.dt.ql.resource.QlResource;
import com._1c.g5.v8.dt.ql.typesystem.IDynamicDbViewFieldComputer;
import com._1c.g5.wiring.ServiceAccess;
import com.google.inject.Injector;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.ui.resource.IResourceSetProvider;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import ru.fedukhin.edt.mcp.core.api.IProjectReadiness;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Разбор и проверка запросов в виртуальном ресурсе, привязанном к конфигурации EDT. */
public final class QueryValidationService {
    public static final class Check {
        public boolean modelReady;
        public boolean syntaxProblem;
        public String language;
        public final List<Map<String,Object>> errors = new ArrayList<>();
        public final List<Map<String,String>> unresolvedSources = new ArrayList<>();
        public final List<String> columns = new ArrayList<>();
        public String verdict(boolean staticLiteral) {
            if (!modelReady) return null;
            if (!staticLiteral) return "PARTIAL";
            if (syntaxProblem || errors.stream().anyMatch(e -> Boolean.TRUE.equals(e.get("sourceResolved")) || unresolvedSources.isEmpty()
                    || !List.of("Table not found","Field not found").contains(String.valueOf(e.get("code"))))) return "INVALID";
            return unresolvedSources.isEmpty() ? "VALID" : "PARTIAL";
        }
    }

    public Check validate(IProject project, String text) throws ToolException {
        var projects = ServiceAccess.get(IV8ProjectManager.class);
        var v8 = projects == null ? null : projects.getProject(project);
        if (v8 == null || !IProjectReadiness.find().status(project.getName()).modelSynced()) return new Check();
        var parent = v8 instanceof IExtensionProject extension ? extension.getParentProject() : null;
        if (v8 instanceof IExtensionProject && (parent == null || !IProjectReadiness.find().status(parent.getName()).modelSynced())) {
            return new Check();
        }
        try {
            var check = parse(project,v8,text,false,false);
            if (check.syntaxProblem && text.indexOf('{') >= 0) check = parse(project,v8,text,true,true);
            else if (!check.syntaxProblem && (parent != null || check.errors.stream()
                    .anyMatch(e -> "Field not found".equals(e.get("code")) || "Table not found".equals(e.get("code"))))) {
                // У обычного QlResource нет setDtProject. Перепроверяем диагностику в том же языке
                // с явной областью проекта, которую поддерживает QlDcsResource.
                check = parse(project,v8,text,true,false);
            }
            for (var problem : TempTableFlow.check(text)) {
                check.errors.add(Map.of("code",problem.code,"line",problem.line,"col",problem.column,"message",problem.message));
            }
            return check;
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | LinkageError e) {
            throw new ToolException("Сервис проверки запросов EDT недоступен: " + e.getClass().getSimpleName(), e);
        }
    }

    private Check parse(IProject project, IV8Project v8, String text, boolean dcsGrammar, boolean dcsMode)
            throws ReflectiveOperationException, java.io.IOException, ToolException {
        String base = "com._1c.g5.v8.dt.ql" + (dcsGrammar ? ".dcs" : "");
        String grammar = dcsGrammar ? "QlDcs" : "Ql";
        var injector = languageInjector(base, grammar);
        var set = injector.getInstance(IResourceSetProvider.class).get(project);
        var uri = URI.createPlatformResourceURI("/" + project.getName() + "/mcp-query-" + UUID.randomUUID()
            + (dcsGrammar ? ".qldcs" : ".ql"), true);
        var resource = (QlResource)injector.getInstance(IResourceFactory.class).createResource(uri);
        set.getResources().add(resource);
        try {
            resource.setParentScopeAware(true);
            if (resource instanceof QlDcsResource dcs) {
                dcs.setDtProject(v8.getDtProject());
                dcs.addOptions(QlDcsResource.DCS_VALIDATION_MODE_OPTION,dcsMode);
                dcs.setPreComputeAnnounceAlias(dcsMode);
            }
            try (var input = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))) {
                resource.load(input, Map.of(org.eclipse.xtext.resource.XtextResource.OPTION_ENCODING,"UTF-8"));
            }
            var result = new Check();
            result.language = dcsMode ? "qldcs" : "ql";
            result.modelReady = true;
            var validator = injector.getInstance(IResourceValidator.class);
            var issues = validator.validate(resource, CheckMode.ALL, (CancelIndicator)Thread.currentThread()::isInterrupted);
            var parse = resource.getParseResult();
            result.syntaxProblem = parse == null || parse.hasSyntaxErrors();
            var computer = injector.getInstance(IDynamicDbViewFieldComputer.class);
            for (var issue : issues) {
                if (issue.getSeverity() != Severity.ERROR) continue;
                var row = new LinkedHashMap<String,Object>();
                row.put("line", issue.getLineNumber()); row.put("col", issue.getColumn());
                row.put("message",issue.getMessage()); row.put("code",issue.getCode());
                if ("Field not found".equals(issue.getCode()) && issue.getUriToProblem() != null
                        && resource.getEObject(issue.getUriToProblem().fragment()) instanceof
                        MultiPartCommonExpression access && hasResolvedSource(access, computer)) {
                    row.put("sourceResolved", true);
                }
                result.errors.add(row);
                result.syntaxProblem |= issue.isSyntaxError();
            }
            if (result.syntaxProblem && result.errors.isEmpty()) {
                for (var problem : resource.getErrors()) result.errors.add(Map.of(
                    "line",problem.getLine(),"col",problem.getColumn(),"message",problem.getMessage(),"code","syntax"));
            }
            inspectSources(resource, computer, result);
            return result;
        } finally {
            try { resource.unload(); }
            finally { set.getResources().remove(resource); }
        }
    }
    /** Инжектор языка установленной целевой платформы EDT. */
    public static Injector languageInjector(String base, String grammar) throws ReflectiveOperationException, ToolException {
        var bundle = Platform.getBundle(base + ".ui");
        if (bundle == null) throw new ToolException("В установленной EDT отсутствует поддержка языка " + grammar);
        var activator = bundle.loadClass(base + ".ui.internal." + grammar + "Activator");
        var instance = activator.getMethod("getInstance").invoke(null);
        if (instance == null) throw new ToolException("В EDT недоступен активатор языка " + grammar);
        return (Injector)activator.getMethod("getInjector",String.class).invoke(instance,base + "." + grammar);
    }

    /** У неразрешённой таблицы EDT тоже создаёт объект для алиаса. Проверяем саму таблицу FROM. */
    private static boolean hasResolvedSource(MultiPartCommonExpression access, IDynamicDbViewFieldComputer computer) {
        var receiver = access.getSourceTable();
        if (receiver == null || receiver.getFullContent() == null) return false;
        var operator = org.eclipse.xtext.EcoreUtil2.getContainerOfType(access, QuerySchemaOperator.class);
        if (operator == null) return false;
        for (var from : operator.getSources()) {
            var sources = from.eAllContents();
            while (sources.hasNext()) {
                var source = sources.next();
                if (source instanceof QuerySchemaNestedQuery) sources.prune();
                if (source instanceof QuerySchemaTable table && receiver.getFullContent().equalsIgnoreCase(table.getAlias())
                        && table.getTable() != null) {
                    var view = computer.computeDbView(table.getTable());
                    return view != null && !view.eIsProxy() && !(view instanceof UnresolvedDbView);
                }
            }
        }
        return false;
    }

    private static void inspectSources(QlResource resource, IDynamicDbViewFieldComputer computer, Check check) {
        var contents = resource.getAllContents();
        while (contents.hasNext()) {
            var object = contents.next();
            if (object instanceof QuerySchemaTable source) {
                var table = source.getTable();
                var view = table == null ? null : computer.computeDbView(table);
                if (view == null || view.eIsProxy() || view instanceof UnresolvedDbView) {
                    check.unresolvedSources.add(Map.of("source", table == null ? "?" : String.valueOf(table.getFullTableName()),
                        "reason","EDT не разрешила таблицу в модели проекта"));
                }
            } else if (object instanceof QuerySchemaTempTableDescription parameter) {
                check.unresolvedSources.add(Map.of("source",parameter.getTable() == null ? "&?" : "&" + parameter.getTable().getName(),
                    "reason","Неизвестна структура таблицы-параметра"));
            } else if (object instanceof QuerySchemaNestedQuery nested) {
                if (nested.getQuery() == null || nested.getQuery().getDbViewByThis() == null) check.unresolvedSources.add(
                    Map.of("source",String.valueOf(nested.getAlias()),"reason","EDT не определила поля вложенного запроса"));
            } else if (object instanceof QuerySchemaSelectQuery select && !(select.eContainer() instanceof QuerySchemaNestedQuery)) {
                var columns = select.getDbViewByThis();
                if (columns != null) for (var field : columns.getFields()) {
                    String name = field.getNameRu() == null ? field.getName() : field.getNameRu();
                    if (name != null) check.columns.add(name);
                }
            }
        }
    }
}
