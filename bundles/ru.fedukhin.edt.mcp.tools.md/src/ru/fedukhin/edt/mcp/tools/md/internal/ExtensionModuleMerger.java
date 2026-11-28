package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.IfPreprocessor;
import com._1c.g5.v8.dt.bsl.model.PreprocessorConditional;
import com._1c.g5.v8.dt.bsl.model.PreprocessorIfConditional;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import java.util.Locale;
import java.util.Objects;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Добавляет перехват либо объединяет тела двух объявлений одного обработчика. */
public final class ExtensionModuleMerger {
    private ExtensionModuleMerger() { }

    public enum Action { APPENDED, MERGED }
    public record Result(String text, Action action, String procName) { }

    public static Result merge(String existing, String source) throws ToolException {
        String before = existing == null ? "" : existing.stripTrailing();
        if (source == null || source.isEmpty()) return new Result(before, Action.APPENDED, null);
        List<Method> incoming = BaseMethodChecker.methods(source);
        List<Method> current = before.isEmpty() ? List.of() : BaseMethodChecker.methods(before);
        String name = incoming.isEmpty() ? null : incoming.get(0).getName();
        for (Method method : incoming) {
            var same = current.stream().filter(m -> method.getName().equalsIgnoreCase(m.getName())).toList();
            if (same.isEmpty()) continue;
            if (incoming.size() != 1 || same.size() != 1 || !compatible(same.get(0), method)) {
                throw new ToolException("Нельзя объединить разные объявления обработчика " + method.getName());
            }
            var tokens = BaseMethodChecker.declaration(method);
            int close = 0;
            while (close < tokens.size() && !")".equals(tokens.get(close).getText())) close++;
            if (close + 1 >= tokens.size()) throw new ToolException("Отсутствует конец объявления " + name);
            String next = tokens.get(close + 1).getText();
            if ("Экспорт".equalsIgnoreCase(next) || "Export".equalsIgnoreCase(next)) close++;
            String body = source.substring(tokens.get(close).getEndOffset(), tokens.get(tokens.size() - 1).getOffset()).stripTrailing();
            var old = BaseMethodChecker.declaration(same.get(0));
            int at = old.get(old.size() - 1).getOffset();
            String newline = before.contains("\r\n") ? "\r\n" : "\n";
            String result = body.isBlank() ? before : before.substring(0, at) + newline
                    + "\t// --- merged from MCP add_extension_method_override ---" + newline + body + newline
                    + before.substring(at);
            BaseMethodChecker.methods(result);
            return new Result(result + newline, Action.MERGED, name);
        }
        String result = before.isEmpty() ? source : before + "\n\n" + source;
        BaseMethodChecker.methods(result);
        return new Result(result.endsWith("\n") ? result : result + "\n", Action.APPENDED, name);
    }

    /** Для #ИначеЕсли и #Иначе существенны также условия всех предыдущих ветвей. */
    private static List<List<String>> guards(Method method) {
        var result = new ArrayList<List<String>>();
        for (var node = method.eContainer(); node != null; node = node.eContainer()) {
            if (!(node instanceof PreprocessorConditional) || !(node.eContainer() instanceof IfPreprocessor owner)) continue;
            var conditions = new ArrayList<String>();
            var branches = new ArrayList<PreprocessorIfConditional>();
            branches.add(owner.getIfPart());
            branches.addAll(owner.getElsIfParts());
            for (var branch : branches) {
                StringBuilder text = new StringBuilder(branch == node ? "+" : "-");
                for (var token : NodeModelUtils.getNode(branch.getPredicate()).getLeafNodes()) {
                    if (!token.isHidden()) text.append(' ').append(token.getText().toLowerCase(Locale.ROOT));
                }
                conditions.add(text.toString());
                if (branch == node) break;
            }
            result.add(conditions);
        }
        return result;
    }

    private static boolean compatible(Method old, Method incoming) {
        if ((old instanceof Function) != (incoming instanceof Function) || old.isAsync() != incoming.isAsync()
                || old.getFormalParams().size() != incoming.getFormalParams().size()
                || !guards(old).equals(guards(incoming))
                || old.getPragmas().size() != incoming.getPragmas().size()) return false;
        for (int i = 0; i < old.getPragmas().size(); i++) {
            var left = old.getPragmas().get(i);
            var right = incoming.getPragmas().get(i);
            String kind = left.getSymbol().toLowerCase(Locale.ROOT);
            if (kind.equals("изменениеиконтроль") || kind.equals("changeandvalidate")
                    || !kind.equalsIgnoreCase(right.getSymbol())
                    || !Objects.toString(left.value(), "").equalsIgnoreCase(Objects.toString(right.value(), ""))) return false;
        }
        for (int i = 0; i < old.getFormalParams().size(); i++) {
            var left = old.getFormalParams().get(i);
            var right = incoming.getFormalParams().get(i);
            if (!left.getName().equalsIgnoreCase(right.getName()) || left.isByValue() != right.isByValue()) return false;
        }
        return true;
    }
}
