package ru.fedukhin.edt.mcp.tools.testrun.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.model.IProcess;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;
import ru.fedukhin.edt.mcp.core.api.IToolRegistry;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.client.RunLaunchConfigurationTool;
import ru.fedukhin.edt.mcp.tools.testrun.internal.TestRunnerLauncher.ProcessRunner;

/** Один запуск зарегистрированного run_launch_configuration с временным селектором теста. */
record ProfileTestClient(RunLaunchConfigurationTool tool, RunLaunchConfigurationTool.TestProfile profile) {
    static ProfileTestClient prepare(String name, String owner, InfobaseReference ref, String selector) throws ToolException {
        var registry = McpCorePlugin.getPlugin().getInjector().getInstance(IToolRegistry.class);
        var registered = registry.byName("run_launch_configuration").orElse(null);
        if (!(registered instanceof RunLaunchConfigurationTool tool)) throw new ToolException("Нет инструмента run_launch_configuration");
        return new ProfileTestClient(tool, tool.prepareTest(name, owner, ref.getUuid(), selector));
    }

    private static String application(IProcess process) {
        String path = process.getAttribute(org.eclipse.debug.core.DebugPlugin.ATTR_PATH);
        if (path == null) {
            String id = process.getAttribute(IProcess.ATTR_PROCESS_ID);
            try {
                if (id != null) path = ProcessHandle.of(Long.parseLong(id)).flatMap(p -> p.info().command()).orElse(null);
            } catch (IllegalArgumentException | SecurityException ignored) { }
        }
        if (path == null) return null;
        String name = path.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).toLowerCase(java.util.Locale.ROOT);
        return switch (name) {
            case "1cv8", "1cv8.exe" -> "1CV8";
            case "1cv8c", "1cv8c.exe" -> "1CV8C";
            default -> null;
        };
    }

    private static String tail(org.eclipse.debug.core.model.IStreamMonitor stream) {
        String text = stream == null ? null : stream.getContents();
        if (text == null) return "";
        text = ru.fedukhin.edt.mcp.core.api.EdtErrorChain.maskSecrets(text);
        return text.substring(Math.max(0, text.length() - 500));
    }

    SessionErrorProbe probe(InfobaseReference ref) {
        String type = profile.clientType();
        var probe = SessionErrorProbe.forInfobase(ref, profile.user(), "thin".equals(type) ? "1cv8c" : "1cv8");
        if (probe != null && !"thin".equals(type) && !"thick".equals(type)) probe.selectApplication(null);
        return probe;
    }

    ProcessRunner.RunOutcome run(IProgressMonitor monitor, int seconds, ProcessRunner.Watch watch, TestRunnerLauncher.FailureProbe failureProbe) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        var launchMonitor = new NullProgressMonitor() {
            @Override public boolean isCanceled() {
                return monitor.isCanceled() || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline;
            }
        };
        var attempt = tool.launchTest(profile, launchMonitor);
        IProcess[] processes = attempt.launch().getProcesses();
        if (processes.length == 0) throw new ToolException("EDT завершила запуск без процесса клиента");
        try {
            if (failureProbe instanceof SessionErrorProbe probe && profile.clientType() == null) {
                for (var process : processes) {
                    String app = application(process);
                    if (app != null) { probe.selectApplication(app); break; }
                }
            }
            if (attempt.monitorCanceled()) throw new ToolException("EDT отменила запуск профиля");
            while (Arrays.stream(processes).anyMatch(p -> !p.isTerminated())) {
                String reason = watch.stopReason();
                if (reason != null) return new ProcessRunner.RunOutcome(-1, "", "", true, reason);
                if (System.nanoTime() >= deadline) {
                    var dialogs = Arrays.stream(processes).filter(p -> !p.isTerminated()).flatMap(p -> {
                        try {
                            return ProcessWindows.titles(Long.parseLong(p.getAttribute(IProcess.ATTR_PROCESS_ID))).stream();
                        } catch (NumberFormatException unknownPid) { return java.util.stream.Stream.empty(); }
                    }).limit(4).toList();
                    return new ProcessRunner.RunOutcome(-1, "", "", true, null, dialogs);
                }
                Thread.sleep(250);
            }
            int code = 0;
            for (var process : processes) if (process.getExitValue() != 0) code = process.getExitValue();
            var streams = processes[0].getStreamsProxy();
            return new ProcessRunner.RunOutcome(code, streams == null ? "" : tail(streams.getOutputStreamMonitor()),
                streams == null ? "" : tail(streams.getErrorStreamMonitor()));
        } finally {
            boolean interrupted = Thread.interrupted();
            try {
                while (Arrays.stream(processes).anyMatch(p -> !p.isTerminated())) {
                    for (var process : processes) {
                        if (process.isTerminated()) continue;
                        try {
                            process.terminate();
                        } catch (org.eclipse.debug.core.DebugException stillRunning) {
                            // Eclipse может отказать до выхода процесса. Повторяем для всех живых.
                        }
                    }
                    if (Arrays.stream(processes).anyMatch(p -> !p.isTerminated())) {
                        try { Thread.sleep(250); } catch (InterruptedException e) { interrupted = true; }
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
