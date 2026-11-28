package ru.fedukhin.edt.mcp.tools.quality.internal;

import ru.fedukhin.edt.mcp.core.api.ToolException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Разобранные фильтры {@code check_list_markers}. Всё, что клиент мог написать неверно
 * (серьёзность, вид объекта в FQN), проверяется здесь и даёт отказ, а не пустой ответ.
 *
 * <ul>
 *   <li>{@code severities} — множество из {@code error|warning|info}; регистр не важен,
 *       список через запятую; пустое — фильтра нет;</li>
 *   <li>{@code pathPrefix} — project-relative путь; совпадение по границе сегмента
 *       ({@code src/Catalogs/Item} не цепляет {@code src/Catalogs/ItemGroup});</li>
 *   <li>{@code objects} — FQN объектов; маркер принадлежит владельцу (объекту верхнего
 *       уровня), поэтому FQN реквизита или формы отдаёт маркеры владельца.
 *       Вид и имя сравниваются посегментно, вид — на русском, английском или как папка.</li>
 * </ul>
 */
public final class MarkerQuery {

    /** Допустимые значения серьёзности (порядок — для сообщения об отказе). */
    public static final List<String> SEVERITIES = List.of("error", "warning", "info");

    /** Запрошенный объект: {@code kind == null} — вид не распознан, объект заведомо не найден. */
    public record Owner(String requested, MdTypeNames.Kind kind, String name) {
        /** Ключ владельца для сравнения; {@code null} для нераспознанного. */
        String key() {
            return kind == null ? null : kind.english().toLowerCase(Locale.ROOT) + "." + name.toLowerCase(Locale.ROOT);
        }
    }

    private final String pathPrefix;
    private final Set<String> severities;
    private final Set<String> checkIds;
    private final String source;
    private final List<Owner> objects;
    private final java.util.Map<String,List<Owner>> ownersByKey = new java.util.HashMap<>();

    private MarkerQuery(String pathPrefix, Set<String> severities, Set<String> checkIds,
                        String source, List<Owner> objects) {
        this.pathPrefix = pathPrefix;
        this.severities = severities;
        this.checkIds   = checkIds;
        this.source     = source;
        this.objects    = objects;
        for (Owner owner : objects) {
            String key = owner.key();
            if (key != null) ownersByKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(owner);
        }
    }

    /** Без фильтров. */
    public static MarkerQuery all() {
        return new MarkerQuery(null, Set.of(), Set.of(), null, List.of());
    }

    /**
     * @param path     project-relative путь или {@code null}
     * @param severity {@code error|warning|info}, регистр любой, список через запятую; {@code null}/пусто — без фильтра
     * @param checkIds полные идентификаторы проверок или {@code null}
     * @param source   метка источника или {@code null}
     * @param objects  FQN объектов ({@code Catalog.Товары}, {@code Справочник.Товары.Реквизит.Цена}) или {@code null}
     * @throws ToolException неизвестная серьёзность
     */
    public static MarkerQuery of(String path, String severity, Set<String> checkIds, String source,
                                 List<String> objects) throws ToolException {
        List<Owner> owners = new ArrayList<>();
        if (objects != null) for (String fqn : objects) owners.add(parseOwner(fqn));
        return new MarkerQuery(normalizePath(path), parseSeverities(severity),
                checkIds == null ? Set.of() : checkIds, source, owners);
    }

    static Set<String> parseSeverities(String raw) throws ToolException {
        if (raw == null || raw.isBlank()) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split("[,;\\s]+")) {
            String v = part.trim().toLowerCase(Locale.ROOT);
            if (v.isEmpty()) continue;
            if (!SEVERITIES.contains(v)) {
                throw new ToolException("unknown severity '" + part.trim() + "'; allowed (case-insensitive, "
                        + "comma-separated list): " + String.join(", ", SEVERITIES));
            }
            out.add(v);
        }
        return out;
    }

    private static Owner parseOwner(String fqn) {
        String[] seg = fqn == null ? new String[0] : fqn.trim().split("\\.");
        if (seg.length < 2 || seg[1].isBlank()) return new Owner(fqn, null, null);
        return new Owner(fqn, MdTypeNames.find(seg[0]).orElse(null), seg[1].trim());
    }

    /** Разделители «/», без ведущего и хвостового слэша; пусто — фильтра нет. */
    private static String normalizePath(String path) {
        if (path == null) return null;
        String p = path.replace('\\', '/').trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? null : p;
    }

    public String pathPrefix()        { return pathPrefix; }
    public Set<String> severities()   { return Collections.unmodifiableSet(severities); }
    public Set<String> checkIds()     { return checkIds; }
    public String source()            { return source; }
    public List<Owner> objects()      { return Collections.unmodifiableList(objects); }

    public boolean hasObjectFilter()  { return !objects.isEmpty(); }

    public boolean matchesSeverity(String severity) {
        return severities.isEmpty() || severities.contains(severity);
    }

    /** Путь маркера под префиксом по границе сегмента (регистр не важен). */
    public boolean matchesPath(String markerPath) {
        if (pathPrefix == null) return true;
        if (markerPath == null || markerPath.isEmpty()) return false;
        String p = markerPath.replace('\\', '/');
        int n = pathPrefix.length();
        if (p.length() < n || !p.regionMatches(true, 0, pathPrefix, 0, n)) return false;
        return p.length() == n || p.charAt(n) == '/';
    }

    /**
     * Ключ владельца из представления объекта маркера ({@code Справочник.Товары.Форма.X.Модуль}):
     * первые два сегмента. Пусто, если вид не распознан.
     */
    static Optional<String> ownerKeyOfPresentation(String presentation) {
        if (presentation == null) return Optional.empty();
        String[] seg = presentation.trim().split("\\.");
        if (seg.length < 2 || seg[1].isBlank()) return Optional.empty();
        return MdTypeNames.find(seg[0]).map(k ->
                k.english().toLowerCase(Locale.ROOT) + "." + seg[1].trim().toLowerCase(Locale.ROOT));
    }

    /** Запрошенные владельцы, которым соответствует представление объекта маркера. */
    public List<Owner> ownersMatching(String presentation) {
        return ownersForKey(ownerKeyOfPresentation(presentation));
    }

    /**
     * Запасной путь: владелец из project-relative пути {@code src/<Folder>/<Name>/...}.
     * Пусто, если путь не такой формы или папка не из {@link MdTypeNames}.
     */
    static Optional<String> ownerKeyOfPath(String path) {
        if (path == null) return Optional.empty();
        String[] seg = path.replace('\\', '/').split("/");
        if (seg.length < 3 || !seg[0].equalsIgnoreCase("src") || seg[2].isBlank()) return Optional.empty();
        return MdTypeNames.find(seg[1]).map(k ->
                k.english().toLowerCase(Locale.ROOT) + "." + seg[2].trim().toLowerCase(Locale.ROOT));
    }

    public List<Owner> ownersForKey(Optional<String> key) {
        if (key.isEmpty()) return List.of();
        return List.copyOf(ownersByKey.getOrDefault(key.get(), List.of()));
    }

    /** Владельцы по запасному пути: из разрешённого пути файла маркера. */
    public List<Owner> ownersMatchingPath(String path) {
        return ownersForKey(ownerKeyOfPath(path));
    }

    /** Распознаётся ли представление как «Вид.Имя». */
    public static boolean presentationRecognized(String presentation) {
        return ownerKeyOfPresentation(presentation).isPresent();
    }
}
