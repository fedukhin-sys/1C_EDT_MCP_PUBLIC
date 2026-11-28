package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DesignerBatch;
import ru.fedukhin.edt.mcp.tools.infobase.internal.PlatformVerdict;
import ru.fedukhin.edt.mcp.tools.infobase.internal.RuntimeCli;

public class CheckPlatformVerdictToolTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void allPhasesHaveDistinctVerdictsAndRemoveOnlyTheStagingDirectory() throws Exception {
        Path root = folder.getRoot().toPath();
        Path cf = Files.createFile(root.resolve("delivery.cf"));
        Path cfe = Files.createFile(root.resolve("extension.cfe"));
        for (String failure : List.of("create","configuration","load","applicability","unreadable","license","none")) {
            var cli = mock(RuntimeCli.class);
            if (failure.equals("create")) when(cli.createFileInfobase(any(),anyString(),any())).thenThrow(new ToolException("staging"));
            when(cli.fileDesigner(any(),anyString(),anyList(),any(),any())).thenAnswer(call -> {
                List<String> command = call.getArgument(2);
                String phase = command.contains("-Extension") && command.contains("/LoadCfg") ? "load"
                        : command.contains("/CheckCanApplyConfigurationExtensions") ? "applicability" : "configuration";
                if (failure.equals("unreadable") && phase.equals("load"))
                    return new DesignerBatch.Result(1, "Ошибка при выполнении файловой операции");
                if (failure.equals("license") && phase.equals("applicability"))
                    return new DesignerBatch.Result(1, "Лицензия не обнаружена");
                return new DesignerBatch.Result(failure.equals(phase) ? 1 : 0,
                        "McpVerdict: Значение контролируемого свойства у объекта не совпадает со значением в расширяемой конфигурации");
            });
            var out = new java.util.LinkedHashMap<String,Object>();
            PlatformVerdict.run(root,cf,cfe,"8.3.27",cli,new NullProgressMonitor(),s -> "masked",out);
            if (List.of("create","configuration","unreadable","license").contains(failure)) assertNull(out.get("applies"));
            else assertEquals(failure.equals("none"),out.get("applies"));
            if (List.of("load","applicability").contains(failure)) assertEquals(failure,out.get("refusedAt"));
            assertEquals("masked",out.get("platformSaid"));
            assertEquals(true,out.get("stagingRemoved"));
            try (var files = Files.list(root)) { assertEquals(2,files.count()); }
        }
    }

    @Test public void cancellationAfterDatabaseCreationReportsCleanup() throws Exception {
        Path root = folder.getRoot().toPath();
        var monitor = new NullProgressMonitor();
        var cli = mock(RuntimeCli.class);
        when(cli.createFileInfobase(any(),anyString(),any())).thenAnswer(inv -> {
            monitor.setCanceled(true);
            return 0;
        });
        var out = new java.util.LinkedHashMap<String,Object>();
        assertThrows(org.eclipse.core.runtime.OperationCanceledException.class, () ->
                PlatformVerdict.run(root, root.resolve("cfg.cf"), root.resolve("ext.cfe"), "8.3.27", cli, monitor, s -> s, out));
        assertEquals(true, out.get("stagingRemoved"));
        assertNull(out.get("applies"));
        try (var files = Files.list(root)) { assertEquals(0, files.count()); }
    }

    @Test public void ambiguousPlatformLevelIsRefusedBeforeStarting() {
        assertThrows(ToolException.class,() -> PlatformVerdict.version("8.3"));
        assertThrows(ToolException.class,() -> PlatformVerdict.version("8.3.27,8.3.26"));
    }
}
