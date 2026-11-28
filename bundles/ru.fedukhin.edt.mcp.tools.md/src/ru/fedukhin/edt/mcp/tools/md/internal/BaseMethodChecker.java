package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.BslLint;

/** Сверка перехвата с сохранённым текстом родительской конфигурации. */
public final class BaseMethodChecker {
    private BaseMethodChecker() {}

    private static final Set<String> INTERCEPTIONS = Set.of("перед", "после", "вместо", "изменениеиконтроль",
            "before", "after", "around", "changeandvalidate");

    public static String prepare(String base, String source, boolean generate, String insertion, boolean forbidAround)
            throws ToolException {
        var methods = methods(source);
        List<Method> originals = null;
        String result = source;
        boolean found = false;
        for (Method override : methods) {
            for (var pragma : override.getPragmas()) {
                String kind = pragma.getSymbol().toLowerCase(Locale.ROOT);
                if (!INTERCEPTIONS.contains(kind)) continue;
                String name = pragma.value();
                if (name == null || name.isBlank()) throw new ToolException("В аннотации не задано имя базового метода.");
                if (forbidAround && (kind.equals("вместо") || kind.equals("around")))
                    throw new ToolException("Аннотация &Вместо запрещена настройкой EDT.");
                if (base == null) throw new ToolException("Для проверки " + name + " нужен модуль основной конфигурации.");
                if (originals == null) originals = methods(base);
                List<Method> matches = originals.stream().filter(m -> name.equalsIgnoreCase(m.getName())).toList();
                if (matches.size() != 1) throw new ToolException("Базовый метод " + name
                        + (matches.isEmpty() ? " не найден." : " определён в нескольких ветвях препроцессора."));
                Method original = matches.get(0);
                if (generate) {
                    if (found || methods.size() != 1 || !(kind.equals("изменениеиконтроль") || kind.equals("changeandvalidate")))
                        throw new ToolException("Для generateFromBase нужен один метод с &ИзменениеИКонтроль.");
                    if (!override.getStatements().isEmpty() || !override.getDeclareStatements().isEmpty())
                        throw new ToolException("Передайте пустой метод-шаблон и код добавления в insertion.");
                    result = generate(base, original, source, override, insertion);
                } else {
                    var error = check(original, kind, override);
                    if (error.isPresent()) throw new ToolException(name + ": " + error.get());
                }
                found = true;
            }
        }
        if (generate && !found) throw new ToolException("В шаблоне отсутствует &ИзменениеИКонтроль.");
        if (generate) methods(result);
        return result;
    }

    public static Optional<String> check(Method base, String annotation, Method override) {
        boolean function = base instanceof Function;
        if (function != (override instanceof Function)) return Optional.of("Вид метода отличается от основы.");
        if (function && List.of("перед","после","before","after").contains(annotation))
            return Optional.of("Перехват функции требует &Вместо или &ИзменениеИКонтроль.");
        if (base.getFormalParams().size() != override.getFormalParams().size())
            return Optional.of("Число параметров отличается от основы (ожидается " + base.getFormalParams().size() + ").");
        for (int i = 0; i < base.getFormalParams().size(); i++) {
            if (base.getFormalParams().get(i).isByValue() != override.getFormalParams().get(i).isByValue())
                return Optional.of("Способ передачи параметра " + (i + 1) + " отличается от основы.");
        }
        return Optional.empty();
    }

    public static boolean alreadyDeclared(String existing, String template) throws ToolException {
        if (existing.isBlank()) return false;
        String name = methods(template).get(0).getName();
        return methods(existing).stream().anyMatch(m -> name.equalsIgnoreCase(m.getName()));
    }

    static List<Method> methods(String text) throws ToolException {
        var parsed = BslLint.parseModule(text.startsWith("\uFEFF") ? " " + text.substring(1) : text);
        for (var node : parsed.getSyntaxErrors()) {
            throw new ToolException("Ошибка синтаксиса BSL при сверке метода, строка " + node.getStartLine()
                    + ": " + node.getSyntaxErrorMessage().getMessage());
        }
        if (!(parsed.getRootASTElement() instanceof Module module))
            throw new ToolException("Парсер BSL не вернул модуль для сверки метода.");
        return module.allMethods();
    }

    static List<ILeafNode> declaration(Method method) {
        List<ILeafNode> leaves = new ArrayList<>();
        boolean started = false;
        for (var leaf : NodeModelUtils.getNode(method).getLeafNodes()) {
            if (leaf.isHidden()) continue;
            if (!started) started = switch (leaf.getText().toLowerCase(Locale.ROOT)) {
                case "асинх", "async", "процедура", "procedure", "функция", "function" -> true;
                default -> false;
            };
            if (started) leaves.add(leaf);
        }
        return leaves;
    }

    private static String generate(String base, Method original, String source, Method override, String insertion)
            throws ToolException {
        var originalTokens = declaration(original);
        var targetTokens = declaration(override);
        if (originalTokens.isEmpty() || targetTokens.isEmpty()) throw new ToolException("Нет текста объявления метода.");
        var first = originalTokens.get(0);
        var name = originalTokens.stream().filter(t -> t.getText().equalsIgnoreCase(original.getName()))
                .findFirst().orElseThrow();
        var end = originalTokens.get(originalTokens.size() - 1);
        String newline = base.contains("\r\n") ? "\r\n" : "\n";
        String added = insertion.isBlank() ? "" : "#Вставка" + newline + insertion.stripTrailing() + newline
                + "#КонецВставки" + newline;
        int endLine = base.lastIndexOf('\n', end.getOffset() - 1) + 1;
        if (endLine < name.getEndOffset() || !base.substring(endLine, end.getOffset()).isBlank()) {
            endLine = end.getOffset();
            if (!added.isEmpty()) added = newline + added;
        }
        String context = "";
        for (var directive : original.getPragmas()) {
            String required = contextKind(directive.getSymbol());
            if (required.isEmpty()) continue;
            var specified = override.getPragmas().stream().map(p -> contextKind(p.getSymbol()))
                    .filter(k -> !k.isEmpty()).toList();
            if (specified.isEmpty()) context = "&" + directive.getSymbol() + newline;
            else if (!specified.equals(List.of(required))) {
                throw new ToolException("Директива компиляции шаблона отличается от основы.");
            }
        }
        return source.substring(0, targetTokens.get(0).getOffset()) + context
                + base.substring(first.getOffset(), name.getOffset()) + override.getName()
                + base.substring(name.getEndOffset(), endLine) + added + base.substring(endLine, end.getEndOffset())
                + source.substring(targetTokens.get(targetTokens.size() - 1).getEndOffset());
    }

    private static String contextKind(String symbol) {
        return switch (symbol.toLowerCase(Locale.ROOT)) {
            case "наклиенте", "atclient" -> "client";
            case "насервере", "atserver" -> "server";
            case "насерверебезконтекста", "atservernocontext" -> "serverNoContext";
            case "наклиентенасервере", "atclientatserver" -> "clientServer";
            case "наклиентенасерверебезконтекста", "atclientatservernocontext" -> "clientServerNoContext";
            default -> "";
        };
    }
}
