package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.io.IOException;
import java.util.function.Supplier;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.ipc.InterProcessLock;
import ru.fedukhin.edt.mcp.core.jobs.McpJobs;

/**
 * Занята ли база монопольной операцией EDT_MCP (загрузка, деплой, восстановление) перед запуском клиента. Клиент,
 * поднятый посреди загрузки, держит файл базы или обрывает операцию, поэтому занятая база — отказ, а не молчаливый
 * запуск. Замок только смотрится ({@link InterProcessLock#inspect}), не удерживается: клиент живёт дольше любой
 * операции.
 *
 * <p>Не видит то, что замок не берёт: сеансы Enterprise и конфигуратора ({@code get_infobase_lock} о них тоже молчит).
 * Утилитный класс, в Guice не биндится.
 */
public final class InfobaseBusyGuard {

    private InfobaseBusyGuard() {}

    /**
     * @param allowBusy запуск разрешён и при занятой базе, но с предупреждением
     * @param jobs реестр заданий этого процесса: если держатель в нём, отказ называет {@code jobId}
     * @return предупреждение; {@code null}, если база свободна. Замок не удалось проверить — это тоже предупреждение
     *     ({@code stateUnknown}), а не отказ: сбой чтения файла замка не должен закрывать чистый запуск
     * @throws ToolException база занята и {@code allowBusy} не передан
     */
    public static String check(InfobaseReference infobase, boolean allowBusy, Supplier<McpJobs> jobs)
            throws ToolException {
        String key = InfobaseLockKey.of(infobase);
        InterProcessLock.State state;
        try {
            state = InterProcessLock.inspect(key);
        } catch (IOException | RuntimeException e) {
            return "stateUnknown: не удалось проверить, занята ли база '" + infobase.getName() + "' ("
                + McpJobs.describe(e) + "); запуск продолжен";
        }
        if (!state.locked()) {
            return null;
        }
        String holder = state.holder() == null ? "(держатель неизвестен)" : state.holder();
        String job = state.heldByThisProcess()
            ? jobs.get().liveHolder(key).map(j -> " Держит задание этой инстанции EDT " + j.id()
                + " (get_job_status, cancel_job).").orElse("")
            : "";
        String text = "база '" + infobase.getName() + "' занята: " + holder + "." + job;
        if (allowBusy) {
            return text + " Запуск продолжен по allowBusyInfobase=true: клиент может оборвать идущую операцию.";
        }
        throw new ToolException(text + " Запуск клиента посреди загрузки может её оборвать. Дождитесь конца"
            + " (get_infobase_lock) или передайте allowBusyInfobase=true.");
    }
}
