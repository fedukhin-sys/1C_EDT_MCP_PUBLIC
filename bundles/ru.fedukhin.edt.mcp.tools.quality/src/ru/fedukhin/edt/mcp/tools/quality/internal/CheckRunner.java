package ru.fedukhin.edt.mcp.tools.quality.internal;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com.e1c.g5.v8.dt.check.ICheckScheduler;
import jakarta.inject.Inject;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.ToolException;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Synchronous-by-timeout wrapper around {@link ICheckScheduler}. Schedules a validation
 * pass and waits for the derived-data pipeline to finish via
 * {@link IDerivedDataManager#waitAllComputations(long)} (Spike 3). Then reads the resulting
 * markers via {@link MarkerReader}.
 *
 * <p>API note (vs. Plan 2 draft): {@link IDerivedDataManagerProvider} lives in
 * {@code com._1c.g5.v8.dt.core.platform} but {@link IDerivedDataManager} itself is in
 * {@code com._1c.g5.v8.derived}. The provider's accessor is {@code get(IProject)}
 * (not {@code getDerivedDataManager}). {@code waitAllComputations} declares
 * {@code InterruptedException}; on interrupt we restore the flag and treat the run as
 * uncompleted.
 */
public class CheckRunner {

    private final ICheckScheduler             scheduler;
    private final MarkerReader                markerReader;
    private final ModelReadiness              readiness;

    @Inject
    public CheckRunner(ICheckScheduler scheduler,
                       IDerivedDataManagerProvider derivedDataProvider,
                       MarkerReader markerReader,
                       IBmModelManager bmModelManager) {
        this.scheduler    = scheduler;
        this.markerReader = markerReader;
        this.readiness    = new ModelReadiness(bmModelManager, derivedDataProvider);
    }

    /**
     * @param project     IProject to validate (required)
     * @param scopeObjects collection of scope objects (Long/String/URI per Spike 3); pass
     *                    null/empty list for "whole project"
     * @param path        project-relative путь того же scope'а (или {@code null} для проекта
     *                    целиком) - им фильтруются вычитываемые маркеры: без этого клиент,
     *                    попросивший проверить один файл, получал маркеры всей конфигурации
     * @param checkIds    set of full CheckUid strings (or empty for "all enabled checks")
     * @param waitSeconds общий предел ожидания (синхронизация модели и вычисления),
     *                    зажимается снаружи в [1, 600]
     * @param clearFirst  if true and checkIds is non-empty, runs {@link ICheckScheduler#scheduleClearance}
     *                    before validation
     * @throws ToolException если у проекта нет загруженной BM-модели (закрыт, ещё открывается)
     */
    public CheckRunResult run(IProject project,
                              List<Object> scopeObjects,
                              String path,
                              Set<String> checkIds,
                              int waitSeconds,
                              boolean clearFirst) throws ToolException {
        Set<String> ids = checkIds == null ? Collections.emptySet() : new LinkedHashSet<>(checkIds);
        List<Object> scope = scopeObjects == null ? Collections.emptyList() : scopeObjects;
        if (!readiness.hasModel(project)) {
            throw new ToolException("project '" + project.getName() + "' has no loaded BM model "
                    + "(it is closed, still opening or not an EDT project); retry after EDT finishes "
                    + "loading the project");
        }

        long deadline = System.currentTimeMillis() + waitSeconds * 1000L;
        // Файл мог быть записан мимо workspace: без refresh маркер и время файла расходятся.
        // refreshLocal без срока может повесить вызов: монитор со сроком в рамках waitSeconds.
        boolean refreshed = readiness.refresh(project, waitSeconds * 1000L);
        // Ожидание модели - в отдельном потоке с пределом: в первые минуты после старта EDT оно висит.
        ModelReadiness.SyncOutcome sync =
                readiness.awaitSynchronization(project, deadline - System.currentTimeMillis());

        if (clearFirst && !ids.isEmpty()) {
            scheduler.scheduleClearance(project, ids, new NullProgressMonitor());
        }
        scheduler.scheduleValidation(project, ids, scope, new NullProgressMonitor());

        // waitAllComputations (а не только важные данные) ждёт именно проверки: сегмент NORMAL.
        // Сбой синхронизации (закрытая модель, LinkageError) не отменяет это ожидание: ждём на остатке бюджета.
        boolean computed = readiness.awaitComputations(project,
                Math.max(1L, deadline - System.currentTimeMillis()));
        boolean completed = refreshed && sync.done() && computed;

        List<CheckMarker> markers = markerReader.read(project, path, null,
                ids.isEmpty() ? null : ids, null);

        return new CheckRunResult(completed, waitSeconds, markers,
                CheckRunResult.SeveritySummary.of(markers),
                Collections.emptySet(), readiness.isReady(project),
                sync.done() ? (refreshed ? null : "refreshLocal не уложился в " + waitSeconds + " с")
                        : sync.status().name().toLowerCase() + ": " + sync.reason());
    }
}
