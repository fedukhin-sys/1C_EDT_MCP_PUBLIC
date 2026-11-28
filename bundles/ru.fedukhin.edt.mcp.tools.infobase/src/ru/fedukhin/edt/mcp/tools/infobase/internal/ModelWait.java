package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.wiring.ServiceAccess;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;
import ru.fedukhin.edt.mcp.core.api.EdtImportJobs;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/** Общее ожидание, пока BM EDT обработает изменения ресурсов проекта. */
final class ModelWait {

    private ModelWait() {}

    /** Нет службы или она сбоит: зависанием не считаем, ждём до предела. */
    private static boolean allComputed(IProject project) {
        try {
            return ServiceAccess.get(IDerivedDataManagerProvider.class).get(project).isAllComputed();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Предел ожидания задания импорта: как у самой {@code waitModelSynchronization}. */
    private static final long IMPORT_LIMIT_MS = 900_000L;

    /**
     * Задание импорта изменённых ресурсов проекта ({@link EdtImportJobs}), затем
     * {@code IBmModelManager.waitModelSynchronization} — штатное блокирующее ожидание (у EDT — не дольше 15 минут);
     * отмена задания его не прерывает. Без первого шага ожидание модели вернулось бы сразу, пока импорт не начат.
     *
     * @return {@code null} — дождались, иначе причина
     */
    static String waitForModel(IBmModelManager models, IProject project) {
        try {
            EdtImportJobs.Outcome imported = EdtImportJobs.await(project.getName(), IMPORT_LIMIT_MS, () -> allComputed(project));
            if (imported == EdtImportJobs.Outcome.TIMEOUT) {
                return "импорт изменений проекта не завершился за " + IMPORT_LIMIT_MS / 1000 + " с";
            }
            // Завис при пустых вычислениях: waitModelSynchronization висела бы до 15 минут, а правка уже в модели.
            if (imported == EdtImportJobs.Outcome.FINISHED) models.waitModelSynchronization(project);
            return null;
        } catch (OperationCanceledException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ожидание прервано";
        } catch (RuntimeException | LinkageError e) {
            return McpJobs.describe(e);
        }
    }
}
