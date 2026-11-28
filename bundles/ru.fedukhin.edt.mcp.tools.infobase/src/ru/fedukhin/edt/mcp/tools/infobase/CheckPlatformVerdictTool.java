package ru.fedukhin.edt.mcp.tools.infobase;

import jakarta.inject.Inject;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.jobs.JobAnswers;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;
import ru.fedukhin.edt.mcp.core.privacy.IPrivacyFilter;
import ru.fedukhin.edt.mcp.tools.infobase.internal.PlatformVerdict;
import ru.fedukhin.edt.mcp.tools.infobase.internal.RuntimeCli;

public final class CheckPlatformVerdictTool implements IMcpTool {
    private final RuntimeCli cli;
    @Inject public CheckPlatformVerdictTool(RuntimeCli cli) { this.cli = cli; }
    @Override public String name() { return "check_platform_verdict"; }
    @Override public boolean destructive() { return false; }
    @Override public boolean returnsInfobaseData() { return true; }
    @Override public String description() { return "Ask the platform to check a .cfe against a .cf in a temporary file infobase."; }
    @Override public Map<String,Object> inputSchema() {
        return Map.of("type","object","additionalProperties",false,"required",List.of("configurationFile","extensionFile","platform"),
                "properties",Map.of("configurationFile",Map.of("type","string","description","Absolute .cf path"),
                        "extensionFile",Map.of("type","string","description","Absolute .cfe path"),
                        "platform",Map.of("type","string","description","One installed platform version"),
                        "waitSeconds",JobAnswers.waitProperty()));
    }
    @Override public Object call(Map<String,Object> args) throws ToolException {
        Path cf = PlatformVerdict.input(args.get("configurationFile"),".cf");
        Path cfe = PlatformVerdict.input(args.get("extensionFile"),".cfe");
        String version = PlatformVerdict.version(args.get("platform"));
        var wait = JobAnswers.waitArg(args.get("waitSeconds"),0);
        var privacy = McpCorePlugin.getPlugin().getInjector().getInstance(IPrivacyFilter.class);
        String unavailable = privacy.unavailableReason(null);
        if (unavailable != null) throw new ToolException(unavailable);
        Path parent = Path.of(System.getProperty("edt.mcp.verdict.directory",McpHome.root().resolve("tmp").toString()));
        var job = McpJobs.get().start(name(),"Проверка применимости расширения",Duration.ofHours(2),ctx -> {
            var result = new java.util.LinkedHashMap<String,Object>();
            try {
                PlatformVerdict.run(parent,cf,cfe,version,cli,ctx.monitor(),
                        text -> privacy.redactFreeText(name(),null,EdtErrorChain.maskSecrets(text == null ? "" : text)), result);
            } finally {
                result.forEach(ctx::put);
            }
        },null);
        return JobAnswers.answer(new McpJobs.Launch(job,false),Map.of(),wait);
    }
}
