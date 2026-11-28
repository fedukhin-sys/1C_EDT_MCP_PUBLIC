package ru.fedukhin.edt.mcp.tools.testrun.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.EventLogLocator;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.EventLogReferences;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.EventRecord;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.LgfParser;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.LgpParser;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseExtensionSettings;

/**
 * Ищет в журнале регистрации базы необработанную ошибку сеанса, открытого прогоном тестов.
 *
 * <p>Зачем: модуль, который EDT считает правильным, может не компилироваться в рантайме
 * (тест-модуль с флагом клиента и серверным перечислением, {@code Новый Запрос(Т).Выполнить()}).
 * Клиент тогда показывает окно ошибки, обработчик раннера не выполняется, а клиент стоит на
 * рабочем столе — и {@code run_test_method} ждал до таймаута (10.10 и 12.10.2026: 900 и 1500 с).
 * Платформа пишет такую ошибку в журнал событием {@code _$PerformError$_} с модулем и строкой.
 *
 * <p>Свой сеанс — первый подходящий {@code _$Session$_.Start} после запуска: приложение запускаемого
 * исполняемого файла ({@code 1cv8.exe} → {@code 1CV8}), этот компьютер, пользователь прогона (если
 * задан). Ошибки остальных сеансов (тонкий клиент той же учётки, второй толстый клиент, сеансы,
 * начатые раньше) прогон не снимают: они доступны как {@link #foreignErrorNote()} для предупреждения
 * в ответе.
 *
 * <p>Читается только дописанное после создания: размер последней партиции запоминается в
 * конструкторе, чтение начинается с первой записи после этого места (запись .lgp всегда
 * начинается с новой строки: {@code {ГГГГММДДччммсс,}). Партиции, появившиеся позже, читаются
 * целиком. Формат SQLite ({@code .lgd}) не поддержан — тогда детектора нет.
 */
public final class SessionErrorProbe implements TestRunnerLauncher.FailureProbe {

    static final String SESSION_START = "_$Session$_.Start";
    static final String PERFORM_ERROR = "_$PerformError$_";

    /** Предел чтения за один опрос: дописанное за прогон — килобайты, это защита от аномалий. */
    private static final int MAX_READ_BYTES = 64 * 1024 * 1024;

    /** Предел длины текста ошибки в ответе. */
    private static final int MAX_COMMENT_CHARS = 2000;

    /** Сколько ошибок чужих сеансов приводить в примечании. */
    private static final int MAX_FOREIGN_NOTES = 5;

    private final Path logDir;
    private final String user;
    private final Set<String> computers;
    /** Приложение своего сеанса в журнале ({@code 1CV8} — толстый клиент, {@code 1CV8C} — тонкий). */
    private String application;
    /** Ошибки чужих сеансов с последнего опроса; перезаписывается каждым {@link #unhandledError()}. */
    private volatile String foreignNote;
    private volatile ObservedSession observed;
    private volatile boolean completeRead;
    private volatile boolean ambiguous;
    private volatile boolean authenticationFailed;
    /** Партиция → её размер в момент запуска; партиции, которых тогда не было, читаются целиком. */
    private final Map<String, Long> startSizes = new HashMap<>();
    private final String lastPartitionAtStart;

    /**
     * @param user      пользователь ИБ прогона или {@code null} (OS-аутентификация — имя неизвестно)
     * @param computers имена этого компьютера в нижнем регистре; пусто — не фильтровать
     * @param application приложение своего сеанса, как оно записано в журнале ({@code 1CV8})
     */
    public SessionErrorProbe(Path logDir, String user, Set<String> computers, String application)
        throws IOException {
        this.logDir = logDir;
        this.application = application;
        this.user = user == null || user.isBlank() ? null : user;
        this.computers = Set.copyOf(computers);
        String last = null;
        for (Path part : partitions()) {
            String name = part.getFileName().toString();
            startSizes.put(name, Files.size(part));
            last = name;
        }
        this.lastPartitionAtStart = last;
    }

    /**
     * Детектор для базы прогона или {@code null}, если журнал не найти (не та версия формата,
     * нет доступа к каталогу кластера) — прогон тогда идёт без него.
     *
     * @param exe1cv8 путь к исполняемому файлу, которым запускается прогон
     */
    public static SessionErrorProbe forInfobase(InfobaseReference ref, String user, String exe1cv8) {
        try {
            if (ref.getConnectionString() instanceof ServerConnectionString server
                    && !InfobaseExtensionSettings.isLoopbackServer(server)) return null;
            EventLogLocator.ResolvedLog log = new EventLogLocator().locate(ref);
            if (!log.exists || !Files.isRegularFile(log.logDir.resolve("1Cv8.lgf"))) return null;
            return new SessionErrorProbe(log.logDir, user, localComputerNames(), applicationOf(exe1cv8));
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    /**
     * Приложение журнала по исполняемому файлу: {@code 1cv8.exe} → {@code 1CV8}, {@code 1cv8c.exe}
     * → {@code 1CV8C}. Файл неизвестен — толстый клиент: так прогон запускается по умолчанию.
     */
    public static String applicationOf(String exe1cv8) {
        if (exe1cv8 == null || exe1cv8.isBlank()) return "1CV8";
        String name = exe1cv8.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (name.endsWith(".exe")) name = name.substring(0, name.length() - 4);
        return name.equals("1cv8c") ? "1CV8C" : "1CV8";
    }

    /**
     * Необработанная ошибка в своём сеансе — прогон снимается; ошибки других сеансов копятся в
     * {@link #foreignErrorNote()}.
     */
    @Override
    public String unhandledError() throws IOException {
        completeRead = false;
        authenticationFailed = false;
        Path lgf = logDir.resolve("1Cv8.lgf");
        if (!Files.isRegularFile(lgf)) return null;
        // Справочники перечитываются каждый раз: новый сеанс добавляет в них компьютер,
        // пользователя или событие, которых до запуска не было.
        EventLogReferences refs = new LgfParser().parse(lgf);
        LgpParser parser = new LgpParser(refs);
        boolean[] seenStart = { false };
        int[] candidates = { 0 };
        int[] refusedLogins = { 0 };
        boolean[] active = { false };
        String[] found = { null };
        List<String> foreign = new ArrayList<>();
        var parts = partitions();
        boolean complete = lastPartitionAtStart == null || parts.contains(logDir.resolve(lastPartitionAtStart));
        boolean[] logsStarts = { false };
        for (Path part : parts) {
            String name = part.getFileName().toString();
            if (lastPartitionAtStart != null && name.compareTo(lastPartitionAtStart) < 0) continue;
            var chunk = readAppended(part, startSizes.getOrDefault(name, 0L), MAX_READ_BYTES);
            if (chunk.text() == null) {
                if (!chunk.complete()) { complete = false; break; }
                continue;
            }
            try {
                var outcome = parser.stream(new BufferedReader(new StringReader(chunk.text())), null, rec -> {
                    if ("_$Session$_.AuthenticationError".equals(rec.event) && rec.loginMatches(user)
                            && !computers.isEmpty() && fromClient(rec)) refusedLogins[0]++;
                    if (SESSION_START.equals(rec.event)) {
                        logsStarts[0] = true;
                        // Свой сеанс — первый подходящий после запуска; следующие — чужие.
                        boolean matches = isOurs(rec);
                        if (matches) candidates[0]++;
                        if (observed == null && matches) {
                            observed = new ObservedSession(part, startSizes.getOrDefault(name, 0L), rec.session,
                                rec.dateRaw, rec.connectionId, rec.computerSeq, rec.applicationSeq, rec.userSeq);
                        }
                        if (matches && observed != null && (!observed.partition().equals(part) || !observed.startsAt(rec))) {
                            ambiguous = true;
                        }
                        if (observed != null && observed.number() == rec.session) {
                            active[0] = !seenStart[0] && observed.partition().equals(part) && observed.startsAt(rec);
                            if (active[0]) seenStart[0] = true;
                        }
                    } else if (active[0] && observed.finishesAt(rec)) {
                        active[0] = false;
                    } else if (PERFORM_ERROR.equals(rec.event)) {
                        if (active[0] && rec.session == observed.number() && rec.connectionId == observed.connection()) {
                            if (found[0] == null) found[0] = describe(rec);
                        } else if (foreign.size() < MAX_FOREIGN_NOTES) {
                            foreign.add(describe(rec));
                        }
                    }
                    return true;
                });
                // После пробела в журнале номер сеанса уже мог перейти к другому клиенту.
                if (outcome.partial() || !chunk.complete()) { complete = false; break; }
            } catch (IOException e) {
                complete = false;
                break;
            }
        }
        authenticationFailed = complete && observed == null && refusedLogins[0] == 1;
        completeRead = complete && logsStarts[0] && application != null && !computers.isEmpty();
        // На одном компьютере могут быть открыты два клиента того же типа. У сеанса
        // с неизвестной учёткой и при нескольких подходящих Start нет надёжной атрибуции.
        if (candidates[0] > 1) ambiguous = true;
        if (found[0] != null && (observedSession() == null || candidates[0] != 1 || !complete)) {
            if (foreign.size() < MAX_FOREIGN_NOTES) foreign.add(found[0]);
            found[0] = null;
        }
        foreignNote = foreign.isEmpty() ? null : String.join("; ", foreign);
        return found[0];
    }

    /**
     * Ошибки других сеансов, замеченные при последнем опросе, или {@code null}. Читается после
     * прогона и идёт в {@code warning}: прогон такие ошибки не снимают.
     */
    public String foreignErrorNote() {
        return foreignNote;
    }

    @Override public boolean authenticationFailed() { return authenticationFailed; }

    @Override public Boolean sessionStarted() {
        if (observed != null) return observedSession() != null ? Boolean.TRUE : null;
        return completeRead ? Boolean.FALSE : null;
    }

    @Override public Long matchedSession() {
        var session = observedSession();
        return session == null ? null : session.number();
    }

    /** Профиль с автоматическим выбором клиента определяет приложение после запуска процесса EDT. */
    void selectApplication(String value) { application = value; }

    public ObservedSession observedSession() {
        return ambiguous || user == null || computers.isEmpty() ? null : observed;
    }

    private boolean isOurs(EventRecord rec) {
        return fromClient(rec) && (user == null || user.equalsIgnoreCase(rec.user));
    }

    private boolean fromClient(EventRecord rec) {
        return application != null && application.equalsIgnoreCase(rec.application) && (computers.isEmpty()
            || rec.computer != null && computers.contains(rec.computer.toLowerCase(Locale.ROOT)));
    }

    private static String describe(EventRecord rec) {
        String comment = rec.comment == null ? "" : rec.comment.trim();
        if (comment.length() > MAX_COMMENT_CHARS) comment = comment.substring(0, MAX_COMMENT_CHARS) + "…";
        return "сеанс " + rec.session + " (" + rec.dateIso + "): " + comment;
    }

    /** Партиции журнала по возрастанию имени (оно же — время начала партиции). */
    private List<Path> partitions() throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(logDir)) {
            files.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lgp"))
                 .sorted()
                 .forEach(out::add);
        }
        return out;
    }

    /**
     * Текст партиции после {@code fromOffset}, начиная с первой целой записи, или {@code null},
     * если новых записей нет. С нуля — файл целиком: заголовок пропустит {@link LgpParser}.
     */
    static LogChunk readAppended(Path part, long fromOffset, int limit) throws IOException {
        long size = Files.size(part);
        if (size <= fromOffset) return new LogChunk(null, size == fromOffset, 0);
        // Байт перед смещением нужен, чтобы узнать запись, начатую ровно на нём.
        long start = fromOffset > 0 ? fromOffset - 1 : 0;
        int length = (int) Math.min(size - start, limit);
        byte[] bytes = new byte[length];
        try (InputStream in = Files.newInputStream(part)) {
            in.skipNBytes(start);
            int read = in.readNBytes(bytes, 0, length);
            if (read < length) bytes = java.util.Arrays.copyOf(bytes, read);
        }
        int recordStart = fromOffset == 0 ? 0 : firstRecordStart(bytes);
        String text = recordStart < 0 ? null : new String(bytes, recordStart, bytes.length - recordStart, StandardCharsets.UTF_8);
        return new LogChunk(text, start + bytes.length == size, bytes.length);
    }

    record LogChunk(String text, boolean complete, int bytesRead) {}

    /**
     * Позиция первой записи: {@code {} + 14 цифр даты + запятая сразу после перевода строки.
     * Вложенные списки записи ({@code {0,0}}, {@code {"U"}}) так не начинаются. Поиск по байтам
     * безопасен для UTF-8: все искомые символы — ASCII.
     */
    static int firstRecordStart(byte[] bytes) {
        for (int i = 0; i + 16 < bytes.length; i++) {
            if (bytes[i] != '\n' || bytes[i + 1] != '{') continue;
            boolean digits = true;
            for (int k = 2; k < 16 && digits; k++) {
                digits = bytes[i + k] >= '0' && bytes[i + k] <= '9';
            }
            if (digits && bytes[i + 16] == ',') return i + 1;
        }
        return -1;
    }

    /** Имена этого компьютера, под которыми 1С пишет его в журнал, в нижнем регистре. */
    static Set<String> localComputerNames() {
        Set<String> names = new HashSet<>();
        String env = System.getenv("COMPUTERNAME");
        if (env != null && !env.isBlank()) names.add(env.trim().toLowerCase(Locale.ROOT));
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.isBlank()) {
                String shortName = host.contains(".") ? host.substring(0, host.indexOf('.')) : host;
                names.add(shortName.toLowerCase(Locale.ROOT));
            }
        } catch (IOException | RuntimeException ignored) {
            // Имя по сети не узнать — остаётся переменная окружения.
        }
        return names;
    }
}
