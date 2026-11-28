package ru.fedukhin.edt.mcp.tests.tools.testrun;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.testrun.internal.IdeModuleScaffolder;

/**
 * {@link IdeModuleScaffolder#leftovers}: остатки после снятия раннера (chk.F3). Реальное файловое I/O во временном
 * каталоге, IProject и BM-исполнитель - моки; предел ожидания {@code Configuration.mdo} короткий.
 */
public class IdeModuleScaffolderLeftoversTest {

    private static final String NAME = "EDT_MCP_TestRunner_Клиент_Demo";
    private static final String FQN = "CommonModule." + NAME;
    private static final String LISTED = "<commonModules>" + FQN + "</commonModules>";

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private Path root;
    private Path configurationMdo;
    private IProject project;
    private IFolder modulesFolder;
    private IdeModuleScaffolder scaffolder;

    @Before
    public void setUp() throws Exception {
        root = tmp.newFolder("project").toPath();
        configurationMdo = root.resolve("src").resolve("Configuration").resolve("Configuration.mdo");
        Files.createDirectories(configurationMdo.getParent());
        Files.writeString(configurationMdo, "<mdclass:Configuration>\n</mdclass:Configuration>\n", StandardCharsets.UTF_8);

        IPath location = mock(IPath.class);
        when(location.toOSString()).thenReturn(root.toString());
        IPath mdoLocation = mock(IPath.class);
        when(mdoLocation.toFile()).thenReturn(configurationMdo.toFile());
        IFile mdoResource = mock(IFile.class);
        when(mdoResource.exists()).thenReturn(true);
        when(mdoResource.getLocation()).thenReturn(mdoLocation);
        modulesFolder = mock(IFolder.class);

        project = mock(IProject.class);
        when(project.getLocation()).thenReturn(location);
        when(project.getFile("src/Configuration/Configuration.mdo")).thenReturn(mdoResource);
        when(project.getFolder("src/CommonModules")).thenReturn(modulesFolder);

        scaffolder = new IdeModuleScaffolder(mock(BmPersistentExecutor.class), null, null, null, null, 300L);
    }

    @Test
    public void clean_noLeftovers() {
        assertTrue(scaffolder.leftovers(project, List.of(FQN)).isEmpty());
    }

    /** Строка стоит и после предела: BM пишет асинхронно, поэтому честно «запись может ещё идти», а не «не снят». */
    @Test
    public void configurationEntryStillThere_saysWriteMayStillBeGoing() throws Exception {
        Files.writeString(configurationMdo, "<c>" + LISTED + "</c>\n", StandardCharsets.UTF_8);

        List<String> left = scaffolder.leftovers(project, List.of(FQN));

        assertEquals(left.toString(), 1, left.size());
        assertTrue(left.get(0), left.get(0).contains("запись может ещё идти"));
        assertTrue(left.get(0), left.get(0).contains("перепроверьте"));
        assertFalse("не утверждает «не убрана»: " + left.get(0), left.get(0).contains("не убрана"));
    }

    /** Строка ушла во время ожидания: остатка нет. */
    @Test
    public void configurationEntryGoneDuringWait_isNotALeftover() throws Exception {
        Files.writeString(configurationMdo, "<c>" + LISTED + "</c>\n", StandardCharsets.UTF_8);
        scaffolder = new IdeModuleScaffolder(mock(BmPersistentExecutor.class), null, null, null, null, 5_000L);
        Thread remover = new Thread(() -> {
            try {
                Thread.sleep(150L);
                Files.writeString(configurationMdo, "<c></c>\n", StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        remover.start();

        List<String> left = scaffolder.leftovers(project, List.of(FQN));
        remover.join();

        assertTrue(left.toString(), left.isEmpty());
    }

    @Test
    public void moduleFolderOnDisk_isReported() throws Exception {
        Files.createDirectories(root.resolve("src").resolve("CommonModules").resolve(NAME));

        List<String> left = scaffolder.leftovers(project, List.of(FQN));

        assertEquals(left.toString(), 1, left.size());
        assertTrue(left.get(0), left.get(0).contains("остался на диске"));
    }

    /** Workspace обновляется один раз на вызов, а не на каждое из имён-кандидатов. */
    @Test
    public void refreshesWorkspaceOncePerCall() throws Exception {
        scaffolder.leftovers(project, List.of(FQN, "CommonModule.A", "CommonModule.B", "CommonModule.C"));

        verify(modulesFolder, times(1)).refreshLocal(anyInt(), any());
    }
}
