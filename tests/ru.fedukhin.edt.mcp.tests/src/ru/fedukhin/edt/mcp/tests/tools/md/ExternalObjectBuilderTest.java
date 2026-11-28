package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.core.dump.IExternalObjectDumper;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.ecore.EObject;
import org.junit.Before;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.ExternalObjectBuilder;

/**
 * Неудачная сборка не уничтожает прежний {@code .epf} (T73, A7): EDT пишет во временный
 * {@code UUID.part.epf}, а цель подменяется атомарным {@code move} только после проверки.
 */
public class ExternalObjectBuilderTest {

    private IExternalObjectDumper                dumper;
    private ExternalObjectBuilder.ObjectResolver resolver;
    private Path                                 dir;
    private Path                                 target;
    private final List<Path>                     dumpTargets = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        dir    = Files.createTempDirectory("edt-mcp-builder-test-");
        target = dir.resolve("Печать.epf");
        resolver = mock(ExternalObjectBuilder.ObjectResolver.class);
        when(resolver.resolve(any(), any())).thenReturn(mock(EObject.class));
        dumper = mock(IExternalObjectDumper.class);
    }

    private ExternalObjectBuilder.BuildRequest request() {
        return new ExternalObjectBuilder.BuildRequest(
            mock(IProject.class), "ExternalDataProcessor.Печать", target, 30);
    }

    private void dumperWrites(String content) throws Exception {
        doAnswer(inv -> {
            Path out = inv.getArgument(2);
            dumpTargets.add(out);
            Files.writeString(out, content);
            return null;
        }).when(dumper).dump(any(), any(), any(), any());
    }

    private void assertNoPartFiles() throws Exception {
        try (var files = Files.list(dir)) {
            assertFalse(files.anyMatch(f -> f.getFileName().toString().contains(".part.")));
        }
    }

    @Test
    public void partPath_keepsExtensionAndDirectory() {
        Path first = ExternalObjectBuilder.partPath(target);
        assertEquals(dir, first.getParent());
        assertTrue(first.getFileName().toString().endsWith(".part.epf"));
        assertFalse(first.equals(ExternalObjectBuilder.partPath(target)));
        assertTrue(ExternalObjectBuilder.partPath(dir.resolve("Отчёт.erf")).getFileName().toString().endsWith(".part.erf"));
    }

    @Test public void keepsUserFileNamedLikeLegacyPart() throws Exception {
        var existing = dir.resolve("Печать.part.epf");
        Files.writeString(existing, "пользовательский файл");
        dumperWrites("новая обработка");
        new ExternalObjectBuilder(dumper, resolver).build(request());
        assertEquals("пользовательский файл", Files.readString(existing));
        assertEquals("новая обработка", Files.readString(target));
    }

    @Test
    public void failedBuild_keepsPreviousFile() throws Exception {
        Files.writeString(target, "старый epf");
        doAnswer(inv -> { throw new IllegalStateException("сборка упала"); })
            .when(dumper).dump(any(), any(), any(), any());

        try {
            new ExternalObjectBuilder(dumper, resolver).build(request());
            fail("провал сборки обязан быть ошибкой");
        } catch (RuntimeException | ToolException expected) {
            // ожидаемо
        }
        assertEquals("старый epf", Files.readString(target));
        assertNoPartFiles();
    }

    @Test
    public void successfulBuild_replacesAtomically() throws Exception {
        Files.writeString(target, "старый epf");
        dumperWrites("новый epf");
        List<Path[]> moves = new ArrayList<>();
        ExternalObjectBuilder.FileMover mover = (src, dst) -> {
            moves.add(new Path[] {src, dst});
            // в момент move прежний файл ещё на месте, новый лежит рядом
            assertEquals("старый epf", Files.readString(dst));
            assertEquals("новый epf", Files.readString(src));
            java.nio.file.Files.move(src, dst, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        };

        ExternalObjectBuilder.BuildOutcome outcome =
            new ExternalObjectBuilder(dumper, resolver, mover).build(request());

        assertEquals(1, dumpTargets.size());
        Path part = dumpTargets.get(0);
        assertEquals(1, moves.size());
        assertEquals(part, moves.get(0)[0]);
        assertEquals(target, moves.get(0)[1]);
        assertEquals("новый epf", Files.readString(target));
        assertNoPartFiles();
        assertEquals(target, outcome.epfPath());
        assertTrue(outcome.warnings().isEmpty());
        assertEquals(Files.size(target), outcome.sizeBytes());
        assertEquals(Files.getLastModifiedTime(target).toInstant(), outcome.modifiedAt());
        assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(target))), outcome.sha256());
    }

    @Test public void outPathInsideProjectWarnsAboutBuilderLoop() throws Exception {
        IProject project = mock(IProject.class);
        when(project.getLocation()).thenReturn(org.eclipse.core.runtime.Path.fromOSString(dir.toString()));
        dumperWrites("обработка");
        var result = new ExternalObjectBuilder(dumper, resolver).build(
            new ExternalObjectBuilder.BuildRequest(project, "ExternalDataProcessor.Печать", target, 30));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("автосборку")));
    }

    @Test
    public void dumpWithoutOutput_stillReportedAsFailure() throws Exception {
        Files.writeString(target, "старый epf");
        // dump вернулся без ошибки и ничего не записал

        try {
            new ExternalObjectBuilder(dumper, resolver).build(request());
            fail("dump вхолостую обязан быть ошибкой");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("не создан"));
        }
        assertEquals("старый epf", Files.readString(target));
    }

    @Test
    public void staleOutput_notTakenAsSuccess() throws Exception {
        Files.writeString(target, "старый epf");
        doAnswer(inv -> {
            Path out = inv.getArgument(2);
            Files.writeString(out, "кэш");
            Files.setLastModifiedTime(out,
                FileTime.fromMillis(System.currentTimeMillis() - 3_600_000L));
            return null;
        }).when(dumper).dump(any(), any(), any(), any());

        try {
            new ExternalObjectBuilder(dumper, resolver).build(request());
            fail("файл старше начала сборки обязан быть отвергнут");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("старше"));
        }
        assertEquals("старый epf", Files.readString(target));
        assertNoPartFiles();
    }

    @Test
    public void atomicMoveUnavailable_refused() throws Exception {
        Files.writeString(target, "старый epf");
        dumperWrites("новый epf");
        ExternalObjectBuilder.FileMover mover = (src, dst) -> {
            throw new AtomicMoveNotSupportedException(src.toString(), dst.toString(), "нет");
        };

        try {
            new ExternalObjectBuilder(dumper, resolver, mover).build(request());
            fail("без атомарной подмены сборка обязана быть отвергнута, а не копировать");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("атомарн"));
        }
        assertEquals("старый epf", Files.readString(target));
        assertNoPartFiles();
    }

    @Test
    public void emptyOutput_refused() throws Exception {
        Files.writeString(target, "старый epf");
        dumperWrites("");

        try {
            new ExternalObjectBuilder(dumper, resolver).build(request());
            fail("пустой файл обязан быть отвергнут");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("пуст"));
        }
        assertEquals("старый epf", Files.readString(target));
        assertNoPartFiles();
    }

    @Test
    public void partInsideProjectBinDir_refused() throws Exception {
        Path projectDir = Files.createDirectories(dir.resolve("Проект"));
        Path binTarget  = Files.createDirectories(projectDir.resolve("bin")).resolve("Печать.epf");
        IProject project = mock(IProject.class);
        IPath location = mock(IPath.class);
        when(location.toFile()).thenReturn(projectDir.toFile());
        when(project.getLocation()).thenReturn(location);
        dumperWrites("новый epf");

        try {
            new ExternalObjectBuilder(dumper, resolver).build(new ExternalObjectBuilder.BuildRequest(
                project, "ExternalDataProcessor.Печать", binTarget, 30));
            fail("временный файл в bin/ проекта запустил бы автосборку EDT");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("bin"));
        }
        assertTrue("dump не должен был стартовать", dumpTargets.isEmpty());
    }
}
