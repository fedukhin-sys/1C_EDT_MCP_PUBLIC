package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.validation.marker.v2.IMarkerManagerV2;
import com._1c.g5.wiring.ServiceAccess;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckCatalog;
import ru.fedukhin.edt.mcp.tools.quality.internal.CheckMarker;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerQuery;
import ru.fedukhin.edt.mcp.tools.quality.internal.MarkerReader;
import ru.fedukhin.edt.mcp.tools.quality.internal.ModelReadiness;

/**
 * Маркеры и готовность модели для {@link DeployPrecheck} из {@code tools.quality}. Службы берутся лениво, при первом
 * деплое, и в Guice не биндятся: инжектор у бандла один на все инструменты, и недоступная служба проверок не должна
 * лишать пользователя {@code create_infobase} и соседей. Сбой здесь становится предупреждением предпроверки.
 */
final class DeployMarkers {

    private final ModelReadiness readiness;
    private final MarkerReader reader;

    DeployMarkers(IBmModelManager models) {
        this.readiness = new ModelReadiness(models, ServiceAccess.get(IDerivedDataManagerProvider.class));
        this.reader = new MarkerReader(ServiceAccess.get(IMarkerManagerV2.class),
            new CheckCatalog(() -> ServiceAccess.get(ICheckRepository.class)),
            ServiceAccess.get(IResourceLookup.class));
    }

    /** Рефреш здесь не нужен: его с пределом уже сделала предпроверка. @return {@code null} — готовы, иначе причина */
    String awaitReady(IProject project, long limitMs) {
        return readiness.awaitSettled(project, limitMs) ? null
            : "модель или проверки проекта не успели за " + limitMs / 1000 + " с";
    }

    /**
     * Все маркеры проекта не дольше {@code limitMs}: большой проект читается долго (резолв пути идёт через BM), а
     * предпроверка идёт в потоке вызова.
     *
     * @throws IllegalStateException не успели или чтение упало
     */
    List<CheckMarker> read(IProject project, long limitMs) {
        AtomicReference<List<CheckMarker>> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                result.set(reader.query(project, MarkerQuery.of(null, null, null, null, null)).markers());
            } catch (Exception | LinkageError e) {
                failure.set(e);
            }
        }, "edt-mcp-deploy-markers");
        thread.setDaemon(true);
        thread.start();
        try {
            thread.join(limitMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("чтение маркеров прервано", e);
        }
        if (failure.get() != null) throw new IllegalStateException(failure.get().toString(), failure.get());
        if (result.get() == null) throw new IllegalStateException("не уложились в " + limitMs / 1000 + " с");
        return result.get();
    }
}
