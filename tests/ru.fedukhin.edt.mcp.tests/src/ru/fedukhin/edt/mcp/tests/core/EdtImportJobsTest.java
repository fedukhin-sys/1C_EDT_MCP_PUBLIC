package ru.fedukhin.edt.mcp.tests.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;

/** Ожидание импорта: до начала задания {@code waitModelSynchronization} возвращается сразу (D2). */
public class EdtImportJobsTest {

    /** Имя класса как у {@code SynchronizationManager$ImportChangesJob}. */
    static final class ImportChangesJob extends Job {
        final CountDownLatch release;

        ImportChangesJob(String name, CountDownLatch release) {
            super(name);
            this.release = release;
        }

        @Override protected org.eclipse.core.runtime.IStatus run(IProgressMonitor monitor) {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Status.OK_STATUS;
        }
    }

    @Test
    public void noJobs_returnsAtOnce() throws Exception {
        assertEquals(EdtImportJobs.Outcome.FINISHED, EdtImportJobs.await("НетТакогоПроекта", 0, () -> false));
    }

    @Test
    public void runningJob_waitsUpToLimit_thenFinishes() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ImportChangesJob job = new ImportChangesJob("Импорт ресурсов проекта ЗондИмпорта", release);
        job.schedule();
        try {
            assertEquals("пока задание идёт, ответ по пределу", EdtImportJobs.Outcome.TIMEOUT,
                EdtImportJobs.await("ЗондИмпорта", 200, () -> false));
            assertEquals("чужой проект не ждём", EdtImportJobs.Outcome.FINISHED, EdtImportJobs.await("ДругойПроект", 0, () -> true));
            release.countDown();
            assertEquals(EdtImportJobs.Outcome.FINISHED, EdtImportJobs.await("ЗондИмпорта", 30_000, () -> false));
        } finally {
            release.countDown();
            job.join();
        }
    }

    /** Живой факт: задание висит в waitChanges при пустых вычислениях. Ждать его нельзя, модель уже приняла правку. */
    @Test
    public void jobHangsWhileIdle_stalled() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ImportChangesJob job = new ImportChangesJob("Импорт ресурсов проекта ЗондЗависания", release);
        job.schedule();
        try {
            long t0 = System.currentTimeMillis();
            assertEquals(EdtImportJobs.Outcome.STALLED, EdtImportJobs.await("ЗондЗависания", 60_000, () -> true));
            assertTrue(System.currentTimeMillis() - t0 < 30_000);
        } finally {
            release.countDown();
            job.join();
        }
    }
}
