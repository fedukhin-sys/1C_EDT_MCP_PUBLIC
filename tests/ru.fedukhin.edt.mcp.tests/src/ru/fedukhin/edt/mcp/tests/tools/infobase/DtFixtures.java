package ru.fedukhin.edt.mcp.tests.tools.infobase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Файл, который проходит предпроверку {@code .dt}: сигнатура {@code 1CIBDmpF} и ненулевые данные. */
final class DtFixtures {

    private DtFixtures() { }

    static Path validDt(Path file) throws IOException {
        byte[] data = new byte[8192];
        Arrays.fill(data, (byte) 7);
        byte[] signature = "1CIBDmpF".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(signature, 0, data, 0, signature.length);
        Files.write(file, data);
        return file;
    }
}
