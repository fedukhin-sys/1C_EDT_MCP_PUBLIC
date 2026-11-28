package ru.fedukhin.edt.mcp.tools.bslsem.internal;

import java.io.StringReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslAstReader;
import ru.fedukhin.edt.mcp.tools.bsl.internal.BslParseException;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

/** Извлекает текст из редактора, XML схемы или динамического списка, сохраняя исходную строку в BSL. */
public final class QueryInputs {
    public record Input(String text, int line, boolean complete) { }
    private QueryInputs() { }

    public static List<Input> read(IProject project, Map<String,Object> args) throws ToolException {
        var selectors = List.of("query","path","form","dcs").stream().filter(args::containsKey).toList();
        if (selectors.size() != 1) throw new ToolException("Укажите один источник: query, path+method, form+attribute или dcs+dataset");
        String source = selectors.get(0);
        for (var pair : Map.of("method","path","attribute","form","dataset","dcs").entrySet()) {
            if (args.containsKey(pair.getKey()) != source.equals(pair.getValue())) {
                throw new ToolException("Параметр " + pair.getKey() + " указывается вместе с " + pair.getValue());
            }
        }
        String value = required(args,source);
        if ("query".equals(source)) return List.of(new Input(value,1,true));
        String extension = switch (source) { case "path" -> ".bsl"; case "form" -> ".form"; default -> ".dcs"; };
        var file = SourceText.file(project, value, extension);
        String text = SourceText.read(file, new EditorBuffers());
        if ("path".equals(source)) return module(text, required(args,"method"));
        boolean form = "form".equals(source);
        return List.of(new Input(xml(text, required(args,form ? "attribute" : "dataset"), form), 1, true));
    }

    private static String required(Map<String,Object> args, String name) throws ToolException {
        if (!(args.get(name) instanceof String value) || value.isBlank()) throw new ToolException("Укажите " + name);
        return value;
    }
    public static List<Input> module(String source, String method) throws ToolException {
        String normalized = source.replace("\r\n","\n").replace('\r','\n');
        try {
            var methods = BslAstReader.parseText(normalized).stream().filter(m -> m.name().equalsIgnoreCase(method)).toList();
            if (methods.size() != 1) throw new ToolException("Найдено методов с именем " + method + ": " + methods.size());
            var span = methods.get(0);
            String body = normalized.substring(span.offset(), span.offset()+span.length());
            var inputs = new ArrayList<Input>();
            for (var candidate : QueryLiterals.extract(body)) {
                inputs.add(new Input(candidate.text, span.lineStart()+candidate.line-1, candidate.complete));
            }
            if (inputs.isEmpty()) throw new ToolException("В методе " + method + " не найден многострочный литерал запроса");
            return inputs;
        } catch (BslParseException e) {
            throw new ToolException("Не удалось определить границы метода BSL", e);
        }
    }
    public static String xml(String source, String name, boolean form) throws ToolException {
        try {
            var doc = XmlFiles.read(new StringReader(source));
            var matches = new ArrayList<String>();
            var candidates = new java.util.ArrayDeque<>(children(doc.getDocumentElement(), form ? "attributes" : "dataSet"));
            while (!candidates.isEmpty()) {
                var child = candidates.removeFirst();
                if (!form) candidates.addAll(children(child,"dataSet"));
                if (!children(child,"name").stream().anyMatch(n -> name.equalsIgnoreCase(n.getTextContent().strip()))) continue;
                var parents = form ? children(child,"extInfo") : List.of(child);
                for (var parent : parents) for (var query : children(parent,form ? "queryText" : "query")) {
                    if (!query.getTextContent().isBlank()) matches.add(query.getTextContent());
                }
            }
            if (matches.size() != 1) throw new ToolException("Для " + name + " найдено текстов запроса: " + matches.size());
            return matches.get(0);
        } catch (IOException e) { throw new ToolException("Не удалось прочитать XML источника запроса", e); }
    }
    private static List<Element> children(Element parent, String tag) {
        var result = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element el && tag.equals(el.getLocalName())) result.add(el);
        }
        return result;
    }
}
