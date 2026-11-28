package ru.fedukhin.edt.mcp.tools.quality.internal;

import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com._1c.g5.v8.dt.bsl.common.DefaultStringLiteralTextProvider;
import com._1c.g5.v8.dt.bsl.model.BinaryExpression;
import com._1c.g5.v8.dt.bsl.model.BinaryOperation;
import com._1c.g5.v8.dt.bsl.model.Block;
import com._1c.g5.v8.dt.bsl.model.EmptyStatement;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.SimpleStatement;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.StringLiteral;
import com.google.inject.Provider;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.parser.IParser;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Дополнительная диагностика синтаксически корректного дерева BSL. */
public final class BslLint {
    private static final Pattern SELECT = Pattern.compile("(?iU)\\b(?:ВЫБРАТЬ|SELECT)\\b");
    private static final Pattern RESERVED_ALIAS = Pattern.compile(
        "(?iU)\\b(?:КАК|AS)\\s+(И|ИЛИ|НЕ|В|ПО|ИЗ|ГДЕ|ЕСТЬ|AND|OR|NOT|IN|ON|FROM|WHERE|IS)\\b");

    private static final Set<String> GLOBALS = Set.of("справочники", "документы", "константы", "метаданные",
        "перечисления", "регистрысведений", "регистрынакопления", "catalogs", "documents", "constants",
        "metadata", "enums", "informationregisters", "accumulationregisters");

    private BslLint() {}

    public static final int MAX_LINT_FINDINGS = 50;
    private static Provider<IParser> parserProvider;

    /** Штатный автономный парсер BSL. Глобальные EMF-реестры рабочей области не изменяем. */
    private static synchronized IParser parser() {
        if (parserProvider == null) parserProvider = new BslStandaloneSetup().createInjector().getProvider(IParser.class);
        return parserProvider.get();
    }

    /** Разбор текста штатным парсером EDT, включая диапазоны исходных токенов. */
    public static IParseResult parseModule(String content) throws ToolException {
        try {
            var parsed = parser().parse(new StringReader(content));
            if (parsed == null || parsed.getRootNode() == null) {
                throw new ToolException("Парсер BSL не вернул результат. Синтаксис не проверен.");
            }
            return parsed;
        } catch (RuntimeException | LinkageError e) {
            throw new ToolException("Сервис разбора BSL недоступен.", e);
        }
    }

    /** Собирает дополнительные предупреждения по тому же дереву без второго разбора. */
    public static List<String> inspectModule(String content, String path, List<Map<String, Object>> lint) throws ToolException {
        try {
            var parsed = parseModule(content);
            List<String> errors = new ArrayList<>();
            for (var node : parsed.getSyntaxErrors()) {
                var message = node.getSyntaxErrorMessage();
                errors.add(node.getStartLine() + ": " + (message == null ? "Ошибка синтаксиса" : message.getMessage()));
                if (errors.size() >= 50) break;
            }
            if (errors.isEmpty() && lint != null) {
                try {
                    BslLint.sessionStatements(path, parsed, lint);
                    BslLint.queryAliases(content, parsed, lint);
                    BslLint.globalAssignments(path, parsed, lint);
                } catch (RuntimeException | LinkageError e) {
                    lint.add(Map.of("rule", "lintUnavailable", "severity", "info", "message",
                        "EDT не завершила дополнительную проверку модуля (" + e.getClass().getSimpleName() + ")"));
                }
            }
            return errors;
        } catch (RuntimeException | LinkageError e) {
            throw new ToolException("Сервис разбора BSL недоступен. Синтаксис не проверен.", e);
        }
    }

    static void sessionStatements(String path, IParseResult parsed, List<Map<String, Object>> findings) {
        if (path == null || !path.endsWith("/Configuration/SessionModule.bsl")
                || !(parsed.getRootASTElement() instanceof Module module)) return;
        for (var statement : module.getStatements()) {
            if (!(statement instanceof EmptyStatement)) continue;
            var node = NodeModelUtils.findActualNodeFor(statement);
            var pos = NodeModelUtils.getLineAndColumn(parsed.getRootNode(), node.getOffset());
            findings.add(Map.of("line", pos.getLine(), "col", pos.getColumn(), "rule", "emptySessionStatement",
                "severity", "error", "message", "Лишняя точка с запятой вне процедуры или функции модуля сеанса"));
            if (findings.size() > MAX_LINT_FINDINGS) return;
        }
    }

    static void globalAssignments(String path, IParseResult parsed, List<Map<String, Object>> findings) {
        if (path == null || path.contains("/Forms/") || path.contains("/CommonForms/")
                || parsed.getRootASTElement() == null || findings.size() > MAX_LINT_FINDINGS) return;
        var locals = new IdentityHashMap<Block, Set<String>>();
        var objects = parsed.getRootASTElement().eAllContents();
        while (objects.hasNext()) {
            if (!(objects.next() instanceof SimpleStatement stmt) || stmt.getRight() == null
                    || !(stmt.getLeft() instanceof StaticFeatureAccess left)) continue;
            var node = NodeModelUtils.findActualNodeFor(left);
            String name = node.getText().strip().toLowerCase(Locale.ROOT);
            if (!GLOBALS.contains(name)) continue;
            boolean declared = false;
            for (var owner = stmt.eContainer(); owner != null; owner = owner.eContainer()) {
                if (owner instanceof Block block && locals.computeIfAbsent(block, BslLint::declaredNames).contains(name)) {
                    declared = true;
                    break;
                }
            }
            if (declared) continue;
            var pos = NodeModelUtils.getLineAndColumn(parsed.getRootNode(), node.getOffset());
            findings.add(Map.of("line", pos.getLine(), "col", pos.getColumn(), "rule", "globalContextAssignment",
                "severity", "warning", "message", "Присваивание имени глобального контекста: " + node.getText().strip()));
            if (findings.size() > MAX_LINT_FINDINGS) return;
        }
    }

    private static Set<String> declaredNames(Block block) {
        Set<String> names = new HashSet<>();
        for (var declaration : block.getDeclareStatements()) {
            for (var variable : declaration.getVariables()) names.add(variable.getName().toLowerCase(Locale.ROOT));
        }
        if (block instanceof Method method) {
            for (var parameter : method.getFormalParams()) names.add(parameter.getName().toLowerCase(Locale.ROOT));
        }
        return names;
    }

    static void queryAliases(String source, IParseResult parsed, List<Map<String, Object>> findings) {
        if (findings.size() > MAX_LINT_FINDINGS || !SELECT.matcher(source).find() || parsed.getRootASTElement() == null) return;
        var objects = parsed.getRootASTElement().eAllContents();
        while (objects.hasNext()) {
            if (!(objects.next() instanceof StringLiteral literal)) continue;
            if (literal.eContainer() instanceof BinaryExpression expr && expr.getOperation() == BinaryOperation.PLUS) continue;
            var provider = new DefaultStringLiteralTextProvider(literal);
            String query = provider.getText();
            if (!SELECT.matcher(query.stripLeading()).lookingAt()) continue;
            var aliases = RESERVED_ALIAS.matcher(BslMasker.mask(query));
            while (aliases.find()) {
                var location = provider.getLocation(aliases.start(1));
                if (location == null) continue;
                var node = NodeModelUtils.findActualNodeFor(literal);
                var pos = NodeModelUtils.getLineAndColumn(parsed.getRootNode(), node.getOffset() + location.getSecond());
                findings.add(Map.of("line", pos.getLine(), "col", pos.getColumn(), "rule", "queryAliasKeyword",
                    "severity", "warning", "message", "Ключевое слово запроса в имени псевдонима: " + aliases.group(1)));
                if (findings.size() > MAX_LINT_FINDINGS) return;
            }
        }
    }
}
