package ru.fedukhin.edt.mcp.core.ipc;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Процессы платформы 1С, поднятые не этой инстанцией EDT.
 *
 * <p><b>Зачем.</b> Реестр клиентов {@code tools.client} хранит живой {@link Process} и
 * между JVM непереносим в принципе: {@code list_running_clients} не видит клиент,
 * запущенный соседней инстанцией, а {@code stop_client} не может его погасить.
 * При этом осиротевший 1cv8 держит информационную базу и превращает чужой
 * {@code deploy_project} в тихий no-op — диагностировать это через MCP было нечем.
 *
 * <p>Чтение идёт через {@link ProcessHandle} — чистый JDK, без зависимостей. Но на
 * Windows он отдаёт только имя образа: {@code commandLine()} для ЧУЖОГО процесса пуст,
 * потому что JDK не читает его PEB. А информационная база живёт именно в командной
 * строке — без неё запись бесполезна: видно, что «что-то держит базу», но не какую.
 * Поэтому при пустой командной строке подключается разовый запрос к CIM.
 *
 * <p>Лежит в {@code core}: нужен и {@code tools.client}, и {@code tools.infobase} (держатели базы
 * в ответе деплоя), а между ними был бы цикл. Импортов вне JDK нет.
 */
public final class ForeignProcessScanner {

    private static final Set<String> IMAGES = Set.of("1cv8.exe", "1cv8c.exe", "dbgs.exe");

    private ForeignProcessScanner() {}

    /**
     * @param ownPids идентификаторы процессов, уже известных собственному реестру
     * @return записи о чужих процессах платформы; пустой список, если ОС не даёт их видеть
     */
    public static List<Map<String, Object>> scan(Set<Long> ownPids) {
        return scan(ownPids, ForeignProcessScanner::windowsCommandLines);
    }

    /** Test seam: подстановка источника командных строк вместо запроса к ОС. */
    public static List<Map<String, Object>> scan(Set<Long> ownPids,
                                          java.util.function.Supplier<Map<Long, String>> fallback) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            collect(ownPids, out);
        } catch (RuntimeException e) {
            // Инвентаризация — диагностика, а не условие работы инструмента.
            return out;
        }
        fillMissingInfobases(out, fallback);
        return out;
    }

    /**
     * Как {@link #scan(Set)}, но сбой перечисления процессов — исключение: где пустой список значит «никто не держит
     * базу», молчаливый сбой дал бы ложный вывод. Сбой CIM оставляет {@code infobase} незаполненным.
     */
    public static List<Map<String, Object>> scanChecked(Set<Long> ownPids) {
        List<Map<String, Object>> out = new ArrayList<>();
        collect(ownPids, out);
        fillMissingInfobases(out, ForeignProcessScanner::windowsCommandLines);
        return out;
    }

    private static void collect(Set<Long> ownPids, List<Map<String, Object>> out) {
        ProcessHandle.allProcesses().forEach(h -> {
            if (ownPids != null && ownPids.contains(h.pid())) return;
            String image = imageOf(h);
            if (image == null || !IMAGES.contains(image)) return;
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("pid", h.pid());
            e.put("image", image);
            String commandLine = h.info().commandLine().orElse(null);
            e.put("infobase", infobaseOf(commandLine));
            markAgent(e, commandLine);
            e.put("startedAt", h.info().startInstant().map(Instant::toString).orElse(null));
            e.put("foreign", true);
            out.add(e);
        });
    }

    /**
     * Дозаполняет базы там, где {@link ProcessHandle} не дал командной строки.
     * Запрос делается один на весь скан и только если есть что дозаполнять.
     */
    private static void fillMissingInfobases(List<Map<String, Object>> out,
                                             java.util.function.Supplier<Map<Long, String>> fallback) {
        if (fallback == null) return;
        boolean needed = out.stream().anyMatch(e -> e.get("infobase") == null);
        if (!needed) return;
        Map<Long, String> byPid;
        try {
            byPid = fallback.get();
        } catch (RuntimeException e) {
            return;
        }
        if (byPid == null || byPid.isEmpty()) return;
        for (Map<String, Object> e : out) {
            if (e.get("infobase") != null) continue;
            String cl = byPid.get((Long) e.get("pid"));
            if (cl != null) {
                e.put("infobase", infobaseOf(cl));
                markAgent(e, cl);
            }
        }
    }

    /**
     * Агент конфигуратора ({@code /AgentMode}) поднимает сама EDT и держит его подключённым: деплой идёт через него,
     * поэтому держателем базы он не считается. Ключ {@code agentMode} есть только у таких процессов.
     */
    private static void markAgent(Map<String, Object> entry, String commandLine) {
        if (commandLine != null && commandLine.toLowerCase(Locale.ROOT).contains("/agentmode")) {
            entry.put("agentMode", true);
        }
    }

    /** Максимум ожидания разового запроса: инструмент диагностический, но висеть не должен. */
    private static final int CIM_TIMEOUT_SECONDS = 15;

    /**
     * Командные строки процессов платформы через CIM. Вне Windows и при любой осечке —
     * пустая карта: поле {@code infobase} просто останется незаполненным.
     */
    /** Строка запроса к CIM. Вынесена отдельно, чтобы её можно было проверить тестом. */
    public static String buildScript() {
        String filter = IMAGES.stream().map(i -> "Name=" + SQ + i + SQ)
            .collect(java.util.stream.Collectors.joining(" or "));
        return "[Console]::OutputEncoding=[Text.Encoding]::UTF8; "
             + "Get-CimInstance Win32_Process -Filter " + DQ + filter + DQ + " | "
             + "ForEach-Object { " + DQ + "$($_.ProcessId)" + TAB_PS + "$($_.CommandLine)" + DQ + " }";
    }

    private static final String SQ = "'";
    private static final String DQ = "\"";
    /** Табуляция в синтаксисе PowerShell: обратный апостроф + t. */
    private static final String TAB_PS = "`t";

    /**
     * PowerShell принимает команду в Base64 от UTF-16LE. Так надо: при передаче через
     * {@code -Command} строка со скобками и кавычками проходит через склейку аргументов
     * {@code ProcessBuilder}, которая на Windows кавычки внутри значения не экранирует, —
     * интерпретатор получает искажённый скрипт и молча отдаёт пустой вывод.
     */
    public static String encodeCommand(String script) {
        return java.util.Base64.getEncoder().encodeToString(
            script.getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
    }

    /**
     * Командные строки процессов платформы через CIM. Вне Windows и при любой осечке —
     * пустая карта: поле {@code infobase} просто останется незаполненным.
     */
    public static Map<Long, String> windowsCommandLines() {
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase(Locale.ROOT).startsWith("windows")) return Map.of();
        return readCommandLines(() -> new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive",
                "-EncodedCommand", encodeCommand(buildScript()))
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start(), CIM_TIMEOUT_SECONDS * 1000L);
    }

    /** Запуск процесса запроса; подменяется в тестах. */
    @FunctionalInterface
    public interface ProcessStarter {
        Process start() throws java.io.IOException;
    }

    /** Сколько ждать чтение вывода после выхода процесса: его пайп мог унаследовать дочерний процесс. */
    private static final long READER_GRACE_MS = 2_000L;

    /**
     * Строки «pid, табуляция, командная строка» из вывода процесса. Вывод читается в отдельном потоке: зависший процесс
     * не закрывает пайп, и чтение в потоке вызова не дошло бы до предела. По пределу процесс уничтожается. Любой сбой —
     * пустая карта, частичному выводу не верим.
     */
    public static Map<Long, String> readCommandLines(ProcessStarter starter, long limitMs) {
        Process p = null;
        try {
            p = starter.start();
            Process started = p;
            Map<Long, String> byPid = new java.util.concurrent.ConcurrentHashMap<>();
            java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
            Thread reader = new Thread(() -> readLines(started, byPid, failed), "edt-mcp-cim-reader");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(limitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return Map.of();
            reader.join(READER_GRACE_MS);
            if (reader.isAlive() || failed.get() || p.exitValue() != 0) return Map.of();
            return new LinkedHashMap<>(byPid);
        } catch (java.io.IOException | RuntimeException e) {
            return Map.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Map.of();
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }

    private static void readLines(Process process, Map<Long, String> byPid,
                                  java.util.concurrent.atomic.AtomicBoolean failed) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                process.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                try {
                    byPid.put(Long.parseLong(line.substring(0, tab).trim()), line.substring(tab + 1));
                } catch (NumberFormatException ignored) {
                    /* чужая строка в выводе — пропускаем */
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            failed.set(true);
        }
    }

    /** Имя образа без пути и в нижнем регистре; null — процесс не даёт себя рассмотреть. */
    static String imageOf(ProcessHandle h) {
        String cmd = h.info().command().orElse(null);
        if (cmd == null || cmd.isBlank()) return null;
        String normalized = cmd.replace('/', '\\');
        int slash = normalized.lastIndexOf('\\');
        return normalized.substring(slash + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Ключ только как отдельное слово: {@code /F} внутри пути и другие ключи на ту же букву базой не считаются. Значение
     * слитно с ключом или через пробел, в кавычках или без.
     */
    private static final java.util.regex.Pattern INFOBASE_KEY = java.util.regex.Pattern.compile(
        "(?iU)(?:^|\\s)/(F(?!ormat)|S(?!AOnRestart|Lev[012]|ilent))\\s*(?:\"([^\"]*)\"|([^\"\\s/]\\S*))");

    /**
     * Достаёт путь или адрес базы из ключей {@code /F} и {@code /S} командной строки
     * 1cv8. Возвращает null, если ключей нет — например, у DESIGNER без базы.
     */
    public static String infobaseOf(String commandLine) {
        if (commandLine == null) return null;
        String server = null;
        java.util.regex.Matcher m = INFOBASE_KEY.matcher(commandLine);
        while (m.find()) {
            String value = m.group(2) != null ? m.group(2) : m.group(3);
            if (value == null || value.isBlank()) continue;
            if ("f".equalsIgnoreCase(m.group(1).substring(0, 1))) return value;
            if (server == null) server = value;
        }
        return server;
    }
}
