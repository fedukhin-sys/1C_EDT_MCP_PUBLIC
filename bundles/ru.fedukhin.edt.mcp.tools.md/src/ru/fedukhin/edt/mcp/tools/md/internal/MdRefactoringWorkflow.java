package ru.fedukhin.edt.mcp.tools.md.internal;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/** Предпросмотр и одноразовое подтверждение связаны с UUID и показанными клиенту изменениями. */
@Singleton
public class MdRefactoringWorkflow {
    public record ProjectIdentity(String directory, String branch) {}
    public record Preview(MdRefactoringRequest request, UUID uuid, Map<String, ProjectIdentity> roots, String source, MdRefactoringFiles.Snapshot targetFiles, java.util.Set<String> globalMethods,
            List<String> items, List<String> problems, MdRefactoringTextAudit.Result text) {
        boolean applicable() { return problems.isEmpty() && text.complete(); }
    }

    public interface Backend {
        Preview preview(MdRefactoringRequest request) throws ToolException;
        void apply(Preview expected, JobContext context) throws Exception;
    }

    private final Backend backend;
    private final Map<String, Preview> previews = new LinkedHashMap<>();

    private final Map<String, String> applyingProjects = new LinkedHashMap<>();

    @Inject public MdRefactoringWorkflow() { this(optionalNative(Native::open)); }
    public MdRefactoringWorkflow(Backend backend) { this.backend = backend; }

    private static final class Native {
        static Backend open() throws ToolException { return new EdtMdRefactoring(); }
    }

    @FunctionalInterface public interface BackendFactory {
        Backend open() throws ToolException;
    }

    /** Типы опциональных бандлов разрешаются только при вызове инструмента. */
    public static Backend optionalNative(BackendFactory factory) {
        return new Backend() {
            @Override public Preview preview(MdRefactoringRequest request) throws ToolException {
                try { return factory.open().preview(request); }
                catch (LinkageError e) { throw unsupported(e); }
            }
            @Override public void apply(Preview expected, JobContext context) throws Exception {
                try { factory.open().apply(expected, context); }
                catch (LinkageError e) { throw unsupported(e); }
            }
            private ToolException unsupported(LinkageError cause) {
                return new ToolException("Сервис рефакторинга недоступен в этой версии EDT", cause);
            }
        };
    }

    public Object run(String tool, MdRefactoringRequest request, Map<String, Object> args) throws ToolException {
        Object dryRun = args.getOrDefault("dryRun", false);
        if (!(dryRun instanceof Boolean previewOnly)) throw new ToolException("dryRun должен быть логическим");
        if (previewOnly) {
            Preview preview = backend.preview(request);
            var out = new LinkedHashMap<String, Object>();
            out.put("dryRun", true);
            out.put("fqn", request.fqn());
            if (request.rename()) out.put("newFqn", request.newFqn());
            out.put("projects", preview.roots().keySet().stream().sorted().toList());
            out.put("items", preview.items());
            out.put("problems", preview.problems());
            out.put("textAudit", preview.text());
            out.put("canApply", preview.applicable());
            if (preview.applicable()) out.put("previewToken", remember(preview));
            return out;
        }
        Duration wait = JobAnswers.waitArg(args.get("waitSeconds"));
        Object supplied = args.get("previewToken");
        if (!(supplied instanceof String token)) throw new ToolException("Сначала вызовите инструмент с dryRun=true и передайте его previewToken");
        Preview expected = reserve(request, token);
        ru.fedukhin.edt.mcp.core.jobs.McpJob job;
        try {
            job = McpJobs.get().start(tool, request.fqn(), Duration.ofSeconds(420),
                    ctx -> backend.apply(expected, ctx), () -> release(expected, token));
        } catch (RuntimeException | Error e) {
            release(expected, token);
            throw e;
        }
        return JobAnswers.answer(new McpJobs.Launch(job, false),
                Map.of("fqn", request.fqn(), "outcome", "unknown"), wait,
                result -> "unknown".equals(result.get("outcome")) || "verified".equals(result.get("outcome")));
    }

    private synchronized String remember(Preview preview) {
        if (previews.size() >= 64) previews.remove(previews.keySet().iterator().next());
        String token = UUID.randomUUID().toString();
        previews.put(token, preview);
        return token;
    }

    private synchronized Preview reserve(MdRefactoringRequest request, String token) throws ToolException {
        Preview preview = previews.get(token);
        if (preview == null || !request.equals(preview.request())) {
            throw new ToolException("Сначала вызовите этот инструмент с dryRun=true, затем передайте его previewToken с теми же параметрами");
        }
        for (String name : preview.roots().keySet()) {
            if (applyingProjects.containsKey(name)) {
                throw new ToolException("В проекте " + name + " уже выполняется рефакторинг. Дождитесь итога через get_job_status");
            }
        }
        previews.remove(token);
        preview.roots().keySet().forEach(name -> applyingProjects.put(name, token));
        return preview;
    }

    private synchronized void release(Preview preview, String token) {
        preview.roots().keySet().forEach(name -> applyingProjects.remove(name, token));
    }
}
