package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import org.eclipse.core.resources.IProject;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/**
 * Защита от деплоя и прогона тестов не в ту информационную базу.
 *
 * <p><b>Зачем.</b> Список баз в 1С — один на пользователя
 * ({@code %APPDATA%\1C\1CEStart\ibases.v8i}), поэтому любая сессия видит любую
 * базу машины, а инструменты резолвят цель по имени. При нескольких параллельных
 * сессиях одна опечатка отправляет расширение одного проекта в чужую базу — без
 * единой ошибки, из правильной рабочей области, правильным инструментом.
 *
 * <p>Ассоциация проекта с базой в EDT существует и ставится инструментом
 * {@code associate_infobase}, но операциями до сих пор игнорировалась.
 */
public final class InfobaseGuard {

    private InfobaseGuard() {}

    /**
     * @param associated имена баз, связанных с проектом. Различаются два случая:
     *     {@code Optional.empty()} — спросить не удалось (менеджер ассоциаций
     *     недоступен), тогда молчим; пустой набор внутри — ассоциации нет, тогда
     *     предупреждаем. Смешивать их нельзя: иначе каждый деплой в среде без
     *     менеджера тащил бы предупреждение, которого пользователь не заказывал.
     * @param allowForeign явное разрешение работать с непривязанной базой
     * @return предупреждение для ответа инструмента либо пусто, если всё сошлось
     * @throws ToolException ассоциация есть, база в неё не входит, обход не запрошен
     */
    public static Optional<String> check(String projectName, String requestedInfobase,
                                         Optional<Set<String>> associated, boolean allowForeign)
            throws ToolException {
        if (associated == null || associated.isEmpty()) return Optional.empty();

        Collection<String> names = associated.get();
        if (names.isEmpty()) {
            return Optional.of("проект '" + projectName + "' не связан ни с одной информационной базой — "
                + "принадлежность базы '" + requestedInfobase + "' не проверена. Без связи EDT не держит соединение "
                + "синхронизации и каждый шаг поднимает агент конфигуратора заново (~17 с на шаг); связь пропадает, "
                + "если EDT завершён жёстко. Свяжите проект вызовом associate_infobase");
        }
        if (names.contains(requestedInfobase)) return Optional.empty();

        String linked = String.join(", ", names);
        if (allowForeign) {
            return Optional.of("проект '" + projectName + "' связан с базами [" + linked
                + "], а операция идёт в '" + requestedInfobase
                + "' — выполнено по явному allowForeignInfobase");
        }
        throw new ToolException("проект '" + projectName + "' связан с информационными базами ["
            + linked + "], а запрошена '" + requestedInfobase + "'. Операция отменена. "
            + "Если это намеренно — повторите с allowForeignInfobase: true");
    }

    /**
     * Сверка для операций, пишущих в базу (деплой, прогон тестов): {@link #check} плюс ветка проекта. Ветка проекта
     * не определена: привязку нельзя считать принадлежащей той ветке, на которой проект стоит, поэтому отказ без
     * {@code allowForeignInfobase}; с флагом операция идёт с предупреждением.
     */
    public static Optional<String> checkProject(String projectName, String requestedInfobase,
                                                IInfobaseAssociationManager assoc, IProject project,
                                                boolean allowForeign) throws ToolException {
        return checkProject(projectName, requestedInfobase, assoc, project, allowForeign, BranchContext.platform());
    }

    /** То же с явным источником контекста (тесты). */
    public static Optional<String> checkProject(String projectName, String requestedInfobase,
                                                IInfobaseAssociationManager assoc, IProject project,
                                                boolean allowForeign, BranchContext branch) throws ToolException {
        BranchContext.Current current = project == null ? null : branch.current(project);
        return checkBinding(projectName, requestedInfobase, associatedNames(assoc, project, current), current, allowForeign);
    }

    /** Проект, по связям которого сверена база, и предупреждение для клиента. */
    public record Binding(String owner, Optional<String> warning) {}

    public static Binding checkWrite(IProject project, String infobase, IInfobaseAssociationManager assoc,
                                     IV8ProjectManager projects, boolean allowForeign, BranchContext branch)
            throws ToolException {
        return checkWrite(project, infobase, null, assoc, projects, allowForeign, branch);
    }

    public static Binding checkWrite(IProject project, String requested, InfobaseReference target,
                                     IInfobaseAssociationManager assoc, IV8ProjectManager projects,
                                     boolean allowForeign, BranchContext branch) throws ToolException {
        boolean useUuid = target != null && target.getUuid() != null;
        String infobase = useUuid ? target.getName() + " [" + target.getUuid() + "]" : requested;
        java.util.function.Function<InfobaseReference, String> key = useUuid
            ? ref -> target.getUuid().equals(ref.getUuid()) ? infobase : ref.getName() + " [" + ref.getUuid() + "]"
            : InfobaseReference::getName;
        BranchContext.Current current = branch.current(project);
        Optional<Set<String>> names = associatedKeys(assoc, project, current, key);
        IProject owner = project;
        if (current.problem() == null && names.isPresent() && names.get().isEmpty() && projects != null
                && projects.getProject(project) instanceof IExtensionProject extension) {
            IProject parent = extension.getParentProject();
            if (parent != null) {
                owner = parent;
                current = branch.current(parent);
                names = associatedKeys(assoc, parent, current, key);
            }
        }
        return new Binding(owner.getName(), checkBinding(owner.getName(), infobase, names, current, allowForeign));
    }

    private static Optional<String> checkBinding(String projectName, String requestedInfobase,
            Optional<Set<String>> names, BranchContext.Current current, boolean allowForeign) throws ToolException {
        String branchProblem = current == null ? null : current.problem();
        if (branchProblem != null && !allowForeign) {
            throw new ToolException(branchProblem + ". Принадлежность базы '" + requestedInfobase + "' проекту '"
                + projectName + "' проверить нельзя: связи могут относиться к другой ветке. Операция отменена. "
                + "Если это намеренно, повторите с allowForeignInfobase: true");
        }
        Optional<String> warning = check(projectName, requestedInfobase, names, allowForeign);
        if (branchProblem == null) {
            return warning;
        }
        String extra = branchProblem + ": принадлежность базы проверена по связям без учёта ветки (allowForeignInfobase)";
        return Optional.of(warning.map(w -> w + " | " + extra).orElse(extra));
    }

    /**
     * Имена баз, связанных с проектом.
     *
     * <p>{@code Optional.empty()} означает «спросить не удалось» — менеджер
     * ассоциаций недоступен либо сигнатура разошлась на ветке EDT 2023.x. Это
     * принципиально отличается от «ассоциации нет» (пустой набор внутри
     * {@code Optional}): в первом случае сверка невозможна и молчим, во втором —
     * предупреждаем, что защита не работает. Падать нельзя ни в одном из них:
     * недоступность менеджера не должна блокировать деплой.
     */
    public static Optional<Set<String>> associatedNames(IInfobaseAssociationManager assoc,
                                                        IProject project) {
        return associatedNames(assoc, project, BranchContext.platform());
    }

    /**
     * То же с явным источником контекста связей. Проект на git-ветке со своей привязкой читается в контексте
     * этой ветки (T80): иначе проверка шла бы по привязке не той ветки. Ветки нет: штатное чтение
     * {@code getAssociation(project)}. Ветка не определена: чтение тоже штатное, но отказ или предупреждение об
     * этом выдаёт {@link #checkProject}, который и вызывают операции с базой.
     */
    public static Optional<Set<String>> associatedNames(IInfobaseAssociationManager assoc, IProject project,
                                                        BranchContext branch) {
        if (assoc == null || project == null) return Optional.empty();
        return associatedNames(assoc, project, branch.current(project));
    }

    public static Optional<Set<String>> associatedNames(IInfobaseAssociationManager assoc, IProject project,
                                                          BranchContext.Current current) {
        return associatedKeys(assoc, project, current, InfobaseReference::getName);
    }

    private static Optional<Set<String>> associatedKeys(IInfobaseAssociationManager assoc, IProject project,
            BranchContext.Current current, java.util.function.Function<InfobaseReference, String> key) {
        if (assoc == null || project == null) return Optional.empty();
        try {
            Optional<IInfobaseAssociation> association = current.hasBranch()
                ? assoc.getAssociation(project, current.context())
                : assoc.getAssociation(project);
            Set<String> names = new LinkedHashSet<>();
            if (association.isEmpty()) return Optional.of(names);
            Collection<InfobaseReference> refs = association.get().getInfobases();
            if (refs != null) {
                for (InfobaseReference ref : refs) {
                    if (ref != null) {
                        String value = key.apply(ref);
                        if (value != null) names.add(value);
                    }
                }
            }
            return Optional.of(names);
        } catch (Exception | LinkageError e) {
            return Optional.empty();
        }
    }
}
