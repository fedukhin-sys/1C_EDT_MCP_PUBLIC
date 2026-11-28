package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Быстрая предпроверка файла {@code .dt} перед загрузкой в базу (dep.E4, chk.G12).
 *
 * <p><b>Зачем.</b> Оборванное копирование оставляет файл «правильного» размера: Windows выделяет его целиком
 * сразу, а данные успевают лечь только в начало, дальше идут нули. Загрузка такого файла падает через
 * минуты («Ошибка формата потока») и оставляет базу частично пустой; проверка занимает секунды. Образец —
 * {@code dtcheck.py} из заметки {@code dt-restore-broken-copy-zero-tail}.
 *
 * <p><b>Что проверяется</b> (любое из этого — отказ с причиной):
 * <ol>
 *   <li>файл не короче {@link #MIN_SIZE} байт;</li>
 *   <li>начало — сигнатура {@code 1CIBDmpF} (в {@code dtcheck.py}: {@code 31434942446d7046});</li>
 *   <li>последние {@link #TAIL_SIZE} байт (или весь файл, если он короче) — не одни нули;</li>
 *   <li>выборки {@link #SAMPLE_SIZE} байт, равномерно по файлу ({@link #MAX_SAMPLES} штук), не показывают
 *       нулевую область: {@link #ZERO_RUN_REFUSE} подряд идущих выборки из одних нулей.</li>
 * </ol>
 * Файл целиком не читается: не больше {@code MAX_SAMPLES * SAMPLE_SIZE + TAIL_SIZE + 8} байт (около 16 МБ)
 * независимо от размера. Сбой чтения — тоже отказ с причиной, а не «файл исправен»: проверка, которую не
 * удалось выполнить, ничего не доказывает.
 *
 * <p><b>Предел.</b> Выборки частичные: нулевая дыра меньше расстояния между выборками (при 21 ГБ — около
 * 330 МБ) может проскочить. Оборванное копирование оставляет нули до самого конца файла, и его ловит проверка
 * хвоста; дыры в середине ловятся только крупные. Целостность содержимого проверяет сама загрузка.
 *
 * <p><b>Обрезанный файл ({@link #verifyStream}).</b> Файл, обрезанный по размеру, нулей не содержит. У {@code .dt} нет
 * ни заголовка с размером, ни завершающей структуры: после сигнатуры и одного байта идёт поток raw deflate до конца файла
 * (проверено на выгрузке 8.3.27: {@code 1CIBDmpF}, байт {@code 0x33}, deflate без остатка). По хвосту обрезку не
 * увидеть, только дочитав поток. Поэтому {@link #verifyStream} идёт по потоку с пределом времени и постоянной памятью:
 * успел — обрезка и порча найдены до загрузки; не успел — ответ «не проверено», это не отказ.
 */
public final class DtFileCheck {

    /** Сигнатура начала файла {@code .dt}. */
    static final byte[] SIGNATURE = "1CIBDmpF".getBytes(StandardCharsets.US_ASCII);

    /** Короче — не выгрузка базы. Допущение: настоящая выгрузка, даже пустой базы, заметно больше килобайта. */
    static final long MIN_SIZE = 1024;

    static final int TAIL_SIZE = 64 * 1024;
    static final int SAMPLE_SIZE = 256 * 1024;
    static final int MAX_SAMPLES = 64;

    /** Сколько выборок из одних нулей подряд считать нулевой областью (одна может оказаться случайной). */
    static final int ZERO_RUN_REFUSE = 2;

    private DtFileCheck() { }

    /**
     * @return причина отказа по-русски; пусто — файл прошёл все проверки
     */
    public static Optional<String> verify(Path file) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size < MIN_SIZE) {
                return Optional.of("файл «" + name + "» слишком короткий (" + size + " байт): это не выгрузка базы "
                    + "1С, возможно, копирование не закончилось");
            }
            byte[] head = new byte[SIGNATURE.length];
            read(channel, ByteBuffer.wrap(head), 0);
            if (!java.util.Arrays.equals(head, SIGNATURE)) {
                return Optional.of("файл «" + name + "» не выгрузка базы 1С: начало файла не «1CIBDmpF» (" + hex(head)
                    + "). Проверьте, что это файл .dt, а не архив или другой формат");
            }
            int tailLength = (int) Math.min(TAIL_SIZE, size);
            byte[] tail = new byte[tailLength];
            read(channel, ByteBuffer.wrap(tail), size - tailLength);
            if (allZero(tail, tailLength)) {
                return Optional.of(zeroTailReason(name, size, channel));
            }
            return sampleReason(name, size, channel);
        } catch (IOException | RuntimeException e) {
            return Optional.of("не удалось проверить файл «" + name + "»: " + e + ". Файл не считается исправным");
        }
    }

    /** Предел времени проверки потока на шаге check-dt: сама загрузка большого файла идёт минуты. */
    public static final Duration STREAM_LIMIT = Duration.ofSeconds(60);

    /** Длина до потока deflate: сигнатура и байт за ней. */
    private static final int STREAM_OFFSET = SIGNATURE.length + 1;

    /** Сколько распаковать, чтобы поверить, что формат тот: раньше сбой значит «другой формат», а не порчу. */
    private static final long FORMAT_PROVEN_BYTES = 64 * 1024;

    /**
     * Дочитывает поток deflate после {@link #verify}. Отказ только при доказанной порче: файл кончился раньше потока или
     * данные перестали разбираться, когда формат уже подтверждён. Формат не тот или срок вышел: пусто.
     *
     * @return причина отказа; пусто — дефектов не найдено (в том числе проверка не успела)
     */
    public static Optional<String> verifyStream(Path file, Duration limit) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        long deadline = System.nanoTime() + limit.toNanos();
        Inflater inflater = new Inflater(true);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            channel.position(STREAM_OFFSET);
            ByteBuffer input = ByteBuffer.allocate(1024 * 1024);
            byte[] output = new byte[1024 * 1024];
            while (!inflater.finished()) {
                if (System.nanoTime() > deadline) return Optional.empty();
                if (inflater.needsInput()) {
                    input.clear();
                    int read = channel.read(input);
                    if (read <= 0) {
                        return Optional.of("файл «" + name + "» оборван: сжатые данные кончились на " + size
                            + " байте, поток внутри файла не завершён. Файл обрезан при копировании или выгрузке: "
                            + "скопируйте файл заново, базу не трогайте");
                    }
                    inflater.setInput(input.array(), 0, read);
                }
                inflater.inflate(output);
                if (inflater.needsDictionary()) return Optional.empty();
            }
            return Optional.empty();
        } catch (DataFormatException e) {
            long produced = inflater.getBytesWritten();
            if (produced < FORMAT_PROVEN_BYTES) return Optional.empty();
            return Optional.of("файл «" + name + "» повреждён: сжатые данные не разбираются после " + produced
                + " байт распакованного содержимого (" + e.getMessage() + "). Скопируйте файл заново, базу не трогайте");
        } catch (IOException | RuntimeException e) {
            return Optional.empty();    // чтение уже проверял verify; проверка потока ничего не добавила
        } finally {
            inflater.end();
        }
    }

    /** Выборки по файлу: подряд идущие нулевые выборки — нулевая область. */
    private static Optional<String> sampleReason(String name, long size, FileChannel channel) throws IOException {
        long sampleSize = Math.min(SAMPLE_SIZE, size);
        int samples = (int) Math.max(1, Math.min(MAX_SAMPLES, size / sampleSize));
        byte[] buffer = new byte[(int) sampleSize];
        int run = 0;
        long runStart = -1;
        for (int i = 0; i < samples; i++) {
            long offset = samples == 1 ? 0 : (size - sampleSize) * i / (samples - 1);
            read(channel, ByteBuffer.wrap(buffer), offset);
            if (allZero(buffer, buffer.length)) {
                if (run == 0) runStart = offset;
                run++;
                if (run >= ZERO_RUN_REFUSE) {
                    return Optional.of("в файле «" + name + "» есть область из одних нулей, начиная примерно с "
                        + percent(runStart, size) + " (" + runStart + " байт из " + size + "): копирование оборвано "
                        + "или файл повреждён. Скопируйте файл заново, базу не трогайте");
                }
            } else {
                run = 0;
            }
        }
        return Optional.empty();
    }

    /** Хвост из нулей: найти, где данные кончаются, грубо, по выборкам с конца к началу. */
    private static String zeroTailReason(String name, long size, FileChannel channel) throws IOException {
        long sampleSize = Math.min(SAMPLE_SIZE, size);
        int samples = (int) Math.max(1, Math.min(MAX_SAMPLES, size / sampleSize));
        byte[] buffer = new byte[(int) sampleSize];
        long lastData = -1;
        for (int i = samples - 1; i >= 0; i--) {
            long offset = samples == 1 ? 0 : (size - sampleSize) * i / (samples - 1);
            read(channel, ByteBuffer.wrap(buffer), offset);
            if (!allZero(buffer, buffer.length)) {
                lastData = offset;
                break;
            }
        }
        String where = lastData < 0 ? "данных в выборках нет вовсе"
            : "данные кончаются примерно на " + percent(lastData, size) + " файла";
        return "файл «" + name + "» оборван: последние " + Math.min(TAIL_SIZE, size) / 1024 + " КБ из одних нулей ("
            + where + "). Копирование не закончилось: скопируйте файл заново, базу не трогайте";
    }

    private static void read(FileChannel channel, ByteBuffer target, long position) throws IOException {
        long at = position;
        while (target.hasRemaining()) {
            int n = channel.read(target, at);
            if (n < 0) throw new IOException("файл короче, чем сообщает размер (позиция " + at + ")");
            at += n;
        }
    }

    private static boolean allZero(byte[] data, int length) {
        for (int i = 0; i < length; i++) {
            if (data[i] != 0) return false;
        }
        return true;
    }

    private static String percent(long part, long total) {
        return String.format(Locale.ROOT, "%.1f%%", 100.0 * part / total);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }
}
