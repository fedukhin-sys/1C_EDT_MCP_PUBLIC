package ru.fedukhin.edt.mcp.tools.bslsem;

import java.io.BufferedReader;
import java.io.StringReader;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceProxyVisitor;
import org.eclipse.core.runtime.CoreException;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.SourceText;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;

public final class SearchCodeTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }
    private static final Pattern ENTITY = Pattern.compile("&(amp|lt|gt|quot|apos|#[0-9]+|#x[0-9A-Fa-f]+);");
    private static final Set<String> EXCLUDED = Set.of("bin", "target");
    @Override public String name() { return "search_code"; }
    @Override public String description() { return "Search lines in BSL, forms or DCS. Check complete before treating zero matches as final."; }
    @Override public Map<String,Object> inputSchema() {
        return Map.of("type","object","required",List.of("project","query"),"additionalProperties",false,"properties",Map.of(
            "project",Map.of("type","string","description","Open EDT project"),
            "query",Map.of("type","string","description","Case-insensitive search text or regular expression"),
            "regex",Map.of("type","boolean","description","Interpret query as a Java regular expression"),
            "scope",Map.of("type","string","enum",List.of("modules","dcs","forms","all"),"description","File types to search (default modules)"),
            "mode",Map.of("type","string","enum",List.of("full","count","files"),"description","Return matching lines, their count or unique file paths"),
            "limit",Map.of("type","integer","minimum",1,"maximum",500,"description","Maximum entries per page (default 100)"),
            "offset",Map.of("type","integer","minimum",0,"description","Number of matching entries to skip")));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        return search(SourceText.project(args.get("project")), args, new EditorBuffers(), Duration.ofSeconds(30));
    }

    public Map<String,Object> search(IProject project, Map<String,Object> args, EditorBuffers editors, Duration timeout)
            throws ToolException {
        return search(project, args, editors, timeout, Duration.ofMillis(300));
    }

    public Map<String,Object> search(IProject project, Map<String,Object> args, EditorBuffers editors,
            Duration timeout, Duration regexLineBudget) throws ToolException {
        if (!(args.get("query") instanceof String query) || query.isEmpty()) throw new ToolException("Укажите непустой query");
        var scope = (String)args.getOrDefault("scope","modules");
        var mode = (String)args.getOrDefault("mode","full");
        boolean regex = Boolean.TRUE.equals(args.get("regex"));
        Pattern pattern;
        try {
            pattern = Pattern.compile(query, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS | (regex ? 0 : Pattern.LITERAL));
        } catch (PatternSyntaxException e) {
            throw new ToolException("Ошибка регулярного выражения: " + e.getDescription());
        }
        var progress = new Progress(mode, ((Number)args.getOrDefault("offset",0)).longValue(),
            Math.min(500, ((Number)args.getOrDefault("limit",100)).intValue()));
        try {
            Bounded.call(() -> {
                var files = new ArrayList<IFile>();
                project.accept((IResourceProxyVisitor)proxy -> {
                    interrupted();
                    var name = proxy.getName();
                    if (proxy.getType() == IResource.PROJECT) return true;
                    if (name.startsWith(".") || proxy.isDerived()) return false;
                    if (proxy.getType() != IResource.FILE) return !EXCLUDED.contains(name.toLowerCase(Locale.ROOT));
                    if (inScope(name,scope)) files.add((IFile)proxy.requestResource());
                    return false;
                }, IResource.NONE);
                files.sort(Comparator.comparing(f -> f.getProjectRelativePath().toPortableString()));
                for (var file : files) {
                    interrupted();
                    String path = file.getProjectRelativePath().toPortableString();
                    try {
                        String text = SourceText.read(file, editors);
                        var xml = path.toLowerCase(Locale.ROOT).endsWith(".bsl") ? null : new XmlLines();
                        try (var lines = new BufferedReader(new StringReader(text))) {
                            String line;
                            int number = 0;
                            while ((line = lines.readLine()) != null) {
                                interrupted();
                                number++;
                                if (xml != null) line = xml.decode(line);
                                CharSequence input = regex ? new InterruptibleText(line, System.nanoTime() + regexLineBudget.toNanos()) : line;
                                boolean found;
                                try { found = pattern.matcher(input).find(); }
                                catch (RegexTimedOut e) {
                                    throw new RegexTimedOut(path + ", строка " + number);
                                }
                                if (found) {
                                    progress.match(path, number, line);
                                    if (mode.equals("files")) break;
                                }
                            }
                        }
                    } catch (ToolException e) {
                        progress.skip(path, e.getMessage());
                    } catch (StackOverflowError e) {
                        throw new ToolException("Регулярное выражение слишком сложно для строки файла " + path);
                    }
                }
                return null;
            }, Instant.now().plus(timeout), "search_code");
            return progress.result(true);
        } catch (Bounded.TimedOut | CancellationException e) {
            return progress.result(false);
        } catch (RegexTimedOut e) {
            throw new ToolException("Превышено время проверки строки регулярным выражением: " + e.getMessage());
        } catch (ToolException e) {
            throw e;
        } catch (CoreException e) {
            progress.skip(project.getName(), e.getStatus().getMessage());
            return progress.result(false);
        } catch (Exception e) {
            throw new ToolException("Ошибка поиска по проекту: " + e.getMessage(), e);
        }
    }

    private static boolean inScope(String name, String scope) {
        String lower = name.toLowerCase(Locale.ROOT);
        return (lower.endsWith(".bsl") && (scope.equals("modules") || scope.equals("all")))
            || (lower.endsWith(".dcs") && (scope.equals("dcs") || scope.equals("all")))
            || (lower.endsWith(".form") && (scope.equals("forms") || scope.equals("all")));
    }

    /** Экранированный перевод строки не сдвигает физические номера строк исходного XML. */
    private static final class XmlLines {
        private boolean inCdata;

        String decode(String line) {
            var out = new StringBuilder(line.length());
            int from = 0;
            var matcher = ENTITY.matcher(line);
            while (from < line.length()) {
                if (inCdata) {
                    int end = line.indexOf("]]>", from);
                    if (end < 0) return out.append(line, from, line.length()).toString();
                    out.append(line, from, end + 3);
                    from = end + 3;
                    inCdata = false;
                    continue;
                }
                int cdata = line.indexOf("<![CDATA[", from);
                int end = cdata < 0 ? line.length() : cdata;
                matcher.region(from, end);
                while (matcher.find()) {
                    interrupted();
                    out.append(line, from, matcher.start());
                    String entity = matcher.group(1);
                    String decoded = switch (entity) {
                        case "amp" -> "&";
                        case "lt" -> "<";
                        case "gt" -> ">";
                        case "quot" -> Character.toString(34);
                        case "apos" -> "'";
                        default -> numericEntity(entity, matcher.group());
                    };
                    out.append(decoded);
                    from = matcher.end();
                }
                out.append(line, from, end);
                from = end;
                if (cdata >= 0) {
                    out.append("<![CDATA[");
                    from += 9;
                    inCdata = true;
                }
            }
            return out.toString();
        }
    }
    private static String numericEntity(String entity, String literal) {
        try {
            boolean hex = entity.startsWith("#x");
            return Character.toString(Integer.parseInt(entity.substring(hex ? 2 : 1), hex ? 16 : 10));
        } catch (IllegalArgumentException e) { return literal; }
    }
    private static void interrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
    private static final class RegexTimedOut extends RuntimeException {
        private static final long serialVersionUID = 1L;
        RegexTimedOut(String message) { super(message); }
    }

    private record InterruptibleText(String value, long deadline) implements CharSequence {
        @Override public int length() { return value.length(); }
        @Override public char charAt(int at) {
            interrupted();
            if (System.nanoTime() - deadline >= 0) throw new RegexTimedOut(null);
            return value.charAt(at);
        }
        @Override public CharSequence subSequence(int start, int end) { return new InterruptibleText(value.substring(start,end), deadline); }
        @Override public String toString() { return value; }
    }
    private static final class Progress {
        final String mode;
        final long offset;
        final int limit;
        long total;
        final List<Object> matches = new ArrayList<>();
        final List<Map<String,String>> skipped = new ArrayList<>();
        Progress(String mode, long offset, int limit) { this.mode = mode; this.offset = offset; this.limit = limit; }
        synchronized void match(String path, int line, String text) {
            if (++total <= offset || matches.size() >= limit || mode.equals("count")) return;
            matches.add(mode.equals("files") ? path : Map.of("path",path,"line",line,"text",text));
        }
        synchronized void skip(String path, String why) { skipped.add(Map.of("path",path,"reason",why)); }
        synchronized Map<String,Object> result(boolean finished) {
            return Map.of("total",total,"matches",List.copyOf(matches),"complete",finished && skipped.isEmpty(),
                "skippedFiles",List.copyOf(skipped));
        }
    }
}
