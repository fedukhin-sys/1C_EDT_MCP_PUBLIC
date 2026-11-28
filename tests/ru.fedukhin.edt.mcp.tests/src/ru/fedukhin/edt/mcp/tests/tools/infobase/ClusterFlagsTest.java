package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ClusterFlags;
import ru.fedukhin.edt.mcp.tools.infobase.internal.RuntimeCli;

/**
 * {@code rac} через собственный {@code ras} (dep.E3): подставной {@code ProcessFactory}, живой кластер не нужен.
 * Образец вывода {@code rac} — заметки {@code 1c-dev-license-dead-sessions} и {@code prod-copy-restore-lock-jobs}
 * ({@code ключ : значение}, блоки через пустую строку).
 */
public class ClusterFlagsTest {

    private static final String CLUSTER_ID = "3f1d0f4e-aaaa-bbbb-cccc-111122223333";
    private static final String IB_ID = "9a7c0001-0000-0000-0000-000000000001";
    private static final String OTHER_IB_ID = "9a7c0002-0000-0000-0000-000000000002";
        private static final File RAC = new File("C:/1cv8/8.5.1.1423/bin/rac.exe");
    private static final String INFOBASE_PASSWORD = "Секрет-ИБ-123";
    private static final String CLUSTER_PASSWORD = "КластерПароль9";

    /** Подставной кластер: отвечает на команды {@code rac} и помнит флаги. */
    private static class FakeCluster implements RuntimeCli.ProcessFactory {
        final List<List<String>> commands = new ArrayList<>();
        boolean jobsDeny;
        boolean sessionsDeny;
        boolean ignoreUpdate;
        boolean infoUnparseable;
        int updateExit;
        String updateStderr = "";
        String clusterPort = "2541";
        String infobaseName = "Demo";
        Charset charset = StandardCharsets.UTF_8;
        int infoExit;

        @Override public Process start(List<String> command, File workingDir) throws IOException {
            commands.add(new ArrayList<>(command));
            String exe = command.get(0);
            if (!exe.endsWith("rac.exe")) throw new AssertionError("запущено не rac: " + command);
            String verb = command.get(1) + ":" + command.get(2);
            switch (verb) {
                case "cluster:list":
                    return process(0, "cluster                       : " + CLUSTER_ID + "\n"
                        + "host                          : srv\n"
                        + "port                          : " + clusterPort + "\n"
                        + "name                          : \"Локальный кластер\"\n", "");
                case "infobase:summary":
                    return process(0, "infobase : " + OTHER_IB_ID + "\nname     : Other\ndescr    : \"\"\n\n"
                        + "infobase : " + IB_ID + "\nname     : " + infobaseName + "\ndescr    : \"\"\n", "");
                case "infobase:info":
                    if (infoExit != 0) return process(infoExit, "", "Ошибка аутентификации");
                    if (infoUnparseable) return process(0, "infobase : " + IB_ID + "\nscheduled-jobs-deny : maybe\n", "");
                    return process(0, "infobase                : " + IB_ID + "\nname                    : " + infobaseName
                        + "\nsessions-deny           : " + (sessionsDeny ? "on" : "off")
                        + "\nscheduled-jobs-deny     : " + (jobsDeny ? "on" : "off") + "\n", "");
                case "infobase:update":
                    if (updateExit != 0) return process(updateExit, "", updateStderr);
                    if (!ignoreUpdate) {
                        for (String part : command) {
                            if (part.startsWith("--scheduled-jobs-deny=")) jobsDeny = part.endsWith("=on");
                            if (part.startsWith("--sessions-deny=")) sessionsDeny = part.endsWith("=on");
                        }
                    }
                    return process(0, "", "");
                default:
                    throw new AssertionError("неожиданная команда rac: " + command);
            }
        }

        Process process(int exit, String stdout, String stderr) {
            Process p = mock(Process.class);
            try {
                when(p.waitFor(anyLong(), any(TimeUnit.class))).thenAnswer(inv -> {
                    // как настоящий Process: выставленный флаг прерывания срывает ожидание
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    return true;
                });
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            when(p.exitValue()).thenReturn(exit);
            when(p.getInputStream()).thenReturn(new ByteArrayInputStream(stdout.getBytes(charset)));
            when(p.getErrorStream()).thenReturn(new ByteArrayInputStream(stderr.getBytes(charset)));
            return p;
        }

        List<List<String>> racCommands() {
            return commands.stream().filter(c -> c.get(0).endsWith("rac.exe")).toList();
        }

        List<String> find(String verb) {
            return racCommands().stream().filter(c -> (c.get(1) + ":" + c.get(2)).equals(verb)).findFirst()
                .orElseThrow(() -> new AssertionError("нет вызова " + verb + " в " + commands));
        }
    }

    private static InfobaseReference serverInfobase(String server, String ref) {
        InfobaseReference ib = mock(InfobaseReference.class);
        ServerConnectionString cs = mock(ServerConnectionString.class);
        when(cs.getServer()).thenReturn(server);
        when(cs.getReference()).thenReturn(ref);
        when(ib.getConnectionString()).thenReturn(cs);
        when(ib.getName()).thenReturn("Demo-EDT");
        when(ib.getVersion()).thenReturn("8.5.1");
        return ib;
    }

    private static ClusterFlags flags(FakeCluster cluster) {
        return new ClusterFlags(ib -> RAC, cluster, (host, port) -> true);
    }

    private static final ClusterFlags.Access ACCESS = new ClusterFlags.Access("Админ", INFOBASE_PASSWORD,
        "АдминКластера", CLUSTER_PASSWORD);

    // ---- пароли ----------------------------------------------------------------------------------------------

    /**
     * Пароли идут в rac аргументами (иначе утилита их не примет), но в текст ошибки, журнал и ответ командная
     * строка и эхо вывода попадают только замаскированными: и {@code --infobase-pwd=}, и {@code --cluster-pwd=}.
     */
    @Test
    public void commandLine_maskedInLog() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.updateExit = 1;
        cluster.updateStderr = "Ошибка: " + String.join(" ", "rac", "infobase", "update", "--cluster-user=АдминКластера",
            "--cluster-pwd=" + CLUSTER_PASSWORD, "--infobase-user=Админ", "--infobase-pwd=" + INFOBASE_PASSWORD,
            "--scheduled-jobs-deny=on") + " отклонена; пароль " + INFOBASE_PASSWORD + " неверен";
        ClusterFlags flags = flags(cluster);

        try {
            flags.setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ACCESS);
            fail("ожидался отказ");
        } catch (ToolException e) {
            String text = e.getMessage();
            assertFalse(text, text.contains(INFOBASE_PASSWORD));
            assertFalse(text, text.contains(CLUSTER_PASSWORD));
            assertTrue(text, text.contains("--infobase-pwd=***"));
            assertTrue(text, text.contains("--cluster-pwd=***"));
            assertTrue(text, text.contains("кодом 1"));
            assertFalse("в цепочке причин пароля тоже нет", causeChainText(e).contains(INFOBASE_PASSWORD));
        }
        // Сам rac пароли получил: без них команда не сработала бы.
        List<String> update = cluster.find("infobase:update");
        assertTrue(update.toString(), update.contains("--infobase-pwd=" + INFOBASE_PASSWORD));
        assertTrue(update.toString(), update.contains("--cluster-pwd=" + CLUSTER_PASSWORD));
        assertTrue(update.toString(), update.contains("--infobase-user=Админ"));
    }

    @Test
    public void maskedCommandLine_hidesBothPasswordOptions_evenWithSpacesInside() {
        String shown = ClusterFlags.maskedCommandLine(List.of("rac.exe", "infobase", "update",
            "--infobase-pwd=пароль с пробелом", "--cluster-pwd=\"в кавычках\"", "--cluster-pwd=x",
            "--scheduled-jobs-deny=on", "localhost:41545"));
        assertEquals("rac.exe infobase update --infobase-pwd=*** --cluster-pwd=*** --cluster-pwd=*** "
            + "--scheduled-jobs-deny=on localhost:41545", shown);
    }

    @Test
    public void mask_coversSpaceForm_literalSecrets_andKeepsPlainText() {
        String masked = ClusterFlags.mask("--cluster-pwd Тайна123 и --infobase-pwd=Другой1 и пароль Другой1 в тексте"
            + "; дальше", List.of("Другой1"));
        assertFalse(masked, masked.contains("Тайна123"));
        assertFalse(masked, masked.contains("Другой1"));
        assertTrue(masked, masked.contains("и пароль *** в тексте"));
        assertEquals("обычный текст", ClusterFlags.mask("обычный текст", List.of("абв")));
    }

    @Test
    public void accessToString_doesNotPrintPasswords() {
        String text = ACCESS.toString();
        assertFalse(text, text.contains(INFOBASE_PASSWORD));
        assertFalse(text, text.contains(CLUSTER_PASSWORD));
    }

    @Test
    public void stderrOfFailedRead_isMasked_andCredentialsOnlyWhereNeeded() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.infoExit = 1;
        ClusterFlags flags = flags(cluster);

        assertEquals(Optional.empty(), flags.readScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), ACCESS));

        // cluster list — без учётных данных; остальное — с ними
        assertFalse(cluster.find("cluster:list").toString().contains("--infobase-pwd"));
        assertFalse(cluster.find("cluster:list").toString().contains("--cluster-pwd"));
        assertTrue(cluster.find("infobase:summary").toString().contains("--cluster-pwd=" + CLUSTER_PASSWORD));
        assertFalse(cluster.find("infobase:summary").toString().contains("--infobase-pwd"));
    }

    // ---- ras: только работающий, свой не запускается ------------------------------------------------------------

    /** rac идёт на ras по адресу кластера: хост из строки подключения, порт менеджера плюс четыре. */
    @Test
    public void racUsesRasAtClusterHost_managerPortPlusFour() throws Exception {
        FakeCluster cluster = new FakeCluster();
        List<String> probed = new ArrayList<>();
        ClusterFlags flags = new ClusterFlags(ib -> RAC, cluster, (host, port) -> {
            probed.add(host + ":" + port);
            return true;
        });

        assertEquals(Optional.of(false), flags.readScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), ACCESS));

        assertEquals(List.of("srv:2545"), probed);
        for (List<String> rac : cluster.racCommands()) {
            assertEquals("srv:2545", rac.get(rac.size() - 1));
        }
    }

    @Test
    public void rasUnavailable_refusesBeforeLoad() throws Exception {
        FakeCluster cluster = new FakeCluster();
        ClusterFlags flags = new ClusterFlags(ib -> RAC, cluster, (host, port) -> false);
        InfobaseReference ib = serverInfobase("srv:2541", "Demo");

        try {
            flags.setScheduledJobsDenied(ib, true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertEquals("ras недоступен на srv:2545 (порт принят как порт менеджера 2541 плюс 4); "
                + "запустите ras вручную", e.getMessage());
        }
        assertEquals(Optional.empty(), flags.readScheduledJobsDenied(ib, ClusterFlags.Access.NONE));
        assertTrue("rac не вызывался, ничего не запускалось", cluster.commands.isEmpty());
    }

    /** ras не запускается ни при успехе, ни при сбое: фабрика процессов видит только rac. */
    @Test
    public void rasNeverStarted() throws Exception {
        FakeCluster ok = new FakeCluster();
        flags(ok).setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
        FakeCluster failing = new FakeCluster();
        failing.updateExit = 1;
        try {
            flags(failing).setSessionsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException expected) {
            // ожидаемый отказ rac
            assertTrue(expected.getMessage(), expected.getMessage().contains("rac infobase update"));
        }
        for (FakeCluster cluster : List.of(ok, failing)) {
            assertFalse(cluster.commands.isEmpty());
            for (List<String> command : cluster.commands) {
                assertTrue(command.toString(), command.get(0).endsWith("rac.exe"));
                assertFalse(command.toString(), command.stream().anyMatch(a -> a.startsWith("--port=")));
            }
        }
    }

    // ---- чтение и разбор -------------------------------------------------------------------------------------

    @Test
    public void readFlags_parsesOnOff() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.jobsDeny = true;
        ClusterFlags flags = flags(cluster);
        InfobaseReference ib = serverInfobase("srv:2541", "Demo");

        assertEquals(Optional.of(true), flags.readScheduledJobsDenied(ib, ClusterFlags.Access.NONE));
        assertEquals(Optional.of(false), flags.readSessionsDenied(ib, ClusterFlags.Access.NONE));
    }

    /** Не разобрано — пусто, а не «флаг снят»: иначе задания запустились бы на боевой копии. */
    @Test
    public void unparseableOutput_isEmpty_notFalse() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.infoUnparseable = true;

        assertEquals(Optional.empty(),
            flags(cluster).readScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), ClusterFlags.Access.NONE));
    }

    @Test
    public void racFailure_isEmpty_notFalse() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.infoExit = 1;

        assertEquals(Optional.empty(),
            flags(cluster).readScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), ClusterFlags.Access.NONE));
    }

    @Test
    public void fileInfobase_hasNoClusterFlags() throws Exception {
        InfobaseReference ib = mock(InfobaseReference.class);
        when(ib.getConnectionString()).thenReturn(mock(FileConnectionString.class));
        when(ib.getName()).thenReturn("File");
        FakeCluster cluster = new FakeCluster();

        assertFalse(ClusterFlags.isServerInfobase(ib));
        assertEquals(Optional.empty(), flags(cluster).readScheduledJobsDenied(ib, ClusterFlags.Access.NONE));
        try {
            flags(cluster).setScheduledJobsDenied(ib, true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не серверная"));
        }
        assertTrue("ras для файловой базы не запускается", cluster.commands.isEmpty());
    }

    @Test
    public void clusterWithOtherManagerPort_isNotFound() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.clusterPort = "1541";

        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не найден"));
            assertTrue(e.getMessage(), e.getMessage().contains("2541"));
        }
        assertTrue("флаг не менялся", cluster.racCommands().stream().noneMatch(c -> c.get(2).equals("update")));
    }

    @Test
    public void infobaseNotInCluster_refuses() {
        FakeCluster cluster = new FakeCluster();
        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("srv:2541", "Нет-такой"), true,
                ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Нет-такой"));
            assertTrue(e.getMessage(), e.getMessage().contains("не найдена"));
        }
    }

    /** Вывод rac на русской Windows в cp866: имя базы с кириллицей всё равно находится. */
    @Test
    public void cyrillicInfobaseName_inCp866Output_isFound() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.infobaseName = "Торговля";
        cluster.charset = Charset.forName("IBM866");

        assertEquals(Optional.of(false),
            flags(cluster).readScheduledJobsDenied(serverInfobase("srv:2541", "Торговля"), ClusterFlags.Access.NONE));
    }

    // ---- установка -------------------------------------------------------------------------------------------

    @Test
    public void set_updatesAndConfirmsByRereading() throws Exception {
        FakeCluster cluster = new FakeCluster();
        ClusterFlags flags = flags(cluster);

        ClusterFlags.Change change = flags.setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true,
            ClusterFlags.Access.NONE);

        assertEquals(Optional.of(false), change.before());
        assertTrue(change.after());
        assertTrue(change.changed());
        assertTrue(cluster.find("infobase:update").contains("--scheduled-jobs-deny=on"));
        assertTrue(cluster.jobsDeny);
        // чтение до, update, чтение после
        List<String> verbs = cluster.racCommands().stream().map(c -> c.get(1) + ":" + c.get(2)).toList();
        assertEquals(List.of("cluster:list", "infobase:summary", "infobase:info", "infobase:update", "infobase:info"),
            verbs);
        assertFalse("sessions-deny не трогается", cluster.sessionsDeny);
    }

    @Test
    public void set_alreadyDenied_isNotAChange() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.jobsDeny = true;

        ClusterFlags.Change change = flags(cluster).setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true,
            ClusterFlags.Access.NONE);

        assertEquals(Optional.of(true), change.before());
        assertFalse(change.changed());
    }

    @Test
    public void setSessionsDenied_usesItsOwnOption() throws Exception {
        FakeCluster cluster = new FakeCluster();

        ClusterFlags.Change change = flags(cluster).setSessionsDenied(serverInfobase("srv:2541", "Demo"), true,
            ClusterFlags.Access.NONE);

        assertTrue(change.after());
        assertTrue(cluster.find("infobase:update").contains("--sessions-deny=on"));
        assertFalse(cluster.find("infobase:update").toString().contains("scheduled-jobs-deny"));
    }

    /** rac ответил успехом, а перечитанное значение другое: не выдаётся за успех. */
    @Test
    public void set_notConfirmedByRereading_refuses() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.ignoreUpdate = true;

        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("запрошено on"));
            assertTrue(e.getMessage(), e.getMessage().contains("в кластере off"));
        }
    }

    @Test
    public void set_valueAfterUpdateUnreadable_refuses() throws Exception {
        FakeCluster cluster = new FakeCluster() {
            int infoCalls;

            @Override public Process start(List<String> command, File dir) throws IOException {
                if (command.size() > 2 && command.get(0).endsWith("rac.exe")
                        && (command.get(1) + ":" + command.get(2)).equals("infobase:info") && ++infoCalls == 2) {
                    commands.add(new ArrayList<>(command));
                    return process(0, "infobase : " + IB_ID + "\nname : Demo\n", "");
                }
                return super.start(command, dir);
            }
        };

        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("подтвердить значение перечитыванием не удалось"));
        }
    }

    @Test
    public void serverListWithSeveralHosts_isRefused() {
        FakeCluster cluster = new FakeCluster();
        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("a:1541,b:1541", "Demo"), true,
                ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не поддерживается"));
        }
        assertTrue(cluster.commands.isEmpty());
    }

    @Test
    public void serverWithoutPort_usesDefaultCluster() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.clusterPort = "1541";

        flags(cluster).readScheduledJobsDenied(serverInfobase("srv", "Demo"), ClusterFlags.Access.NONE);

        assertEquals("srv:1545", cluster.commands.get(0).get(cluster.commands.get(0).size() - 1));
    }

    private static String causeChainText(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) sb.append(c).append('\n');
        return sb.toString();
    }

    /** Повторная блокировка после загрузки не должна сорваться от уже выставленного флага прерывания. */
    @Test
    public void interruptedThread_stillReachesRac_andFlagIsRestored() throws Exception {
        FakeCluster cluster = new FakeCluster();
        ClusterFlags flags = flags(cluster);
        ClusterFlags.Change change;
        try {
            Thread.currentThread().interrupt();
            change = flags.setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
            assertTrue("флаг прерывания возвращён", Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertTrue(change.after());
        assertTrue(cluster.jobsDeny);
    }

    @Test
    public void hostStartingWithDash_isRefused() {
        FakeCluster cluster = new FakeCluster();
        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("-evil:1541", "Demo"), true,
                ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("начинается с '-'"));
        }
        assertTrue(cluster.commands.isEmpty());
    }

    /** rac infobase info с ненулевым кодом: set отказывает и ничего не меняет. */
    @Test
    public void set_infoExitNonZero_refusesWithoutUpdate() throws Exception {
        FakeCluster cluster = new FakeCluster();
        cluster.infoExit = 1;
        try {
            flags(cluster).setScheduledJobsDenied(serverInfobase("srv:2541", "Demo"), true, ClusterFlags.Access.NONE);
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("rac infobase info"));
        }
        assertTrue(cluster.racCommands().stream().noneMatch(c -> c.get(2).equals("update")));
        assertFalse(cluster.jobsDeny);
    }
}
