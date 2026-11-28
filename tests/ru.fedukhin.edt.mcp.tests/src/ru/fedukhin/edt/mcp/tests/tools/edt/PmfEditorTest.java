package ru.fedukhin.edt.mcp.tests.tools.edt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.PmfEditor;

public class PmfEditorTest {
    @Test public void cyrillicBytesPreserved() {
        String manifest = "Manifest-Version: 1.0\r\nName: Тест\r\nRuntime-Version: 8.3.27\r\n\r\nName: Вложенная секция\r\nRuntime-Version: 8.3.27\r\n";
        for (var charset : java.util.List.of(StandardCharsets.UTF_8, java.nio.charset.Charset.forName("windows-1251"))) {
            byte[] before = manifest.getBytes(charset);
            assertArrayEquals(manifest.replaceFirst("8\\.3\\.27", "8.5.1").getBytes(charset), PmfEditor.read(before).replace("8.5.1"));
            assertArrayEquals(before, PmfEditor.read(before).replace("8.3.27"));
        }
    }

    @Test public void runtimeVersionReplaced() {
        var pmf = PmfEditor.read("runtime-version:  8.3.27 \n".getBytes(StandardCharsets.US_ASCII));
        assertEquals("8.3.27", pmf.version());
        assertEquals("runtime-version:  8.5.1 \n", new String(pmf.replace("8.5.1"), StandardCharsets.US_ASCII));
        assertThrows(IllegalArgumentException.class, () -> pmf.replace("8.5.1\nName: X"));
    }

    @Test public void ambiguousAndMissingHeadersRefused() {
        for (String value : java.util.List.of("Runtime-Version: 8.3.27\nRuntime-Version: 8.5.1",
                "Manifest-Version: 1.0\n\nRuntime-Version: 8.3.27", "Runtime-Version: 8.3.27\n 0",
                "Runtime-Version: 8.3.27.999")) {
            assertThrows(IllegalArgumentException.class, () -> PmfEditor.read(value.getBytes(StandardCharsets.US_ASCII)));
        }
    }
}
