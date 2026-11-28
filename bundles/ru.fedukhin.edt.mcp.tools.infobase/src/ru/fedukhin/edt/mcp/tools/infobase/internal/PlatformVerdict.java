package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Проверка одной поставки без регистрации базы и без подключения к открытому проекту. */
public final class PlatformVerdict {
    private static final Duration TIMEOUT = Duration.ofHours(1);
    private static final String EXTENSION = "McpVerdict";
    private PlatformVerdict() { }

    /** Ненулевой код конфигуратора бывает и при сбое диска, соединения или лицензии. */
    private static boolean rejectsExtension(String output) {
        if (output == null) return false;
        String message = output.toLowerCase(Locale.ROOT);
        return message.contains("значение контролируемого свойства") && message.contains("не совпадает")
                || message.contains("расширение конфигурации не может быть применено")
                || message.contains("configuration extension cannot be applied")
                || message.contains("controlled property") && message.contains("does not match");
    }

    public static String version(Object value) throws ToolException {
        if (!(value instanceof String version) || !version.matches("[0-9]+(?:[.][0-9]+){2,3}"))
            throw new ToolException("Укажите одну версию платформы, например 8.3.27 или 8.3.27.2214");
        return version;
    }

    public static Path input(Object value,String suffix) throws ToolException {
        if (value instanceof String text) {
            try {
                Path path = Path.of(text);
                if (path.isAbsolute() && path.getFileName() != null
                        && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix)
                        && Files.isRegularFile(path) && Files.isReadable(path)) return path.normalize();
            } catch (InvalidPathException e) { throw new ToolException("Некорректный путь к файлу " + suffix); }
        }
        throw new ToolException("Требуется доступный абсолютный путь к файлу " + suffix);
    }

    public static void run(Path parent,Path cf,Path cfe,String version,RuntimeCli cli,
            IProgressMonitor monitor,UnaryOperator<String> mask, Map<String,Object> out) {
        out.put("platform",version);
        out.put("applies",null);
        Path stage = null;
        String phase = "staging";
        try {
            if (monitor.isCanceled()) throw new OperationCanceledException();
            Files.createDirectories(parent);
            stage = Files.createTempDirectory(parent,"edt-mcp-verdict-");
            Path db = stage.resolve("ib");
            Files.createDirectory(db);
            cli.createFileInfobase(db,version,TIMEOUT);
            var commands = List.of(List.of("/LoadCfg",cf.toString()),List.of("/UpdateDBCfg"),
                    List.of("/LoadCfg",cfe.toString(),"-Extension",EXTENSION),
                    List.of("/CheckCanApplyConfigurationExtensions","-Extension",EXTENSION));
            for (List<String> command : commands) {
                if (monitor.isCanceled()) throw new OperationCanceledException();
                if (command.contains("-Extension")) phase = command.contains("/LoadCfg") ? "load" : "applicability";
                var result = cli.fileDesigner(db,version,command,monitor,TIMEOUT);
                if (result.exitCode() != 0) {
                    out.put("refusedAt",phase);
                    if (!"staging".equals(phase) && rejectsExtension(result.output())) out.put("applies",false);
                    out.put("exitCode",result.exitCode());
                    out.put("platformSaid",mask.apply(result.output()));
                    return;
                }
                if ("applicability".equals(phase)) {
                    out.put("applies",true);
                    out.put("platformSaid",mask.apply(result.output()));
                }
            }
        } catch (OperationCanceledException e) {
            out.put("refusedAt",phase);
            throw e;
        } catch (IOException | ToolException e) {
            out.put("refusedAt",phase);
            out.put("platformSaid",mask.apply(e.getMessage()));
        } finally {
            if (stage != null) {
                try { InfobaseRegistry.deleteRecursively(stage); }
                catch (ToolException e) { out.put("cleanupError",mask.apply(e.getMessage())); }
            }
            out.put("stagingRemoved",stage == null || Files.notExists(stage));
            if (stage != null && !Boolean.TRUE.equals(out.get("stagingRemoved"))) out.put("stagingDirectory",stage.toString());
        }
    }
}
