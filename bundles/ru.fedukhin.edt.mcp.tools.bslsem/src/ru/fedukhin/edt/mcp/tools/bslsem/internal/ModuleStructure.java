package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import com._1c.g5.v8.dt.bsl.model.Module;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslMasker;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslParseException;

/** Строки заголовков берутся по видимым токенам, включая модули с комментариями и директивами. */
public final class ModuleStructure {
    private static final Pattern REGION = Pattern.compile("(?iU)^#\\s*(область|region)\\s+([\\p{L}\\p{N}_]+)");
    private static final Pattern END_REGION = Pattern.compile("(?iU)^#\\s*(конецобласти|endregion)\\b");
    private static final Pattern VAR = Pattern.compile("(?imU)^[\\t ]*(?:перем|var)\\b\\s+([^;]+);");
    private static final Pattern IDENTIFIER = Pattern.compile("(?U)^\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\b");
    private static final Set<String> CONTEXTS = Set.of("наклиенте", "насервере", "насерверебезконтекста",
        "наклиентенасервере", "наклиентенасерверебезконтекста", "atclient", "atserver", "atservernocontext",
        "atclientatserver", "atclientatservernocontext");
    private record Method(String name, boolean exported, boolean async, int start, int end) { }
    private static final class Region {
        final String name;
        final int start;
        final String parent;
        Integer end;
        Region(String name, int start, String parent) { this.name = name; this.start = start; this.parent = parent; }
        Map<String,Object> asMap() {
            var row = new LinkedHashMap<String,Object>();
            row.put("name", name); row.put("startLine", start); row.put("endLine", end); row.put("parent", parent);
            return row;
        }
    }
    private ModuleStructure() { }

    public static Map<String,Object> describe(String text, Module module) throws ToolException {
        // Унифицируем окончания строк также для старых файлов с одиночным CR.
        String normalized = text.replace("\r\n","\n").replace('\r','\n');
        String masked = BslMasker.mask(normalized);
        String[] lines = normalized.split("\n",-1);
        String[] code = masked.split("\n",-1);
        var signatures = module == null ? fallback(normalized, code) : ast(module);
        signatures.sort(Comparator.comparingInt(Method::start));
        var atLine = new HashMap<Integer,Method>();
        for (var method : signatures) atLine.put(method.start(), method);
        var regions = new ArrayList<Region>();
        var stack = new ArrayDeque<Region>();
        var annotations = new ArrayList<String>();
        var methods = new ArrayList<Map<String,Object>>();
        for (int i = 0; i < code.length; i++) {
            String line = code[i].strip();
            if (line.isEmpty()) continue;
            var region = REGION.matcher(line);
            if (region.find()) {
                var item = new Region(region.group(2), i + 1, stack.isEmpty() ? null : stack.peek().name);
                regions.add(item); stack.push(item);
            } else if (END_REGION.matcher(line).find() && !stack.isEmpty()) {
                stack.pop().end = i + 1;
            }
            if (line.startsWith("&")) {
                // Маска сохраняет смещения, но скрывает также кавычки аргументов аннотации.
                String original = lines[i].strip();
                annotations.add(original);
                continue;
            }
            var method = atLine.get(i + 1);
            if (method != null) {
                var row = new LinkedHashMap<String,Object>();
                row.put("name",method.name()); row.put("export",method.exported()); row.put("async",method.async());
                row.put("startLine",method.start()); row.put("endLine",method.end());
                row.put("annotations",List.copyOf(annotations));
                row.put("context",context(annotations));
                row.put("region",stack.isEmpty() ? null : stack.peek().name);
                methods.add(row);
            }
            annotations.clear();
        }
        return Map.of("source",module == null ? "regex" : "ast","methods",methods,
            "regions",regions.stream().map(Region::asMap).toList(),"variables",variables(masked, signatures));
    }
    private static String context(List<String> annotations) {
        for (String item : annotations) {
            var ident = IDENTIFIER.matcher(item.substring(1));
            if (ident.find() && CONTEXTS.contains(ident.group(1).toLowerCase(Locale.ROOT))) return ident.group(1);
        }
        return null;
    }
    private static List<Method> ast(Module module) {
        var methods = new ArrayList<Method>();
        for (var method : module.allMethods()) {
            var node = NodeModelUtils.findActualNodeFor(method);
            if (node == null) continue;
            int start = -1, end = -1;
            for (var leaf : node.getLeafNodes()) {
                if (leaf.isHidden()) continue;
                String word = leaf.getText().toLowerCase(Locale.ROOT);
                if (start < 0 && (word.equals("procedure") || word.equals("function")
                        || word.equals("процедура") || word.equals("функция") || word.equals("async") || word.equals("асинх"))) {
                    start = leaf.getStartLine();
                }
                end = leaf.getEndLine();
            }
            if (start > 0) methods.add(new Method(method.getName(), method.isExport(), method.isAsync(), start, end));
        }
        return methods;
    }
    private static List<Method> fallback(String text, String[] code) throws ToolException {
        var methods = new ArrayList<Method>();
        try {
            for (var method : BslAstReader.parseText(text)) {
                String header = code[method.lineStart() - 1].stripLeading().toLowerCase(Locale.ROOT);
                methods.add(new Method(method.name(), method.export(), header.startsWith("асинх") || header.startsWith("async"),
                    method.lineStart(), method.lineEnd()));
            }
        } catch (BslParseException e) { throw new ToolException("Не удалось разобрать объявления BSL: " + e.getMessage(), e); }
        return methods;
    }
    private static List<Map<String,Object>> variables(String masked, List<Method> methods) {
        var vars = new ArrayList<Map<String,Object>>();
        var declarations = VAR.matcher(masked);
        int line = 1, pos = 0, method = 0;
        while (declarations.find()) {
            while (pos < declarations.start()) if (masked.charAt(pos++) == '\n') line++;
            while (method < methods.size() && line > methods.get(method).end()) method++;
            if (method < methods.size() && line >= methods.get(method).start()) continue;
            for (var token : declarations.group(1).split(",")) {
                var id = IDENTIFIER.matcher(token);
                if (id.find()) vars.add(Map.of("name", id.group(1), "line", line));
            }
        }
        return vars;
    }
}
