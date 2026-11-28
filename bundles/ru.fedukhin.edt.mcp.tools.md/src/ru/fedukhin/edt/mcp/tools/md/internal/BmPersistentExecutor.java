package ru.fedukhin.edt.mcp.tools.md.internal;

import com._1c.g5.v8.bm.core.IBmNamespace;
import com._1c.g5.v8.bm.core.IBmPlatformTransaction;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmPlatformGlobalEditingContext;
import com._1c.g5.v8.bm.integration.IBmPlatformTask;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Выполняет single-namespace BM-задачу в <b>глобальном</b> контексте редактирования
 * с авто-сохранением изменений в ресурсы workspace (.mdo на диске).
 *
 * <p>{@link IBmModelManager#executeReadWriteTask} — это «редактирование вне
 * контекста»: изменения попадают в BM-индекс, но **не** в .mdo на диске.
 * Из-за этого после {@code create_md_object} / {@code set_md_property} /
 * {@code rename_*} workspace остаётся out-of-sync, F5 в IDE их не подхватывает,
 * а после рестарта BM откатывается к версии .mdo (как Stage 7b Task #9 показал).
 *
 * <p>Глобальный контекст ({@link IBmPlatformGlobalEditingContext}) — это
 * рекомендуемый EDT путь для рефакторингов и операций панелей: после успешного
 * {@code execute(...)} изменения автоматически сериализуются в .mdo
 * (см. EDT docs «Глобальный контекст редактирования»). Существующие
 * single-namespace task'и переиспользуются через
 * {@link IBmPlatformTransaction#getNamespaceBoundTransaction(IBmNamespace)} —
 * это namespace-scoped view над multi-namespace транзакцией.
 *
 * <p>Использовать вместо {@code bmModelManager.executeReadWriteTask(project, …)}
 * в любой мутирующей MdObject-операции.
 */
@Singleton
public class BmPersistentExecutor {

    private final IBmModelManager bmModelManager;
    private final EditGate gate;

    @Inject
    public BmPersistentExecutor(IBmModelManager bmModelManager) {
        this(bmModelManager, EditGate.forModel(bmModelManager));
    }

    /** Test seam. */
    public BmPersistentExecutor(IBmModelManager bmModelManager, EditGate gate) {
        this.bmModelManager = bmModelManager;
        this.gate = gate;
    }

    /**
     * Гейт редактируемости перед {@link #execute}: отказ приходит до открытия пишущей транзакции.
     * Вызывает инструмент, потому что цель знает только он; ненайденный FQN не запрет, про него
     * ответит сама задача.
     */
    public void requireEditable(IProject project, String fqn) throws ToolException {
        gate.requireEditable(project, fqn);
    }

    /**
     * Выполняет задачу в глобальном контексте.
     *
     * @param project — проект, чей namespace используется
     * @param description — человекочитаемое имя задачи (попадает в Undo/Redo и BM events)
     * @param task — single-namespace задача; получит namespace-scoped {@link IBmTransaction}
     * @return результат задачи
     */
    public <T> T execute(IProject project, String description,
                         IBmSingleNamespaceTask<T> task) {
        IBmNamespace ns = bmModelManager.getBmNamespace(project);
        IBmPlatformGlobalEditingContext ctx = bmModelManager.getGlobalEditingContext();
        T result = ctx.execute(description, null, null,
                (IBmPlatformTask<T>) (IBmPlatformTransaction ptxn) -> {
                    IBmTransaction nsTxn = ptxn.getNamespaceBoundTransaction(ns);
                    return task.execute(nsTxn);
                });
        // ctx.execute возвращается ДО того, как .mdo записан: сериализация асинхронна.
        // Ждём здесь, в единственной точке мутаций, — иначе каждый инструмент обязан помнить
        // про это сам, а rename_*/set_md_property не помнили, и немедленное чтение с диска
        // после них отдавало прежнее имя/значение (класс гонок BUG-03).
        BmSyncWaiter.awaitModelOrWarn(bmModelManager, project);
        return result;
    }
}
