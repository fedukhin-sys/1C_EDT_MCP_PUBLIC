package ru.fedukhin.edt.mcp.core.api;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.Job;

/**
 * Ожидание импорта изменённых ресурсов проекта в модель EDT и автосборки вслед за ним.
 *
 * <p>Изменение файла ставит задание {@code SynchronizationManager$ImportChangesJob} уже в обработчике
 * {@code POST_CHANGE}, а признак импорта ({@code syncActivity}) оно выставляет, только когда начинает работать.
 * Поэтому {@code IBmModelManager.waitModelSynchronization}, вызванный в этом окне, возвращается сразу, а подпись файла
 * в хранилище ресурсов ещё прежняя. Своего семейства у задания нет: ищется по классу и имени, в котором EDT называет
 * проект. Класс не загружается и ничего о нём не требуется: на ветке EDT без такого задания ждать нечего.
 *
 * <p>Вслед за импортом идёт автосборка ({@link ResourcesPlugin#FAMILY_AUTO_BUILD}): она спит около 0,1 с и начинает
 * вычисления проверок. Пока она спит, очередь вычислений пуста и {@code isAllComputed} отвечает «всё готово» (живой зонд
 * 1.28.0). Поэтому ждём и её. Вызывать вне правила workspace: автосборке нужно это правило, ожидание дойдёт до предела.
 */
public final class EdtImportJobs {

    private static final String IMPORT_JOB_CLASS = "$ImportChangesJob";

    private EdtImportJobs() { }

    /** Итог ожидания. */
    public enum Outcome {
        /** Заданий нет. */
        FINISHED,
        /** Вышел предел. */
        TIMEOUT,
        /** Задание висит, а вычислений нет: см. {@link #STALL_MS}. {@code waitModelSynchronization} в этом состоянии висит тоже. */
        STALLED
    }

    /**
     * Живой факт (EDT 2026.1, сценарий probe_set_type_dependent): после открытия проекта и правки {@code ImportChangesJob}
     * минутами стоит в {@code waitChanges}, хотя вычислений нет и правка в модели уже есть. Столько подряд {@code idle}
     * при живом задании считается таким зависанием: между этапами настоящего импорта пауза мала (доли секунды).
     */
    public static final long STALL_MS = 3_000L;

    /** Шаг проверки {@code idle}: блокирующий {@code Job.join} с этим пределом. */
    private static final long SLICE_MS = 500L;

    /**
     * Блокирующее ожидание с пределом: задания проекта, поставленные к этому моменту и поставленные за время ожидания.
     *
     * @param idle вычисления проекта закончены ({@code IDerivedDataManager.isAllComputed})
     * @throws InterruptedException поток прерван
     */
    public static Outcome await(String projectName, long limitMs, BooleanSupplier idle) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Math.max(0L, limitMs);
        long idleSince = -1;
        List<Job> jobs = pending(projectName);
        while (!jobs.isEmpty()) {
            long now = System.currentTimeMillis();
            if (now >= deadline) return Outcome.TIMEOUT;
            if (!idle.getAsBoolean()) {
                idleSince = -1;
            } else if (idleSince < 0) {
                idleSince = now;
            } else if (now - idleSince >= STALL_MS) {
                return Outcome.STALLED;
            }
            jobs.get(0).join(Math.min(SLICE_MS, deadline - now), null);
            jobs = pending(projectName);
        }
        return Outcome.FINISHED;
    }

    /** Имена незавершённых импортов и сборок, затрагивающих проект. */
    public static List<Job> busyJobs(org.eclipse.core.resources.IProject project) {
        var jobs = pending(project.getName());
        for (Job job : Job.getJobManager().find(ResourcesPlugin.FAMILY_MANUAL_BUILD)) {
            var rule = job.getRule();
            if (rule == null || rule.isConflicting(project)) jobs.add(job);
        }
        return jobs.stream().filter(job -> job.getState() != Job.NONE).distinct().toList();
    }

    public static List<String> busyNames(org.eclipse.core.resources.IProject project) {
        return busyJobs(project).stream().map(Job::getName).distinct().sorted().toList();
    }

    /** Запущенный импорт может остаться в waitChanges после обработки модели. */
    public static boolean runningImport(Job job) {
        return job.getState() == Job.RUNNING && job.getClass().getName().endsWith(IMPORT_JOB_CLASS);
    }

    /** Незавершённые задания импорта проекта. */
    static List<Job> pending(String projectName) {
        List<Job> out = new ArrayList<>();
        for (Job job : Job.getJobManager().find(null)) {
            if (job.getClass().getName().endsWith(IMPORT_JOB_CLASS) && mentions(job, projectName)) out.add(job);
        }
        for (Job job : Job.getJobManager().find(ResourcesPlugin.FAMILY_AUTO_BUILD)) {
            out.add(job);
        }
        return out;
    }

    private static boolean mentions(Job job, String projectName) {
        String name = job.getName();
        return name != null && name.contains(projectName);
    }
}
