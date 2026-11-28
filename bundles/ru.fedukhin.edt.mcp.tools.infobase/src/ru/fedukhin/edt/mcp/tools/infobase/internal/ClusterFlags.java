package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import jakarta.inject.Inject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Флаги информационной базы в кластере 1С, которых нет ни в {@code .dt}, ни в агенте конфигуратора:
 * {@code scheduled-jobs-deny} (запрет регламентных заданий) и {@code sessions-deny} (запрет сеансов). Единственный
 * путь — утилита администрирования {@code rac} той же установки, что и {@code 1cv8} базы, через сервер
 * администрирования {@code ras} (dep.E3).
 *
 * <p><b>ras не запускается.</b> Код не поднимает {@code ras} и не передаёт ему параметров: {@code ras cluster}
 * слушает все интерфейсы и может работать без администратора кластера. Нужен уже работающий {@code ras}; его адрес —
 * хост кластера из строки подключения базы и порт менеджера плюс четыре (1541 → 1545, 2541 → 2545, так
 * заведено на этой машине). Нет соединения — отказ «ras недоступен на &lt;адрес&gt;; запустите ras вручную», до
 * вызова {@code rac}.
 *
 * <p><b>Разбор вывода {@code rac}</b> ({@code ключ : значение}, блоки через пустую строку; образец — заметки
 * {@code 1c-dev-license-dead-sessions}, {@code prod-copy-restore-lock-jobs} и скрипт {@code jobs_deny.ps1} из них):
 * <pre>
 * cluster : 3f1d...        infobase : 9a7c...        scheduled-jobs-deny : on
 * port    : 1541           name     : DemoIB          sessions-deny       : off
 * </pre>
 * Не разобрано — значит {@link Optional#empty()} или отказ, а не «флаг снят»: молчаливое {@code false} запустило
 * бы регламентные задания боевой копии. Установленное значение подтверждается перечитыванием.
 *
 * <p><b>Пароли.</b> Идут в {@code rac} аргументами {@code --infobase-pwd=…} и {@code --cluster-pwd=…} (иначе
 * утилита их не принимает), поэтому в ответ, журнал и текст ошибки командная строка попадает только через
 * {@link #maskedCommandLine}, а вывод процесса — через {@link #mask}.
 */
public class ClusterFlags {

    /** Флаг базы в кластере и его имя в параметрах {@code rac}. */
    public enum Flag {
        SCHEDULED_JOBS_DENY("scheduled-jobs-deny"),
        SESSIONS_DENY("sessions-deny");

        private final String option;

        Flag(String option) { this.option = option; }

        public String option() { return option; }
    }

    /**
     * Учётные данные для {@code rac}: администратор базы ({@code --infobase-user/--infobase-pwd}) и, если у
     * кластера есть администратор, он сам ({@code --cluster-user/--cluster-pwd}). Пустые поля не передаются.
     */
    public record Access(String infobaseUser, String infobasePassword, String clusterUser, String clusterPassword) {
        public static final Access NONE = new Access(null, null, null, null);

        public static Access ofInfobase(String user, String password) {
            return new Access(user, password, null, null);
        }

        @Override public String toString() {
            return "Access[infobaseUser=" + infobaseUser + ", clusterUser=" + clusterUser + ", паролей скрыто]";
        }

        List<String> secrets() {
            List<String> out = new ArrayList<>();
            if (infobasePassword != null && !infobasePassword.isEmpty()) out.add(infobasePassword);
            if (clusterPassword != null && !clusterPassword.isEmpty()) out.add(clusterPassword);
            return out;
        }
    }

    /** Итог изменения флага: что было до (пусто — не удалось прочитать) и что подтверждено перечитыванием после. */
    public record Change(Optional<Boolean> before, boolean after) {
        public boolean changed() {
            return before.isEmpty() || before.get() != after;
        }
    }

    /** Исполняемый файл {@code rac} установки базы. */
    @FunctionalInterface
    public interface RacLocator {
        File rac(InfobaseReference infobase) throws ToolException;
    }

    /** Есть ли соединение с {@code ras} по адресу; одна попытка с коротким пределом, без ожидания. */
    @FunctionalInterface
    public interface RasProbe {
        boolean reachable(String host, int port);
    }

    static final Duration RAC_TIMEOUT = Duration.ofSeconds(30);
    static final int RAS_PORT_OFFSET = 4;
    static final int RAS_PROBE_TIMEOUT_MS = 2000;
    private static final int OUTPUT_LIMIT = 256 * 1024;

    /** Результат одного вызова {@code rac}. */
    record Run(int exitCode, List<String> outputs, String stderr) {}

    private final RacLocator racLocator;
    private final RuntimeCli.ProcessFactory processFactory;
    private final RasProbe rasProbe;

    @Inject
    public ClusterFlags(RuntimeCli cli) {
        this(infobase -> racNextTo(cli.resolveExecutableForInfobase(infobase), infobase),
            new RuntimeCli.DefaultProcessFactory(), ClusterFlags::socketProbe);
    }

    public ClusterFlags(RacLocator racLocator, RuntimeCli.ProcessFactory processFactory, RasProbe rasProbe) {
        this.racLocator = racLocator;
        this.processFactory = processFactory;
        this.rasProbe = rasProbe;
    }

    // ---- публичный API -------------------------------------------------------------------------------------

    /** Серверная ли база, то есть есть ли у неё кластер, флаги которого можно читать и менять. */
    public static boolean isServerInfobase(InfobaseReference infobase) {
        return infobase.getConnectionString() instanceof ServerConnectionString;
    }

    public Optional<Boolean> readScheduledJobsDenied(InfobaseReference infobase, Access access) {
        return read(Flag.SCHEDULED_JOBS_DENY, infobase, access);
    }

    public Optional<Boolean> readSessionsDenied(InfobaseReference infobase, Access access) {
        return read(Flag.SESSIONS_DENY, infobase, access);
    }

    public Change setScheduledJobsDenied(InfobaseReference infobase, boolean denied, Access access)
            throws ToolException {
        return set(Flag.SCHEDULED_JOBS_DENY, infobase, denied, access);
    }

    public Change setSessionsDenied(InfobaseReference infobase, boolean denied, Access access) throws ToolException {
        return set(Flag.SESSIONS_DENY, infobase, denied, access);
    }

    /**
     * Читает флаг. Любой сбой (нет {@code rac}, кластер не найден, вывод не разобран) — пусто: вызывающий
     * не имеет права принять это за «флаг снят».
     */
    public Optional<Boolean> read(Flag flag, InfobaseReference infobase, Access access) {
        try {
            return session(infobase, access, s -> s.readFlag(flag));
        } catch (ToolException | RuntimeException | LinkageError e) {
            return Optional.empty();
        }
    }

    /**
     * Ставит флаг и подтверждает перечитыванием; одним сеансом {@code rac}: чтение до, {@code infobase update},
     * чтение после. Вывод {@code infobase info} до записи не разобран — {@code before} пусто, это не помеха, если
     * после запись подтверждена. Ненулевой код {@code rac infobase info} (до или после) — {@link ToolException}:
     * до записи флаг не меняется вовсе. Запись не удалась или не подтверждена — тоже {@link ToolException} с
     * причиной без паролей.
     */
    public Change set(Flag flag, InfobaseReference infobase, boolean denied, Access access) throws ToolException {
        return session(infobase, access, s -> {
            Optional<Boolean> before = s.readFlag(flag);
            s.updateFlag(flag, denied);
            Optional<Boolean> after = s.readFlag(flag);
            if (after.isEmpty()) {
                throw new ToolException("флаг " + flag.option() + " базы " + infobase.getName() + ": команда update "
                    + "выполнена, но подтвердить значение перечитыванием не удалось (вывод rac info не разобран) — "
                    + "состояние неизвестно, проверьте в консоли кластера");
            }
            if (after.get() != denied) {
                throw new ToolException("флаг " + flag.option() + " базы " + infobase.getName() + ": запрошено "
                    + onOff(denied) + ", а после обновления в кластере " + onOff(after.get()));
            }
            return new Change(before, after.get());
        });
    }

    // ---- командная строка и маскирование -------------------------------------------------------------------

    /**
     * Командная строка для сообщений и журнала: значения {@code --infobase-pwd=} и {@code --cluster-pwd=} —
     * {@code ***}; остальное как есть.
     */
    public static String maskedCommandLine(List<String> command) {
        List<String> shown = new ArrayList<>();
        for (String part : command) {
            String lower = part.toLowerCase(Locale.ROOT);
            if (lower.startsWith("--infobase-pwd=") || lower.startsWith("--cluster-pwd=")) {
                // Пароль с пробелом внутри одного аргумента: прячется целиком, а не до пробела.
                shown.add(part.substring(0, part.indexOf('=') + 1) + "***");
            } else {
                shown.add(mask(part, List.of()));
            }
        }
        return String.join(" ", shown);
    }

    private static final Pattern PASSWORD_OPTION = Pattern.compile(
        "(--(?:cluster|infobase)-pwd)(=|[ \\t]+)(\"[^\"\\r\\n]*\"|[^\\s\"]*)", Pattern.CASE_INSENSITIVE);

    /** Пароль короче этого не вырезается буквально: совпал бы с кусками обычного текста (как в RuntimeCli). */
    private static final int MIN_LITERAL_SECRET_LENGTH = 4;

    /**
     * Прячет пароли в тексте: параметры {@code --infobase-pwd}/{@code --cluster-pwd} (с {@code =} и через
     * пробел) и буквальные вхождения {@code secrets} (от {@value #MIN_LITERAL_SECRET_LENGTH} символов, самые
     * длинные первыми). Общий {@code EdtErrorChain.maskSecrets} здесь не вызывается: его правило {@code Pwd=}
     * берёт значение до ближайшей {@code ;} и съело бы полстроки диагностики вместе с {@code --infobase-pwd=},
     * а других форм пароля вывод {@code rac} не содержит.
     */
    public static String mask(String text, List<String> secrets) {
        if (text == null || text.isEmpty()) return text;
        String masked = PASSWORD_OPTION.matcher(text).replaceAll("$1$2***");
        List<String> longestFirst = new ArrayList<>();
        for (String secret : secrets) {
            if (secret != null && secret.length() >= MIN_LITERAL_SECRET_LENGTH) longestFirst.add(secret);
        }
        longestFirst.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String secret : longestFirst) masked = masked.replace(secret, "***");
        return masked;
    }

    // ---- сеанс: rac через работающий ras -----------------------------------------------------------------------------

    @FunctionalInterface
    private interface SessionAction<T> {
        T run(Session session) throws ToolException;
    }

    private <T> T session(InfobaseReference infobase, Access access, SessionAction<T> action) throws ToolException {
        Target target = Target.of(infobase);
        File rac = racLocator.rac(infobase);
        if (rac == null) {
            throw new ToolException("не найден rac.exe установки 1С базы " + infobase.getName() + " (версия в "
                + "свойствах базы: " + infobase.getVersion() + "): флаги кластера недоступны");
        }
        int rasPort = target.managerPort() + RAS_PORT_OFFSET;
        String rasAddress = target.host() + ":" + rasPort;
        if (!rasProbe.reachable(target.host(), rasPort)) {
            throw new ToolException("ras недоступен на " + rasAddress + " (порт принят как порт менеджера "
                + target.managerPort() + " плюс " + RAS_PORT_OFFSET + "); запустите ras вручную");
        }
        return action.run(new Session(rac, rasAddress, target, access == null ? Access.NONE : access, infobase));
    }

    /** Кластер и имя базы в нём из строки подключения. */
    private record Target(String host, int managerPort, String reference) {
        static Target of(InfobaseReference infobase) throws ToolException {
            IConnectionString cs = infobase.getConnectionString();
            if (!(cs instanceof ServerConnectionString server)) {
                throw new ToolException("база " + infobase.getName() + " не серверная: флаги кластера есть только у "
                    + "баз в кластере 1С");
            }
            String address = server.getServer();
            String reference = server.getReference();
            if (address == null || address.isBlank() || reference == null || reference.isBlank()) {
                throw new ToolException("база " + infobase.getName() + ": в строке подключения нет сервера или имени "
                    + "базы в кластере");
            }
            address = address.strip();
            if (address.contains(",") || address.contains(";")) {
                throw new ToolException("база " + infobase.getName() + ": строка подключения со списком серверов '"
                    + address + "' не поддерживается");
            }
            String host = address;
            int port = 1541;
            int colon = address.lastIndexOf(':');
            if (colon >= 0) {
                host = address.substring(0, colon);
                try {
                    port = Integer.parseInt(address.substring(colon + 1).strip());
                } catch (NumberFormatException e) {
                    throw new ToolException("база " + infobase.getName() + ": порт в адресе сервера '" + address
                        + "' не число");
                }
            }
            if (host.strip().startsWith("-")) {
                throw new ToolException("база " + infobase.getName() + ": адрес сервера '" + address
                    + "' начинается с '-' и мог бы сойти за параметр командной строки");
            }
            if (host.isBlank() || port < 2 || port > 65535) {
                throw new ToolException("база " + infobase.getName() + ": адрес сервера '" + address
                    + "' не разобран");
            }
            return new Target(host.strip(), port, reference.strip());
        }
    }

    /** Один сеанс: идентификаторы кластера и базы находятся один раз. */
    private final class Session {
        private final File rac;
        private final String rasAddress;
        private final Target target;
        private final Access access;
        private final InfobaseReference infobase;
        private String clusterId;
        private String infobaseId;

        Session(File rac, String rasAddress, Target target, Access access, InfobaseReference infobase) {
            this.rac = rac;
            this.rasAddress = rasAddress;
            this.target = target;
            this.access = access;
            this.infobase = infobase;
        }

        Optional<Boolean> readFlag(Flag flag) throws ToolException {
            locate();
            Run run = runRac(List.of("infobase", "info", "--cluster=" + clusterId, "--infobase=" + infobaseId),
                true, true);
            requireSuccess(run, "rac infobase info");
            for (String output : run.outputs()) {
                for (Map<String, String> block : parseBlocks(output)) {
                    String value = block.get(flag.option());
                    if (value == null) continue;
                    switch (value.strip().toLowerCase(Locale.ROOT)) {
                        case "on": return Optional.of(true);
                        case "off": return Optional.of(false);
                        default: return Optional.empty();
                    }
                }
            }
            return Optional.empty();
        }

        void updateFlag(Flag flag, boolean denied) throws ToolException {
            locate();
            Run run = runRac(List.of("infobase", "update", "--cluster=" + clusterId, "--infobase=" + infobaseId,
                "--" + flag.option() + "=" + onOff(denied)), true, true);
            requireSuccess(run, "rac infobase update");
        }

        /** Кластер по порту менеджера и база по имени в нём. Не нашлось однозначно — отказ. */
        private void locate() throws ToolException {
            if (clusterId != null && infobaseId != null) return;
            Run clusters = runRac(List.of("cluster", "list"), false, false);
            requireSuccess(clusters, "rac cluster list");
            List<String> ids = new ArrayList<>();
            List<String> seen = new ArrayList<>();
            for (Map<String, String> block : parseBlocks(clusters.outputs().get(0))) {
                String id = block.get("cluster");
                if (id == null) continue;
                String port = block.get("port");
                seen.add(id + " (порт " + port + ")");
                if (port != null && port.strip().equals(String.valueOf(target.managerPort()))) ids.add(id.strip());
            }
            if (ids.size() != 1) {
                throw new ToolException("кластер с портом менеджера " + target.managerPort() + " "
                    + (ids.isEmpty() ? "не найден" : "найден не один") + " среди кластеров сервера "
                    + target.host() + ":" + (target.managerPort() - 1) + ": " + (seen.isEmpty() ? "ни одного" : seen)
                    + ". Порт агента кластера принят как порт менеджера минус один");
            }
            clusterId = ids.get(0);
            Run infobases = runRac(List.of("infobase", "summary", "list", "--cluster=" + clusterId), true, false);
            requireSuccess(infobases, "rac infobase summary list");
            List<String> matches = new ArrayList<>();
            for (String output : infobases.outputs()) {
                for (Map<String, String> block : parseBlocks(output)) {
                    String name = block.get("name");
                    String id = block.get("infobase");
                    if (name == null || id == null) continue;
                    if (stripQuotes(name).equalsIgnoreCase(target.reference())) {
                        if (!matches.contains(id.strip())) matches.add(id.strip());
                    }
                }
                if (!matches.isEmpty()) break;
            }
            if (matches.size() != 1) {
                clusterId = null;
                throw new ToolException("база '" + target.reference() + "' "
                    + (matches.isEmpty() ? "не найдена" : "найдена не одна") + " в кластере " + ids.get(0)
                    + " (имя из строки подключения базы " + infobase.getName() + ")");
            }
            infobaseId = matches.get(0);
        }

        /**
         * @param withClusterCredentials добавить учётку администратора кластера
         * @param withInfobaseCredentials добавить учётку администратора базы
         */
        private Run runRac(List<String> arguments, boolean withClusterCredentials, boolean withInfobaseCredentials)
                throws ToolException {
            List<String> command = new ArrayList<>();
            command.add(rac.getPath());
            command.addAll(arguments);
            if (withClusterCredentials && notEmpty(access.clusterUser())) {
                command.add("--cluster-user=" + access.clusterUser());
                if (notEmpty(access.clusterPassword())) command.add("--cluster-pwd=" + access.clusterPassword());
            }
            if (withInfobaseCredentials && notEmpty(access.infobaseUser())) {
                command.add("--infobase-user=" + access.infobaseUser());
                if (notEmpty(access.infobasePassword())) command.add("--infobase-pwd=" + access.infobasePassword());
            }
            command.add(rasAddress);
            return execute(command, access.secrets());
        }

        private void requireSuccess(Run run, String what) throws ToolException {
            if (run.exitCode() == 0) return;
            String reason = firstNonBlank(mask(run.stderr(), access.secrets()),
                run.outputs().isEmpty() ? "" : mask(run.outputs().get(0), access.secrets()));
            throw new ToolException(what + " завершился с кодом " + run.exitCode()
                + (reason.isEmpty() ? "" : ": " + reason.strip()));
        }
    }

    /** Запуск {@code rac}: предел времени, вывод ограничен и разбирается в нескольких кодировках. */
    private Run execute(List<String> command, List<String> secrets) throws ToolException {
        // Флаг прерывания, выставленный до вызова, сорвал бы waitFor сразу, а повторная блокировка после загрузки
        // обязана дойти до rac: флаг снимается на время вызова и возвращается после. Задания McpJobs отменяются
        // монитором (Job.cancel потоки не прерывает), но вызывающий поток может быть прерван и кем-то другим.
        boolean wasInterrupted = Thread.interrupted();
        try {
            return executeUninterrupted(command, secrets);
        } finally {
            if (wasInterrupted) Thread.currentThread().interrupt();
        }
    }

    private Run executeUninterrupted(List<String> command, List<String> secrets) throws ToolException {
        Process process;
        try {
            process = processFactory.start(command, null);
        } catch (IOException e) {
            throw new ToolException("не удалось запустить rac (" + maskedCommandLine(command) + "): "
                + mask(e.getMessage(), secrets), e);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread outDrain = drain(process.getInputStream(), out);
        Thread errDrain = drain(process.getErrorStream(), err);
        try {
            if (!process.waitFor(RAC_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new ToolException("rac не ответил за " + RAC_TIMEOUT.toSeconds() + " с, процесс остановлен: "
                    + maskedCommandLine(command));
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ToolException("ожидание rac прервано");
        }
        DesignerBatch.joinQuietly(outDrain);
        DesignerBatch.joinQuietly(errDrain);
        byte[] outBytes;
        byte[] errBytes;
        synchronized (out) { outBytes = out.toByteArray(); }
        synchronized (err) { errBytes = err.toByteArray(); }
        List<String> outputs = new ArrayList<>();
        for (Charset charset : charsets()) outputs.add(new String(outBytes, charset));
        String stderr = decode(errBytes);
        return new Run(process.exitValue(), outputs, stderr);
    }

    private static Thread drain(InputStream in, ByteArrayOutputStream sink) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = in.read(buf)) != -1) {
                    synchronized (sink) {
                        if (sink.size() < OUTPUT_LIMIT) sink.write(buf, 0, Math.min(n, OUTPUT_LIMIT - sink.size()));
                    }
                }
            } catch (IOException ignored) {
                // процесс остановлен: то, что прочитали, разбирается как есть
            }
        }, "edt-mcp-rac-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /**
     * Кодировки, в которых разбирается вывод {@code rac}: на русской Windows он в cp866 (заметка
     * {@code 1c-dev-license-dead-sessions}), на других системах и у новых платформ в UTF-8. Ключи ASCII, разница
     * только в именах баз: имя ищется в каждой из разборок.
     */
    private static List<Charset> charsets() {
        List<Charset> list = new ArrayList<>();
        list.add(StandardCharsets.UTF_8);
        for (String name : List.of("IBM866", "windows-1251")) {
            try {
                list.add(Charset.forName(name));
            } catch (RuntimeException e) {
                // такой кодировки в JVM нет: остаются остальные
                continue;
            }
        }
        return list;
    }

    /** Строго UTF-8, а если байты в нём недопустимы, то в кодовой странице консоли (cp866). */
    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            List<Charset> all = charsets();
            return new String(bytes, all.size() > 1 ? all.get(1) : all.get(0));
        }
    }

    // ---- разбор вывода rac ---------------------------------------------------------------------------------

    /**
     * Блоки {@code ключ : значение}, разделённые пустой строкой. Строка без {@code :} блок не портит и в него
     * не попадает. Повтор ключа в блоке — берётся первое значение.
     */
    static List<Map<String, String>> parseBlocks(String output) {
        List<Map<String, String>> blocks = new ArrayList<>();
        Map<String, String> current = new LinkedHashMap<>();
        for (String line : output.split("\\r?\\n", -1)) {
            if (line.isBlank()) {
                if (!current.isEmpty()) blocks.add(current);
                current = new LinkedHashMap<>();
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).strip();
            if (!key.isEmpty()) current.putIfAbsent(key, value);
        }
        if (!current.isEmpty()) blocks.add(current);
        return blocks;
    }

    private static String stripQuotes(String value) {
        String v = value.strip();
        return v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"") ? v.substring(1, v.length() - 1) : v;
    }

    // ---- по умолчанию --------------------------------------------------------------------------------------

    /** {@code rac.exe} рядом с {@code 1cv8.exe} той же установки. */
    private static File racNextTo(String executable1cv8, InfobaseReference infobase) throws ToolException {
        if (executable1cv8 == null) {
            throw new ToolException("не найдена установка 1С для базы " + infobase.getName() + " (версия в свойствах "
                + "базы: " + infobase.getVersion() + "): rac.exe взять неоткуда");
        }
        File dir = new File(executable1cv8).getParentFile();
        return new File(dir, "rac.exe");
    }

    private static boolean socketProbe(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), RAS_PROBE_TIMEOUT_MS);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String onOff(boolean value) {
        return value ? "on" : "off";
    }

    private static boolean notEmpty(String value) {
        return value != null && !value.isEmpty();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b == null ? "" : b;
    }
}
