package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertEquals;
import java.nio.file.Files;
import java.util.jar.Manifest;
import org.junit.Test;

public class BundleActivationPolicyTest {
    @Test public void everyActivatorBundleIsLazy() throws Exception {
        try (var bundles = Files.list(ToolRegistryReader.repoRoot().resolve("bundles"))) {
            for (var dir : bundles.toList()) {
                var mf = dir.resolve("META-INF/MANIFEST.MF");
                if (!Files.exists(mf)) continue;
                try (var in = Files.newInputStream(mf)) {
                    var headers = new Manifest(in).getMainAttributes();
                    if (headers.getValue("Bundle-Activator") != null) {
                        assertEquals(dir.getFileName().toString(), "lazy", headers.getValue("Bundle-ActivationPolicy"));
                    }
                }
            }
        }
    }
}
