package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/**
 * Сверка снимка синхронизации после деплоя, только чтение: {@code getEqualityState}, совпадает ли снимок на диске со
 * снимком в памяти (после перезапуска EDT решает диск), сколько записей снимка без подписи (след забора из базы).
 * Справочная: на решение о деплое не влияет.
 */
public class SyncStateVerifier {

    /**
     * @param equality {@code EQUAL}, {@code NOT_EQUAL}, {@code LOADING}; {@code null} — неизвестно
     * @param sameAsMemory снимок на диске равен снимку в памяти; {@code null} — один из них не прочитан
     * @param emptySignatures записей снимка в памяти без подписи
     * @param warning что клиенту стоит знать; {@code null} — расхождений нет
     */
    public record Result(String equality, Boolean sameAsMemory, int emptySignatures, String warning) {

        public static Result unknown(String equality) {
            return new Result(equality, null, 0, null);
        }

        /** Поле {@code syncState} ответа. */
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("equality", equality);
            out.put("sameAsMemory", sameAsMemory);
            if (emptySignatures > 0) out.put("emptySignatures", emptySignatures);
            return out;
        }
    }

    private final SyncStateProbe probe;
    private final IV8ProjectManager projects;

    @Inject
    public SyncStateVerifier(SyncStateProbe probe, IV8ProjectManager projects) {
        this.probe = probe;
        this.projects = projects;
    }

    public Result verify(IProject project, InfobaseReference infobase) {
        String equality = null;
        try {
            IV8Project v8 = projects.getProject(project);
            IProject configuration = project;
            boolean extension = v8 instanceof IExtensionProject;
            if (extension) {
                IProject parent = ((IExtensionProject) v8).getParentProject();
                if (parent != null) configuration = parent;
            }
            equality = probe.read(project, extension ? ProjectSyncState.EXTENSION : ProjectSyncState.CONFIGURATION,
                infobase).equalityState();
            return summarize(project.getName(), equality, probe.snapshot(configuration, infobase,
                extension ? List.of(project.getName()) : List.of()));
        } catch (RuntimeException | LinkageError e) {
            return new Result(equality, null, 0, "снимок синхронизации не сверен: " + McpJobs.describe(e));
        }
    }

    /** Итог по снимку одного проекта. Записи проекта на диске нет — сравнение с пустым, как у {@link SyncStateReport}. */
    public static Result summarize(String project, String equality, EdtSyncSnapshot.Read snapshot) {
        EdtSyncSnapshot.Recorded memory = snapshot.memory() == null ? null : snapshot.memory().get(project);
        if (memory == null || snapshot.disk() == null) return Result.unknown(equality);
        EdtSyncSnapshot.Recorded disk = snapshot.disk().get(project);
        boolean same = SignatureDiff.sameSignatures(memory.files(), disk == null ? Map.of() : disk.files());
        int empty = 0;
        for (byte[] signature : memory.files().values()) {
            if (signature == null || signature.length == 0) empty++;
        }
        String warning = null;
        if (!same) {
            warning = "снимок синхронизации на диске не совпадает со снимком в памяти: после перезапуска EDT состояние "
                + "проекта может измениться (get_infobase_sync_state details=true)";
        }
        if (empty > 0) {
            String note = "в снимке синхронизации " + empty + " записей без подписи: эти файлы EDT считает изменёнными";
            warning = warning == null ? note : warning + "; " + note;
        }
        return new Result(equality, same, empty, warning);
    }
}
