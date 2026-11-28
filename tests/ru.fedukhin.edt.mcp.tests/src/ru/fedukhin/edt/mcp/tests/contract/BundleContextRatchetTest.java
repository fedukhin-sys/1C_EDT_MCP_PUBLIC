package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;

/**
 * У бандла без {@code Bundle-ActivationPolicy: lazy} EDT его не активирует (в {@code bundles.info} autostart=false), и
 * {@code Bundle.getBundleContext()} = {@code null}. Поэтому каждый бандл, чей код зовёт {@code getBundleContext()},
 * обязан объявлять {@code lazy}.
 */
public class BundleContextRatchetTest {

    @Test
    public void bundlesCallingGetBundleContextAreLazy() throws IOException {
        Path root = ToolRegistryReader.repoRoot();
        List<String> bad = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(root.resolve("bundles"))) {
            for (Path bundle : dirs.sorted().collect(Collectors.toList())) {
                Path src = bundle.resolve("src");
                Path manifest = bundle.resolve("META-INF/MANIFEST.MF");
                if (!Files.isDirectory(src) || !Files.exists(manifest)) continue;
                boolean calls;
                try (Stream<Path> walk = Files.walk(src)) {
                    calls = walk.filter(p -> p.toString().endsWith(".java")).anyMatch(p -> {
                        try {
                            return Files.readString(p, StandardCharsets.UTF_8).contains(".getBundleContext()");
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                }
                String mf = Files.readString(manifest, StandardCharsets.UTF_8);
                if (calls && !mf.contains("Bundle-ActivationPolicy: lazy")) bad.add(bundle.getFileName().toString());
            }
        }
        assertTrue("Бандлы с getBundleContext() без Bundle-ActivationPolicy: lazy: " + bad, bad.isEmpty());
    }

    @Test
    public void clientBundleIsLazy() throws IOException {
        Path mf = ToolRegistryReader.repoRoot().resolve("bundles/ru.fedukhin.edt.mcp.tools.client/META-INF/MANIFEST.MF");
        assertTrue(Files.readString(mf, StandardCharsets.UTF_8).contains("Bundle-ActivationPolicy: lazy"));
    }
}
