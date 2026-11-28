package ru.fedukhin.edt.mcp.core.jobs;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.core.privacy.ContentPatterns;

/**
 * Синхронный ответ инструмента, работающего как задание: итог, если задание успело за {@code waitSeconds}, иначе
 * {@code jobId} для опроса. Клиент может получать статус короткими запросами до завершения операции.
 */
public final class JobAnswers {

    public static final int DEFAULT_WAIT_SECONDS = 45;
    /** Ниже наблюдаемого в Codex предела ожидания tools/call (300 с); тот же предел у {@code get_job_status}. */
    public static final int MAX_WAIT_SECONDS = 240;

    /**
     * Ключ результата задания: операция успела примениться, а задание остановлено отменой или лимитом. Ответ тогда
     * итог и {@code error} рядом, а не только отказ: иначе клиент решил бы, что операции не было.
     */
    public static final String APPLIED_DESPITE_STOP = "appliedDespiteStop";

    private JobAnswers() { }

    /** Свойство схемы {@code waitSeconds}. */
    public static Map<String, Object> waitProperty() {
        Map<String, Object> wait = new LinkedHashMap<>();
        wait.put("type", "integer");
        wait.put("minimum", 0);
        wait.put("maximum", MAX_WAIT_SECONDS);
        wait.put("default", DEFAULT_WAIT_SECONDS);
        wait.put("description", "Seconds to wait before returning a jobId. Poll get_job_status.");
        return wait;
    }

    /** @param value значение аргумента {@code waitSeconds}: читает его сам инструмент, как и объявляет в схеме */
    public static Duration waitArg(Object value) throws ToolException {
        return waitArg(value, DEFAULT_WAIT_SECONDS);
    }

    /** Неявное ожидание первого ответа также ограничено таймаутом транспорта. */
    public static Duration waitArg(Object value, int defaultSeconds) throws ToolException {
        if (value == null) return Duration.ofSeconds(Math.min(defaultSeconds, MAX_WAIT_SECONDS));
        if (!(value instanceof Number n)) throw new ToolException("waitSeconds must be an integer");
        int v = n.intValue();
        if (v < 0 || v > MAX_WAIT_SECONDS) {
            throw new ToolException("waitSeconds must be in [0, " + MAX_WAIT_SECONDS + "], got " + v);
        }
        return Duration.ofSeconds(v);
    }

    /**
     * Ждёт задание не дольше {@code wait} (блокирующе, см. {@link McpJob#await}).
     *
     * <p>Сбой или отмена становятся картой только в двух случаях: операция применена, хотя задание остановлено
     * ({@link #APPLIED_DESPITE_STOP}), и вызов подключён к чужому заданию (клиенту нужны машиночитаемые поля
     * подключения). Отказ {@code ToolSpecAdapter} маскирует всегда, а карту по флагу базы: поэтому {@code error}
     * маскируется здесь, иначе снятый флаг открыл бы значения из текста СУБД.
     *
     * @param echo что назвать в ответе, пока итога нет: имена проекта и базы, предупреждения вызова
     * @return итог задания с {@code jobId} и {@code status}; не успело — {@code jobId}, {@code status},
     *     {@code tool}, {@code echo} и {@code poll}
     * @throws ToolException задание завершилось сбоем или отменой: текст его ошибки, как отказ самого инструмента
     */
    public static Map<String, Object> answer(McpJobs.Launch launch, Map<String, Object> echo, Duration wait)
            throws ToolException {
        return answer(launch, echo, wait, result -> false);
    }

    /** Операция может вернуть диагностируемый итог даже при подтверждённой неудаче запуска. */
    public static Map<String, Object> answer(McpJobs.Launch launch, Map<String, Object> echo, Duration wait,
            java.util.function.Predicate<Map<String, Object>> hasOutcome) throws ToolException {
        McpJob job = launch.job();
        Map<String, Object> out = new LinkedHashMap<>();
        if (job.await(wait)) {
            Map<String, Object> result = job.result();
            boolean stopped = job.status() != JobStatus.SUCCEEDED;
            String error = job.error() != null ? job.error() : "задание " + job.status();
            if (stopped && !launch.attached() && !Boolean.TRUE.equals(result.get(APPLIED_DESPITE_STOP)) && !hasOutcome.test(result)) {
                throw new ToolException(error);
            }
            out.putAll(result);
            out.put("jobId", job.id());
            out.put("status", job.status().name());
            if (stopped) out.put("error", ContentPatterns.maskInline(error));
        } else {
            out.put("jobId", job.id());
            out.put("status", job.status().name());
            out.put("tool", job.tool());
            if (echo != null) out.putAll(echo);
            out.put("poll", "get_job_status");
        }
        if (launch.attached()) {
            out.put("attachedToRunningJob", true);
            out.put("attachedJobStartedAt", job.startedAt().toString());
            out.merge("warning", attachedNote(job), (a, b) -> a + " | " + b);
        }
        return out;
    }

    /** Подключение не проверяет, что изменилось за время задания: честно говорим об этом вызывающему. */
    private static String attachedNote(McpJob job) {
        return "new run not started: this call attached to job " + job.id() + " with the same arguments, started at "
            + job.startedAt() + ". Whatever changed after that moment may not be included: repeat the call after "
            + "the job ends if you changed something";
    }
}
