package ru.fedukhin.edt.mcp.tools.quality.internal;

import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckDescription;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckSettings;
import com.e1c.g5.v8.dt.check.settings.INamedElement;
import com.e1c.g5.v8.dt.check.settings.IssueSeverity;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Читает эффективные настройки проекта и сохраняет их штатным сервисом EDT. */
public final class ProjectCheckProfiles {
    private ProjectCheckProfiles() { }

    public static String profileName(IProject project,String name) throws ToolException {
        if (name == null || name.isBlank() || name.contains("..") || name.contains("/") || name.contains("\\")
                || !project.getWorkspace().validateName(name + ".cset",IResource.FILE).isOK()) {
            throw new ToolException("Некорректное имя профиля проверок");
        }
        return name;
    }

    public static Map<String,Object> perform(ICheckRepository repo,IProject project,Map<String,Object> args)
            throws ToolException {
        String profile = active(repo,project);
        if (args.containsKey("profile")) {
            String expected = profileName(project,QualityArgs.stringArg(args,"profile"));
            if (!profile.equals(expected)) throw new ToolException("Активный профиль проекта: " + profile);
        }
        String action = args.containsKey("action") ? QualityArgs.stringArg(args,"action") : "list";
        String id = args.containsKey("checkId") ? QualityArgs.stringArg(args,"checkId") : null;
        var descriptions = repo.getChecksWithDescriptions();
        var queue = new ArrayDeque<INamedElement>(repo.getRootElements(project));
        var visited = new HashSet<CheckUid>();
        var checks = new ArrayList<ICheckDescription>();
        while (!queue.isEmpty()) {
            var item = queue.removeFirst();
            CheckUid uid = item.getId();
            if (!visited.add(uid)) continue;
            ICheckDescription desc = descriptions.get(uid);
            if (desc == null) queue.addAll(repo.getChildren(item,project));
            else if (id == null || id.equals(uid.getCheckId()) || id.equals(key(uid))) checks.add(desc);
        }
        if ("list".equals(action)) {
            checks.sort(Comparator.comparing(d -> key(d.getId())));
            int offset = QualityArgs.intArg(args,"offset",0,0,Integer.MAX_VALUE);
            int limit = QualityArgs.intArg(args,"limit",100,1,500);
            int first = Math.min(offset,checks.size());
            var rows = new ArrayList<Map<String,Object>>();
            for (var desc : checks.subList(first, first + Math.min(limit,checks.size()-first)))
                rows.add(state(repo.getSettings(desc.getId(),project),desc));
            return Map.of("profile",profile,"checks",rows,"total",checks.size(),"offset",offset,
                    "truncated",first + rows.size() < checks.size());
        }
        if (!"setEnabled".equals(action) && !"setSeverity".equals(action)) throw new ToolException("Неизвестное действие");
        if (id == null || checks.size() != 1)
            throw new ToolException("Требуется одна проверка этого проекта. Уточните checkId через project_checks list.");
        var desc = checks.get(0);
        var copy = repo.getSettings(desc.getId(),project);
        var before = state(copy,desc);
        boolean changed;
        if ("setEnabled".equals(action)) {
            if (!(args.get("enabled") instanceof Boolean enabled)) throw new ToolException("Требуется enabled типа boolean");
            if (!enabled && desc.isCriticalDataIntegrityCheck() && copy.isEnabled() && !Boolean.TRUE.equals(args.get("confirmCritical")))
                throw new ToolException("Отключение проверки целостности данных требует confirmCritical=true");
            changed = enabled != copy.isEnabled();
            if (changed) copy.setEnabled(enabled);
        } else {
            IssueSeverity severity;
            try { severity = IssueSeverity.valueOf(QualityArgs.stringArg(args,"severity").toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException e) { throw new ToolException("Неизвестная важность проверки"); }
            changed = severity != copy.getSeverity();
            if (changed) copy.setSeverity(severity);
        }
        var requested = state(copy,desc);
        if (!profile.equals(active(repo,project))) throw new ToolException("Активный профиль изменился до сохранения");
        if (changed) repo.applyChanges(List.of(copy),project);
        var after = state(repo.getSettings(desc.getId(),project),desc);
        if (!profile.equals(active(repo,project)) || !requested.equals(after))
            throw new ToolException("EDT не подтвердила сохранение настройки в профиле " + profile);
        var result = new LinkedHashMap<String,Object>();
        result.put("profile",profile);
        result.put("before",before);
        result.put("after",after);
        result.put("changed",changed);
        if (desc.isCriticalDataIntegrityCheck() && Boolean.FALSE.equals(after.get("enabled")))
            result.put("warning","В профиле отключена проверка целостности данных при загрузке.");
        return result;
    }

    private static String active(ICheckRepository repo,IProject project) throws ToolException {
        String name;
        try {
            name = repo.getActiveSettingsProfile(project);
        } catch (NullPointerException e) {
            // EDT обращается к ProjectCheckSettings до окончания загрузки проекта.
            throw new ToolException("Профиль проверок ещё недоступен. Дождитесь wait_project_ready и повторите вызов.", e);
        }
        return profileName(project,name == null || name.isBlank() ? "Default" : name);
    }
    private static String key(CheckUid id) { return id.getContributorId() + "|" + id.getCheckId(); }
    private static Map<String,Object> state(ICheckSettings settings,ICheckDescription desc) {
        return Map.of("uid",key(desc.getId()),"checkId",desc.getId().getCheckId(),"enabled",settings.isEnabled(),
                "severity",settings.getSeverity().name(),"criticalDataIntegrity",desc.isCriticalDataIntegrityCheck());
    }
}
