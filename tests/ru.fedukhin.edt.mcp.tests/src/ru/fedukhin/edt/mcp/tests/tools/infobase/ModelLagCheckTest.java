package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ModelLagCheck;

public class ModelLagCheckTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void mismatch_listed() throws Exception {
        var root = tmp.getRoot().toPath();
        String key = "src/CommonModules/Заказы/Module.bsl";
        var file = root.resolve(key);
        Files.createDirectories(file.getParent());
        byte[] original = "\ufeff// Тест\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        var signatures = Map.of(key, MessageDigest.getInstance("SHA-256").digest(original));
        var match = ModelLagCheck.compare(root, signatures, 2);
        assertNull(match.warning());
        assertEquals(0, match.count());
        assertEquals(List.of(key), ModelLagCheck.compare(root, Map.of(), 2).paths());
        Files.writeString(file, "// Тест\n");
        assertEquals(List.of(key), ModelLagCheck.compare(root, signatures, 2).paths());
        Files.delete(file);
        var limited = ModelLagCheck.compare(root, signatures, 0);
        assertEquals(1, limited.count());
        assertEquals(List.of(), limited.paths());
    }
}
