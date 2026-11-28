package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DtFileCheck;

/** Предпроверка {@code .dt}: dep.E4, chk.G12. Образец — {@code dtcheck.py} из заметки про оборванное копирование. */
public class DtFileCheckTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static final byte[] SIGNATURE = "1CIBDmpF".getBytes(StandardCharsets.US_ASCII);

    /** Файл с сигнатурой и случайными ненулевыми данными в первых {@code dataBytes}, дальше нули до {@code size}. */
    private Path dt(String name, long size, long dataBytes) throws IOException {
        Path file = tmp.getRoot().toPath().resolve(name);
        byte[] chunk = new byte[1 << 20];
        Random random = new Random(42);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(size);
            long written = 0;
            while (written < dataBytes) {
                int n = (int) Math.min(chunk.length, dataBytes - written);
                random.nextBytes(chunk);
                for (int i = 0; i < n; i++) if (chunk[i] == 0) chunk[i] = 1;
                if (written == 0) System.arraycopy(SIGNATURE, 0, chunk, 0, SIGNATURE.length);
                raf.seek(written);
                raf.write(chunk, 0, n);
                written += n;
            }
        }
        return file;
    }

    /** Как настоящая выгрузка: сигнатура, байт, поток raw deflate до конца файла. */
    private Path deflatedDt(String name, int uncompressed) throws IOException {
        byte[] data = new byte[uncompressed];
        new Random(7).nextBytes(data);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(SIGNATURE);
        out.write(0x33);
        java.util.zip.Deflater deflater = new java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true);
        try (java.util.zip.DeflaterOutputStream z = new java.util.zip.DeflaterOutputStream(out, deflater)) {
            z.write(data);
        }
        deflater.end();
        Path file = tmp.getRoot().toPath().resolve(name);
        Files.write(file, out.toByteArray());
        return file;
    }

    /** D8: обрезанный файл нулей не содержит и проходит verify, а поток внутри не завершён. */
    @Test
    public void truncatedStream_refused_namesFile() throws Exception {
        Path full = deflatedDt("full.dt", 1 << 20);
        assertEquals(Optional.empty(), DtFileCheck.verifyStream(full, java.time.Duration.ofSeconds(30)));

        byte[] bytes = Files.readAllBytes(full);
        Path cut = tmp.getRoot().toPath().resolve("обрезан.dt");
        Files.write(cut, java.util.Arrays.copyOf(bytes, bytes.length * 6 / 10));
        assertEquals(Optional.empty(), DtFileCheck.verify(cut));
        Optional<String> reason = DtFileCheck.verifyStream(cut, java.time.Duration.ofSeconds(30));
        assertTrue(reason.isPresent());
        assertTrue(reason.get(), reason.get().contains("обрезан.dt") && reason.get().contains("оборван"));
    }

    /** Не тот формат: это не повод для отказа, загрузку решит платформа. */
    @Test
    public void otherFormat_notRefused() throws Exception {
        assertEquals(Optional.empty(), DtFileCheck.verifyStream(dt("other.dt", 1 << 20, 1 << 20), java.time.Duration.ofSeconds(30)));
    }

    /** Срок вышел: проверка не успела, это не отказ. */
    @Test
    public void limitExpired_notRefused() throws Exception {
        Path full = deflatedDt("big.dt", 1 << 20);
        byte[] bytes = Files.readAllBytes(full);
        Path cut = tmp.getRoot().toPath().resolve("cut.dt");
        Files.write(cut, java.util.Arrays.copyOf(bytes, bytes.length / 2));
        assertEquals(Optional.empty(), DtFileCheck.verifyStream(cut, java.time.Duration.ZERO));
    }

    @Test
    public void validFile_passes() throws Exception {
        assertEquals(Optional.empty(), DtFileCheck.verify(dt("ok.dt", 6L << 20, 6L << 20)));
    }

    @Test
    public void validFile_smallerThanOneSample_passes() throws Exception {
        assertEquals(Optional.empty(), DtFileCheck.verify(dt("small.dt", 100_000, 100_000)));
    }

    /** Случай из заметки: данные только в начале, дальше до конца нули, размер «правильный». */
    @Test
    public void zeroTail_refused() throws Exception {
        Optional<String> reason = DtFileCheck.verify(dt("tail.dt", 10L << 20, 2L << 20));
        assertTrue(reason.isPresent());
        assertTrue(reason.get(), reason.get().contains("нул"));
        assertTrue(reason.get(), reason.get().contains("скопируйте файл заново"));
    }

    /** Нулевой хвост только в последних 64 КБ, остальное целое: этого достаточно для отказа. */
    @Test
    public void zeroLast64Kilobytes_refused() throws Exception {
        long size = 5L << 20;
        Optional<String> reason = DtFileCheck.verify(dt("tail64.dt", size, size - 64 * 1024));
        assertTrue(reason.isPresent());
    }

    @Test
    public void zeroHoleInTheMiddle_refused() throws Exception {
        long size = 20L << 20;
        Path file = dt("hole.dt", size, size);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.seek(4L << 20);
            raf.write(new byte[8 << 20]);
        }
        Optional<String> reason = DtFileCheck.verify(file);
        assertTrue(reason.isPresent());
        assertTrue(reason.get(), reason.get().contains("область из одних нулей"));
    }

    @Test
    public void wrongHeader_refused() throws Exception {
        Path file = dt("zip.dt", 1L << 20, 1L << 20);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.seek(0);
            raf.write("PK\u0003\u0004rest".getBytes(StandardCharsets.ISO_8859_1));
        }
        Optional<String> reason = DtFileCheck.verify(file);
        assertTrue(reason.isPresent());
        assertTrue(reason.get(), reason.get().contains("1CIBDmpF"));
    }

    @Test
    public void shortFile_refused() throws Exception {
        Path file = tmp.getRoot().toPath().resolve("short.dt");
        Files.write(file, SIGNATURE);
        Optional<String> reason = DtFileCheck.verify(file);
        assertTrue(reason.isPresent());
        assertTrue(reason.get(), reason.get().contains("слишком короткий"));
    }

    @Test
    public void emptyFile_refused() throws Exception {
        assertTrue(DtFileCheck.verify(Files.createFile(tmp.getRoot().toPath().resolve("empty.dt"))).isPresent());
    }

    /** Сбой чтения не маскируется под «файл исправен». */
    @Test
    public void unreadableFile_refusedNotPassed() {
        Optional<String> reason = DtFileCheck.verify(tmp.getRoot().toPath().resolve("нет-такого.dt"));
        assertTrue(reason.isPresent());
        assertTrue(reason.get(), reason.get().contains("не считается исправным"));
    }

    /** Большой файл проверяется без чтения целиком: файл в сотни мегабайт, данные в начале и в конце. */
    @Test
    public void largeSparseFile_checkedQuicklyWithoutReadingItAll() throws Exception {
        long size = 300L << 20;
        Path file = dt("big.dt", size, 1L << 20);
        // Нули посередине и данные в хвосте: пройдёт хвост, но выборки увидят дыру.
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            byte[] tail = new byte[1 << 20];
            java.util.Arrays.fill(tail, (byte) 7);
            raf.seek(size - tail.length);
            raf.write(tail);
        }
        long started = System.nanoTime();
        Optional<String> reason = DtFileCheck.verify(file);
        long millis = (System.nanoTime() - started) / 1_000_000;
        assertTrue(reason.isPresent());
        assertTrue("проверка заняла " + millis + " мс", millis < 20_000);
    }
}
