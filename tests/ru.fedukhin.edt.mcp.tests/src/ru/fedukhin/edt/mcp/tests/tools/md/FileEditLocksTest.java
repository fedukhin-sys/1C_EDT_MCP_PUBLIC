package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Path;
import org.junit.After;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;

public class FileEditLocksTest {

    private final ExecutorService pool = Executors.newCachedThreadPool();

    @After
    public void tearDown() {
        pool.shutdownNow();
    }

    private static IFile file(String fullPath) {
        IFile f = mock(IFile.class);
        when(f.getFullPath()).thenReturn(new Path(fullPath));
        when(f.getName()).thenReturn(fullPath.substring(fullPath.lastIndexOf('/') + 1));
        return f;
    }

    /** Держит замок файла в другом потоке, пока не отпустят защёлку. */
    private Future<Void> holdInOtherThread(IFile f, CountDownLatch held, CountDownLatch release) {
        return pool.submit(() -> FileEditLocks.withLock(f, () -> {
            held.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        }));
    }

    @Test(timeout = 30_000)
    public void differentFiles_doNotBlock() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Void> holder = holdInOtherThread(file("/P/src/A.mdo"), held, release);
        assertTrue(held.await(10, TimeUnit.SECONDS));

        // Предел ожидания нулевой: чужой замок второго файла дал бы отказ сразу.
        assertEquals("ok", FileEditLocks.withLock(file("/P/src/B.mdo"), 0, () -> "ok"));

        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
    }

    @Test(timeout = 30_000)
    public void timeout_refusesWithName() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Void> holder = holdInOtherThread(file("/P/src/Каталог.mdo"), held, release);
        assertTrue(held.await(10, TimeUnit.SECONDS));

        boolean[] ran = {false};
        try {
            FileEditLocks.withLock(file("/P/src/Каталог.mdo"), 50, () -> {
                ran[0] = true;
                return null;
            });
            fail("истёкший предел обязан дать отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("/P/src/Каталог.mdo"));
            assertTrue(e.getMessage(), e.getMessage().contains("занят другой операцией (другой вызов MCP или ожидание сборки)"));
        }
        assertFalse("тело мимо замка не выполняется", ran[0]);

        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
    }

    /** На NTFS это один файл; разные замки вернули бы потерю правок при другом регистре в пути. */
    @Test(timeout = 30_000)
    public void sameFileDifferentCase_sharesLock() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Void> holder = holdInOtherThread(file("/P/src/Справочник.mdo"), held, release);
        assertTrue(held.await(10, TimeUnit.SECONDS));

        try {
            FileEditLocks.withLock(file("/p/SRC/СПРАВОЧНИК.MDO"), 50, () -> null);
            fail("другой регистр обязан попасть на тот же замок");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage().contains("MDO"));
        }

        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
    }

    @Test(timeout = 30_000)
    public void location_isPreferredOverWorkspacePath() throws Exception {
        // Два ресурса workspace (связанная папка) указывают на один файл на диске.
        java.io.File real = java.io.File.createTempFile("lock", ".mdo");
        try {
            IFile viaProject = file("/P/src/A.mdo");
            IFile viaLink = file("/Q/link/A.mdo");
            when(viaProject.getLocation()).thenReturn(new Path(real.getPath()));
            when(viaLink.getLocation()).thenReturn(new Path(real.getPath()));
            CountDownLatch held = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<Void> holder = holdInOtherThread(viaProject, held, release);
            assertTrue(held.await(10, TimeUnit.SECONDS));
            try {
                FileEditLocks.withLock(viaLink, 50, () -> null);
                fail("один файл на диске обязан дать один замок");
            } catch (ToolException expected) {
                assertTrue(expected.getMessage().contains("/Q/link/A.mdo"));
            }
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            assertTrue(real.delete());
        }
    }

    @Test(timeout = 30_000)
    public void reentrant_sameThreadTakesLockAgain() throws Exception {
        IFile f = file("/P/src/A.mdo");
        assertEquals("inner", FileEditLocks.withLock(f, 0,
            () -> FileEditLocks.withLock(file("/P/src/a.mdo"), 0, () -> "inner")));
    }

    /**
     * Два инструмента берут одни и те же файлы в противоположном порядке, раз за разом. При захвате
     * в порядке аргументов они встали бы друг против друга и упёрлись в предел; порядок по ключу
     * не даёт ни одного отказа.
     */
    @Test(timeout = 60_000)
    public void oppositeOrder_noDeadlock() throws Exception {
        IFile a = file("/P/src/A.mdo");
        IFile b = file("/P/src/B.form");
        int rounds = 300;
        CyclicBarrier barrier = new CyclicBarrier(2);
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger overlaps = new AtomicInteger();

        Future<Integer> first = pool.submit(() -> crossing(List.of(a, b), rounds, barrier, inside, overlaps));
        Future<Integer> second = pool.submit(() -> crossing(List.of(b, a), rounds, barrier, inside, overlaps));

        assertEquals(Integer.valueOf(rounds), first.get(50, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(rounds), second.get(50, TimeUnit.SECONDS));
        assertEquals("секция под двумя замками не пересекается", 0, overlaps.get());
    }

    private static int crossing(List<IFile> files, int rounds, CyclicBarrier barrier,
            AtomicInteger inside, AtomicInteger overlaps) throws Exception {
        int done = 0;
        for (int i = 0; i < rounds; i++) {
            barrier.await(20, TimeUnit.SECONDS);
            FileEditLocks.withLocks(files, 5_000, () -> {
                if (inside.incrementAndGet() != 1) {
                    overlaps.incrementAndGet();
                }
                Thread.yield();
                inside.decrementAndGet();
                return null;
            });
            done++;
        }
        return done;
    }

    @Test(timeout = 30_000)
    public void refusalOnSecondFile_releasesFirst() throws Exception {
        IFile a = file("/P/src/A.mdo");
        IFile b = file("/P/src/B.mdo");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Void> holder = holdInOtherThread(b, held, release);
        assertTrue(held.await(10, TimeUnit.SECONDS));

        try {
            FileEditLocks.withLocks(List.of(a, b), 50, () -> null);
            fail("второй файл занят");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage().contains("/P/src/B.mdo"));
        }
        // Другой поток обязан получить первый файл без ожидания.
        assertEquals("free", pool.submit(() -> FileEditLocks.withLock(a, 0, () -> "free")).get(10, TimeUnit.SECONDS));

        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
    }

    @Test(timeout = 30_000)
    public void bodyFailure_passesThroughAndReleases() throws Exception {
        IFile f = file("/P/src/Leak.mdo");
        ToolException refusal = new ToolException("отказ правки");
        try {
            FileEditLocks.withLock(f, () -> {
                throw refusal;
            });
            fail();
        } catch (ToolException e) {
            assertSame("отказ правки доходит без обёртки", refusal, e);
        }
        try {
            FileEditLocks.withLock(f, () -> {
                throw new IOException("диск");
            });
            fail();
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("диск"));
        }
        assertEquals("после ошибки файл свободен", "ok",
            pool.submit(() -> FileEditLocks.withLock(f, 0, () -> "ok")).get(10, TimeUnit.SECONDS));
    }

    /** Замок на каждый файл живёт, пока нужен: иначе карта росла бы с каждым файлом проекта. */
    @Test(timeout = 30_000)
    public void lockEntriesDoNotLeak() throws Exception {
        for (int i = 0; i < 50; i++) {
            FileEditLocks.withLock(file("/Leak/src/File" + i + ".mdo"), () -> null);
        }
        IFile busy = file("/Leak/src/Busy.mdo");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Void> holder = holdInOtherThread(busy, held, release);
        assertTrue(held.await(10, TimeUnit.SECONDS));
        try {
            FileEditLocks.withLock(busy, 10, () -> null);
            fail();
        } catch (ToolException expected) {
            assertTrue(expected.getMessage().contains("Busy.mdo"));
        }
        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        // Другие тесты могли идти параллельно не будут: surefire гонит класс за классом.
        assertEquals(0, FileEditLocks.activeLocks());
    }

    @Test
    public void fileWithoutPath_refused() {
        IFile f = mock(IFile.class);
        when(f.getName()).thenReturn("X.mdo");
        try {
            FileEditLocks.withLock(f, () -> null);
            fail("без пути нет ключа: запись мимо замка недопустима");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("X.mdo"));
        }
    }

    /** Имя класса как у задания импорта EDT. */
    static final class ImportChangesJob extends org.eclipse.core.runtime.jobs.Job {
        final java.util.concurrent.CountDownLatch release;

        ImportChangesJob(String name, java.util.concurrent.CountDownLatch release) {
            super(name);
            this.release = release;
        }

        @Override protected org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor) {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return org.eclipse.core.runtime.Status.OK_STATUS;
        }
    }

    /** D3: правка не начинается, пока модель принимает прошлую правку проекта: запись посреди импорта терялась в модели. */
    @Test
    public void bodyWaitsForImportOfPreviousEdit() throws Exception {
        org.eclipse.core.resources.IFile f = file("/ЗондЗамка/src/C.mdo");
        org.eclipse.core.resources.IProject project = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(project.getName()).thenReturn("ЗондЗамка");
        org.mockito.Mockito.when(f.getProject()).thenReturn(project);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ImportChangesJob job = new ImportChangesJob("Импорт ресурсов проекта ЗондЗамка", release);
        job.schedule();
        java.util.concurrent.atomic.AtomicBoolean releasedBeforeBody = new java.util.concurrent.atomic.AtomicBoolean();
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            releasedBeforeBody.set(true);
            release.countDown();
        });
        releaser.start();
        boolean[] seen = new boolean[1];
        FileEditLocks.withLock(f, () -> {
            seen[0] = releasedBeforeBody.get();
            return null;
        });
        releaser.join();
        job.join();
        assertTrue("тело пошло раньше конца импорта", seen[0]);
    }
}
