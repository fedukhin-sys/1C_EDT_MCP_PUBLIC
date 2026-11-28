package ru.fedukhin.edt.mcp.tools.quality.internal;

import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.validation.marker.IExtraInfoMap;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerFilter;
import com._1c.g5.v8.dt.validation.marker.StandardExtraInfo;
import com._1c.g5.v8.dt.validation.marker.v2.IMarkerManagerV2;
import com._1c.g5.v8.dt.validation.marker.v2.IMarkerReader;
import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Читает EDT-маркеры движка проверок и преобразует их в MCP-DTO {@link CheckMarker}.
 *
 * <p>NB: это НЕ Eclipse {@code IMarker} — EDT использует проприетарное BM-binary хранилище маркеров
 * (Spike 2). Доступ выполняется через
 * {@link IMarkerManagerV2#createReader(java.util.Collection)} →
 * {@link IMarkerReader#markers(MarkerFilter...)}.
 *
 * <p>Spike 2 §126: ключ строки в {@link Marker#getExtraInfo()} — {@code "line"}
 * (см. {@link StandardExtraInfo#TEXT_LINE}); карта типизирована как
 * {@link IExtraInfoMap} extends {@code Map<String,String>}, поэтому числовое значение приходит
 * строкой и парсится явно.
 *
 * <p>Фильтры серьёзности / списка checkIds / источника применяются после чтения, потому что
 * пост-преобразование делается над небольшим потоком; фильтр scope по проекту выполняет уже сам
 * reader (Spike 2 §90 {@code MarkerIndex.CHECK_ID}).
 */
public class MarkerReader {

    private final IMarkerManagerV2 markerManager;
    private final CheckCatalog     catalog;
    private final IResourceLookup  resourceLookup;
    private final Provider<ICheckRepository> checkRepository;

    @Inject
    public MarkerReader(IMarkerManagerV2 markerManager, CheckCatalog catalog,
                        IResourceLookup resourceLookup, Provider<ICheckRepository> checkRepository) {
        this.markerManager   = markerManager;
        this.catalog         = catalog;
        this.resourceLookup  = resourceLookup;
        this.checkRepository = checkRepository;
    }

    /** Без репозитория проверок: короткие идентификаторы в {@code checkIds} не разворачиваются в полные. */
    public MarkerReader(IMarkerManagerV2 markerManager, CheckCatalog catalog,
                        IResourceLookup resourceLookup) {
        this(markerManager, catalog, resourceLookup, null);
    }

    /**
     * Итог чтения с фильтрами: маркеры и счётчики, по которым видно, что фильтр не «съел»
     * всё молча.
     *
     * @param markers               маркеры, прошедшие все фильтры
     * @param filteredOutWithoutPath маркеры, отсеянные фильтром пути только потому, что не
     *                              резолвятся в файл (маркеры уровня конфигурации, удалённые объекты)
     * @param pathMatched           сколько маркеров прошло фильтр пути (остальные фильтры уже применены)
     * @param objectsNotFound       запрошенные {@code objects}, которых нет в проекте
     * @param warnings              пояснения для клиента; пусто, если всё в порядке
     * @param objectsUnsupported    запрошенные {@code objects} с видом вне таблицы {@link MdTypeNames}
     *                              или без формы «Вид.Имя»: маркеры по ним не искались
     * @param unattributed          маркеры, чьего владельца не удалось определить (нет представления
     *                              и нет разрешённого пути): фильтром {@code objects} не оценены
     */
    public record Result(List<CheckMarker> markers, int filteredOutWithoutPath, int pathMatched,
                         List<String> objectsNotFound, List<String> warnings,
                         List<String> objectsUnsupported, int unattributed) {
        public Result(List<CheckMarker> markers, int filteredOutWithoutPath, int pathMatched,
                      List<String> objectsNotFound, List<String> warnings) {
            this(markers, filteredOutWithoutPath, pathMatched, objectsNotFound, warnings, List.of(), 0);
        }
    }

    /**
     * Читает маркеры для {@code project} по разобранным фильтрам.
     *
     * <p>Порядок фильтров — от дешёвых к дорогим: серьёзность, проверка, источник, объект
     * (по представлению маркера), и только прошедшие идут в резолв пути через BM.
     */
    public Result query(IProject project, MarkerQuery q) {
        return query(project, q, Long.MAX_VALUE);
    }

    /** Для полного снимка прекращаем перечисление при достижении предела записи. */
    public Result queryBaseline(IProject project) {
        return query(project, MarkerQuery.all(), MarkerBaselines.MAX_MARKERS);
    }

    private Result query(IProject project, MarkerQuery q, long maxRead) {
        commitPending(project);
        IMarkerReader reader = markerManager.createReader(Collections.singleton(project));
        List<CheckMarker> hits = new ArrayList<>();
        int[] withoutPath = {0};
        int[] pathMatched = {0};
        int[] unattributed = {0};
        Set<MarkerQuery.Owner> ownersHit = new HashSet<>();
        Set<String> wantedIds = expandCheckIds(project, q.checkIds());
        reader.markers(new MarkerFilter[0]).limit(maxRead).forEach(m -> {
            String rawSeverity = m.getSeverity() == null ? null : m.getSeverity().name();
            String severity = IssueSeverityName.fromEdtName(rawSeverity);
            if (!q.matchesSeverity(severity)) return;
            String sourceType = m.getSourceType();
            if (!wantedIds.isEmpty() && !matchesCheckId(wantedIds, sourceType, m)) return;
            String source = catalog.get(sourceType).map(CheckEntry::source).orElse(CheckSource.OTHER);
            if (q.source() != null && !q.source().equals(source)) return;
            String path = null;
            if (q.hasObjectFilter()) {
                String presentation = presentationOf(m);
                List<MarkerQuery.Owner> owners;
                if (MarkerQuery.presentationRecognized(presentation)) {
                    owners = q.ownersMatching(presentation);
                } else {
                    // Представление недоступно или не разобрано: владелец из разрешённого пути файла.
                    path = resolvePath(m);
                    if (MarkerQuery.ownerKeyOfPath(path).isEmpty()) {
                        unattributed[0]++;
                        return;
                    }
                    owners = q.ownersMatchingPath(path);
                }
                if (owners.isEmpty()) return;
                ownersHit.addAll(owners);
            }
            // Дорогой шаг: резолв файла через BM - только для прошедших дешёвые фильтры.
            if (path == null) path = resolvePath(m);
            if (q.pathPrefix() != null) {
                if (path.isEmpty()) { withoutPath[0]++; return; }
                if (!q.matchesPath(path)) return;
                pathMatched[0]++;
            }
            hits.add(toDto(m, project, project.getName(), path, rawSeverity, severity, sourceType, source));
        });

        List<String> notFound = new ArrayList<>();
        List<String> unsupported = new ArrayList<>();
        for (MarkerQuery.Owner o : q.objects()) {
            if (o.kind() == null) { unsupported.add(o.requested()); continue; }
            if (ownersHit.contains(o) || projectHasObject(project, o)) continue;
            notFound.add(o.requested());
        }

        List<String> warnings = new ArrayList<>();
        if (q.pathPrefix() != null && pathMatched[0] == 0) {
            warnings.add("path '" + q.pathPrefix() + "' matched no marker (among markers passing the other "
                    + "filters)" + (withoutPath[0] > 0
                    ? "; " + withoutPath[0] + " marker(s) without a resolvable file path were excluded by the "
                      + "path filter - repeat without path or use objects" : "")
                    + "; an empty result does not mean the path is clean or that it exists");
        }
        if (!unsupported.isEmpty()) {
            warnings.add("kind not supported (unknown kind word or no 'Kind.Name' form): "
                    + String.join(", ", unsupported) + "; markers for them were not searched");
        }
        if (!notFound.isEmpty()) {
            warnings.add("objects not found in project: " + String.join(", ", notFound)
                    + "; an empty result for them does not mean they are clean");
        }
        if (unattributed[0] > 0) {
            warnings.add(unattributed[0] + " marker(s) could not be attributed to an object (presentation "
                    + "unavailable and no resolvable src/<Folder>/<Name> file) and were not evaluated by "
                    + "objects; an empty result does not mean the objects are clean");
        }
        return new Result(hits, withoutPath[0], pathMatched[0], notFound, warnings, unsupported, unattributed[0]);
    }

    /**
     * Запрошенные идентификаторы проверок + их полные {@code CheckUid.toString()}, найденные через
     * {@code ICheckRepository.getUidForShortUid}: клиент пишет короткий код ({@code undefined-variable}),
     * а {@code Marker.getSourceType()} хранит имя источника или полный идентификатор.
     */
    private Set<String> expandCheckIds(IProject project, Set<String> requested) {
        if (requested.isEmpty()) return Set.of();
        Set<String> out = new HashSet<>(requested);
        if (checkRepository == null) return out;
        try {
            ICheckRepository repo = checkRepository.get();
            if (repo == null) return out;
            for (String id : requested) {
                CheckUid uid = repo.getUidForShortUid(id, project);
                if (uid != null) out.add(uid.toString());
            }
        } catch (RuntimeException | LinkageError e) {
            // Старая ветка EDT или репозиторий не готов: остаётся сравнение как есть.
        }
        return out;
    }

    /** Совпадение по источнику ({@code getSourceType}) или по короткому коду ({@code getCheckId}). */
    private static boolean matchesCheckId(Set<String> wanted, String sourceType, Marker m) {
        if (sourceType != null && wanted.contains(sourceType)) return true;
        String code = extractCode(m);
        return code != null && wanted.contains(code);
    }

    /** Есть ли объект в проекте физически: {@code src/<Folder>/<Name>}. */
    private static boolean projectHasObject(IProject project, MarkerQuery.Owner o) {
        try {
            IFolder f = project.getFolder("src/" + o.kind().folder() + "/" + o.name());
            return f != null && f.exists();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** {@code Marker.getObjectPresentation()}; {@code null}, если API недоступен. */
    private static String presentationOf(Marker m) {
        try {
            return m.getObjectPresentation();
        } catch (LinkageError | RuntimeException e) {
            // Старая ветка EDT (2023.x) метода может не иметь, а маркер на удалённом объекте -
            // бросить NPE: null уходит в запасной путь, а не в тихий отсев.
            return null;
        }
    }

    /**
     * Совместимая форма: читает маркеры с простыми фильтрами. Серьёзность сравнивается без
     * учёта регистра; неизвестное значение здесь - {@link IllegalArgumentException}
     * (человеческий отказ даёт {@link MarkerQuery#of} в инструменте).
     */
    public List<CheckMarker> read(IProject project,
                                  String path,
                                  String severity,
                                  Set<String> checkIds,
                                  String source) {
        MarkerQuery q;
        try {
            q = MarkerQuery.of(path, severity, checkIds, source, null);
        } catch (ru.fedukhin.edt.mcp.core.api.ToolException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        return query(project, q).markers();
    }

    /**
     * Реальный project-relative путь файла маркера.
     *
     * <p>EDT-маркер — не Eclipse {@code IMarker}, у него нет {@code getResource()}: он привязан
     * к объекту модели, а не к ресурсу. Путь получается в два шага —
     * {@link Marker#provideObject(java.util.function.Function)} резолвит EObject проверяемого
     * объекта, {@link IResourceLookup#getPlatformResource(org.eclipse.emf.ecore.EObject)} —
     * его {@link IFile}. Маркеры уровня конфигурации и маркеры на удалённых объектах в файл
     * не резолвятся — для них путь пуст.
     */
    private String resolvePath(Marker m) {
        if (resourceLookup == null) return "";
        try {
            IFile file = m.provideObject(
                    eObject -> eObject == null ? null : resourceLookup.getPlatformResource(eObject));
            if (file == null) return "";
            IPath rel = file.getProjectRelativePath();
            return rel == null ? "" : rel.toString();
        } catch (RuntimeException e) {
            // Резолв идёт через BM: объект мог исчезнуть между чтением маркера и резолвом.
            // Путь — вспомогательное поле, ронять из-за него весь check_list_markers нельзя.
            return "";
        }
    }

    private CheckMarker toDto(Marker m, IProject project, String projectName, String path, String rawSeverity,
                              String severity, String sourceType, String source) {
        int line = extractLine(m);
        String message = m.getMessage() == null ? "" : m.getMessage();

        return new CheckMarker(
                m.getMarkerId(),
                projectName,
                path,
                line,
                severity,
                sourceType,
                source,
                message,
                null /* issueType - Stage 4+ */,
                rawSeverity,
                extractCode(m),
                extractSyntaxError(m),
                extractCreatedAt(m),
                isStale(m, project, path));
    }

    /**
     * Маркер устарел, если создан раньше, чем изменён файл ({@code IFile.getLocalTimeStamp()}):
     * проверка успела бы отработать на прежнем тексте. Неизвестное время или файл - не устарел.
     */
    private static boolean isStale(Marker m, IProject project, String path) {
        if (project == null || path == null || path.isEmpty()) return false;
        try {
            long created = m.getCreatedAt();
            if (created <= 0) return false;
            IFile file = project.getFile(path);
            if (file == null) return false;
            long local = file.getLocalTimeStamp();
            return local != IResource.NULL_STAMP && created < local;
        } catch (LinkageError | RuntimeException e) {
            return false;
        }
    }

    /** {@code Marker.getCheckId()} — короткий код проверки; {@code null}, если API недоступен. */
    private static String extractCode(Marker m) {
        try {
            String code = m.getCheckId();
            return code == null || code.isBlank() ? null : code;
        } catch (LinkageError e) {
            // Старая ветка EDT (2023.x): метода нет.
            return null;
        }
    }

    /** Признак {@code syntaxError=true} в {@link Marker#getExtraInfo()} (значение приходит строкой). */
    private static boolean extractSyntaxError(Marker m) {
        try {
            IExtraInfoMap extra = m.getExtraInfo();
            if (extra == null) return false;
            String raw = extra.get("syntaxError");
            return raw != null && Boolean.parseBoolean(raw.trim());
        } catch (LinkageError e) {
            return false;
        }
    }

    /** {@code Marker.getCreatedAt()} в ISO-8601 UTC; {@code null}, если неизвестно или API недоступен. */
    private static String extractCreatedAt(Marker m) {
        try {
            long ts = m.getCreatedAt();
            return ts <= 0 ? null : Instant.ofEpochMilli(ts).toString();
        } catch (LinkageError e) {
            return null;
        }
    }

    /**
     * Достаёт номер строки из {@link Marker#getExtraInfo()} по ключу
     * {@link StandardExtraInfo#TEXT_LINE} ({@code "line"}).
     * {@link IExtraInfoMap} наследует {@code Map<String,String>}, поэтому значение приходит
     * строкой; нечисловое или отсутствующее значение даёт 0.
     */
    private static int extractLine(Marker m) {
        IExtraInfoMap extra = m.getExtraInfo();
        if (extra == null) return 0;
        String raw = extra.get(StandardExtraInfo.TEXT_LINE.getKey());
        if (raw == null || raw.isBlank()) return 0;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /**
     * Готовые маркеры лежат в буфере индекса, пока дежурный {@code Committer} не сбросит его: пауза 0,5–1 с после конца
     * вычислений, и в это время чтение отдавало прежние маркеры при полной готовности модели (живой зонд 1.28.0).
     * Сбой сброса читать не мешает: маркеры будут с прошлого сброса.
     */
    private void commitPending(IProject project) {
        try {
            markerManager.commit(Collections.singleton(project));
        } catch (RuntimeException | LinkageError e) {
            // см. выше
        }
    }
}
