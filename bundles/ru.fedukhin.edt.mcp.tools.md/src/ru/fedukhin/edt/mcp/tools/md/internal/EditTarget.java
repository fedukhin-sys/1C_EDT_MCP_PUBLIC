package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * Объект модели, которого касается запись: верхний объект BM и, для формы, макета и команды,
 * вложенный элемент владельца. Форма inline в {@code .mdo} родителя и верхним объектом не является
 * ({@code getTopObjectByFqn("Catalog.X.Form.Y")} даёт {@code null}), поэтому она ищется в коллекции
 * владельца; поиск через EMF-признак не зависит от класса метаданных.
 *
 * <p>Сопоставление по пути: допущение, проверяется живым зондом T77. Папка, которой нет в реестре,
 * даёт вид снятием окончания {@code s}: ошибка здесь приведёт к «объект не найден» и разрешению с
 * предупреждением, а не к ложному запрету.
 *
 * @param topFqn FQN верхнего объекта
 * @param nestedFeature EMF-признак коллекции владельца или {@code null}
 * @param nestedName имя вложенного элемента или {@code null}
 * @param displayName имя для текста отказа
 */
public record EditTarget(String topFqn, String nestedFeature, String nestedName, String displayName) {

    private static final Map<String, String> NESTED = Map.of(
        "Forms", "forms", "Templates", "templates", "Commands", "commands");
    private static final Map<String, String> NESTED_KIND = Map.of(
        "Forms", "Form", "Templates", "Template", "Commands", "Command");
    private static final Map<String, String> IRREGULAR_FOLDERS = Map.of("FilterCriteria", "FilterCriterion");
    private static final String SUBSYSTEMS = "Subsystems";

    /** Цель по FQN: верхний объект, как его адресуют инструменты BM-маршрута. */
    public static EditTarget ofFqn(String fqn) {
        return new EditTarget(fqn, null, null, fqn);
    }

    /** Цель по файлу в проекте; {@code null}, если путь не сопоставляется с объектом. */
    public static EditTarget ofFile(IFile file) {
        IPath path = file.getFullPath();
        if (path == null) {
            return null;
        }
        String[] s = path.segments();
        if (s.length < 4 || !"src".equals(s[1])) {
            return null;
        }
        if ("Configuration".equals(s[2])) {
            return ofFqn("Configuration");
        }
        if (s.length < 5) {
            return null;
        }
        if (SUBSYSTEMS.equals(s[2])) {
            return subsystem(s);
        }
        String top = kindOf(s[2]) + "." + s[3];
        String feature = s.length > 6 ? NESTED.get(s[4]) : null;
        if (feature == null) {
            return ofFqn(top);
        }
        return new EditTarget(top, feature, s[5], top + "." + NESTED_KIND.get(s[4]) + "." + s[5]);
    }

    /** Вложенная подсистема судится по своей записи: {@code Subsystem.A.Subsystem.B}. */
    private static EditTarget subsystem(String[] s) {
        StringBuilder fqn = new StringBuilder();
        for (int i = 2; i + 1 < s.length && SUBSYSTEMS.equals(s[i]); i += 2) {
            if (fqn.length() > 0) {
                fqn.append('.');
            }
            fqn.append("Subsystem.").append(s[i + 1]);
        }
        return ofFqn(fqn.toString());
    }

    private static String kindOf(String folder) {
        String known = MdObjectRegistry.kindByFolder(folder);
        if (known != null) {
            return known;
        }
        String irregular = IRREGULAR_FOLDERS.get(folder);
        if (irregular != null) {
            return irregular;
        }
        return folder.endsWith("s") ? folder.substring(0, folder.length() - 1) : folder;
    }

    /**
     * Что судить: вложенный элемент, если он есть у владельца, иначе сам владелец. Новая форма или
     * макет ещё не в коллекции, запрет на неё решает поддержка владельца.
     */
    public EObject pick(EObject top) {
        if (top == null || nestedFeature == null || top.eClass() == null) {
            return top;
        }
        EStructuralFeature feature = top.eClass().getEStructuralFeature(nestedFeature);
        if (feature == null || !(top.eGet(feature) instanceof List<?> list)) {
            return top;
        }
        for (Object item : list) {
            if (item instanceof EObject element && nestedName.equals(nameOf(element))) {
                return element;
            }
        }
        return top;
    }

    private static Object nameOf(EObject element) {
        EStructuralFeature name = element.eClass().getEStructuralFeature("name");
        return name == null ? null : element.eGet(name);
    }
}
