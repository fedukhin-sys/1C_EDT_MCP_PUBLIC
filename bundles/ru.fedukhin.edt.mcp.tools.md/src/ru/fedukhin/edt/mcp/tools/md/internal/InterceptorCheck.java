package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.dt.bsl.model.Method;
import java.util.ArrayList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.eclipse.xtext.nodemodel.ILeafNode;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Читает реальные аннотации BSL. Совпадения внутри строк и комментариев модель не возвращает. */
public final class InterceptorCheck {
    private static final Set<String> KINDS = Set.of("перед","после","вместо","изменениеиконтроль",
            "before","after","around","changeandvalidate");
    private static final Pattern ANNOTATION = Pattern.compile(
            "(?imU)^\\h*&(?:перед|после|вместо|изменениеиконтроль|before|after|around|changeandvalidate)\\b");
    private InterceptorCheck() { }

    // Пробел сохраняет смещения узлов AST относительно файла с BOM.
    private static String withoutBom(String source) {
        return source.startsWith("\uFEFF") ? " " + source.substring(1) : source;
    }

    static boolean hasCandidate(String source) { return ANNOTATION.matcher(withoutBom(source)).find(); }

    public static Map<String,Object> project(Path extension,Path base) throws ToolException {
        var rows = new ArrayList<Map<String,Object>>();
        var counts = new java.util.TreeMap<String,Integer>();
        var problems = new ArrayList<Map<String,Object>>();
        var errors = new ArrayList<Map<String,Object>>();
        int total = 0, failedModules = 0;
        var syntaxWarnings = new ArrayList<Map<String,Object>>();
        AdoptedObjectReader objects = base == null ? null : AdoptedObjectReader.read(extension,base);
        for (Path file : AdoptedObjectReader.files(extension,".bsl")) {
            Path path = extension.relativize(file);
            try {
                String text = Files.readString(file);
                if (!hasCandidate(text)) continue;
                Path relative = objects == null ? null : objects.baseModule(path);
                Path original = relative == null ? null : base.resolve(relative);
                String source = original != null && Files.isRegularFile(original) ? Files.readString(original) : null;
                var warnings = new ArrayList<String>();
                var entries = inspect(text,source,warnings);
                if (!warnings.isEmpty() && syntaxWarnings.size() < AdoptedObjectReader.LIMIT)
                    syntaxWarnings.add(Map.of("path",AdoptedObjectReader.portable(path),"diagnostics",warnings));
                for (var row : entries) {
                    if (base != null && source == null) row.put("status","sourceGone");
                    row.put("path",AdoptedObjectReader.portable(path));
                    String status = (String)row.get("status");
                    counts.merge(status,1,Integer::sum);
                    var list = "inSync".equals(status) || "notValidated".equals(status) ? rows : problems;
                    if (list.size() < AdoptedObjectReader.LIMIT) list.add(row);
                    total++;
                }
            } catch (IOException | ToolException e) {
                failedModules++;
                if (errors.size() < AdoptedObjectReader.LIMIT)
                    errors.add(Map.of("path",AdoptedObjectReader.portable(path),"reason",e.getMessage()));
            }
        }
        problems.addAll(rows.subList(0,Math.min(rows.size(),AdoptedObjectReader.LIMIT - problems.size())));
        return Map.of("validated",base != null && failedModules == 0 && syntaxWarnings.isEmpty(),"interceptors",problems,"counts",counts,"total",total,
                "failedModules",failedModules,"errors",errors,"syntaxWarnings",syntaxWarnings,
                "truncated",total > AdoptedObjectReader.LIMIT || failedModules > errors.size(),"note",AdoptedObjectReader.NOTE);
    }

    public static List<Map<String,Object>> inspect(String copy,String base) throws ToolException {
        return inspect(copy,base,new ArrayList<>());
    }

    private static List<Map<String,Object>> inspect(String copy,String base,List<String> warnings) throws ToolException {
        var result = new ArrayList<Map<String,Object>>();
        List<Method> originals = null;
        for (Method method : methods(copy,"extension",warnings)) {
            for (var annotation : method.getPragmas()) {
                String kind = annotation.getSymbol().toLowerCase(Locale.ROOT);
                if (!KINDS.contains(kind)) continue;
                String target = annotation.value();
                if (target == null) throw new ToolException("В аннотации отсутствует имя метода основы");
                var row = new LinkedHashMap<String,Object>();
                row.put("method",method.getName());
                row.put("target",target);
                row.put("annotation",annotation.getSymbol());
                row.put("parameters",method.getFormalParams().size());
                row.put("status","notValidated");
                if (base != null) {
                    if (originals == null) originals = methods(base,"base",warnings);
                    var matches = originals.stream().filter(m -> target.equalsIgnoreCase(m.getName())).toList();
                    if (matches.isEmpty()) row.put("status","sourceGone");
                    else if (matches.size() != 1) row.put("status","ambiguous");
                    else {
                        var original = matches.get(0);
                        var conflict = BaseMethodChecker.check(original,kind,method);
                        if (conflict.isPresent() || method.isExport() && !original.isExport()) {
                            row.put("status","signatureConflict");
                            row.put("reason",conflict.orElse("Метод основы утратил Экспорт."));
                        } else if (("изменениеиконтроль".equals(kind) || "changeandvalidate".equals(kind))
                                && !controlledBody(copy,method).equals(controlledBody(base,original))) {
                            row.put("status","textConflict");
                        } else row.put("status","inSync");
                    }
                }
                result.add(row);
            }
        }
        return result;
    }

    private static List<Method> methods(String text,String side,List<String> warnings) throws ToolException {
        var parsed = ru.fedukhin.edt.mcp.tools.quality.internal.BslLint.parseModule(
                withoutBom(text));
        if (!(parsed.getRootASTElement() instanceof com._1c.g5.v8.dt.bsl.model.Module module))
            throw new ToolException("AST BSL не содержит модуль: " + side);
        var diagnostics = new ArrayList<org.eclipse.xtext.nodemodel.INode>();
        parsed.getSyntaxErrors().forEach(diagnostics::add);
        if (!diagnostics.isEmpty()) {
            warnings.add(side + ": диагностик " + diagnostics.size() + ", первая на строке " + diagnostics.get(0).getStartLine());
            for (Method method : module.allMethods()) {
                var tokens = BaseMethodChecker.declaration(method);
                if (tokens.isEmpty()) throw new ToolException("AST не содержит объявления метода: " + side);
                int start = org.eclipse.xtext.nodemodel.util.NodeModelUtils.getNode(method).getOffset();
                int end = headerEnd(tokens,method);
                if (diagnostics.stream().anyMatch(error -> error.getOffset() >= start && error.getOffset() < end))
                    throw new ToolException("Ошибка в объявлении " + method.getName() + ": " + side);
            }
        }
        return module.allMethods();
    }

    private static String controlledBody(String text,Method method) throws ToolException {
        List<ILeafNode> tokens = BaseMethodChecker.declaration(method);
        int start = headerEnd(tokens,method);
        if (!Set.of("конецпроцедуры","конецфункции","endprocedure","endfunction").contains(
                tokens.get(tokens.size()-1).getText().toLowerCase(Locale.ROOT)))
            throw new ToolException("AST не определил конец метода " + method.getName());
        String body = text.substring(start,tokens.get(tokens.size()-1).getOffset());
        var original = new ArrayList<String>();
        boolean insertion = false;
        for (String line : body.split("\\R",-1)) {
            String directive = line.strip().split("[ /\\t]",2)[0].toLowerCase(Locale.ROOT);
            switch (directive) {
                case "#вставка", "#insert" -> insertion = true;
                case "#конецвставки", "#endinsert" -> insertion = false;
                case "#удаление", "#конецудаления", "#delete", "#enddelete" -> { }
                default -> { if (!insertion) original.add(line.stripTrailing()); }
            }
        }
        return String.join("\n",original).strip();
    }
    private static int headerEnd(List<ILeafNode> tokens,Method method) throws ToolException {
        int depth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            String value = tokens.get(i).getText();
            if ("(".equals(value)) depth++;
            if (")".equals(value) && --depth == 0) {
                if (i + 1 < tokens.size() && Set.of("экспорт","export").contains(
                        tokens.get(i+1).getText().toLowerCase(Locale.ROOT))) i++;
                return tokens.get(i).getEndOffset();
            }
        }
        throw new ToolException("Не удалось определить конец заголовка метода " + method.getName());
    }
}
