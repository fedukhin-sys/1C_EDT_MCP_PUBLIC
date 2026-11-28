package ru.fedukhin.edt.mcp.tools.md.internal;

import java.util.Map;
import java.util.Optional;

/**
 * По пути {@code .bsl} находит {@code .mdo} владельца и имя признака модуля в его блоке {@code extension}
 * (A15). Модули верхнего уровня объекта {@code src/<Папка>/<Имя>/<Модуль>.bsl} и модули корня
 * конфигурации {@code src/Configuration/<Модуль>.bsl}: модули форм и команд лежат глубже и принадлежат вложенным
 * элементам, их признак здесь не ставится.
 *
 * <p>Имена признаков: у общего модуля {@code module}, у остальных {@code objectModule},
 * {@code managerModule}, {@code recordSetModule}, {@code valueManagerModule} (образцы заимствованных
 * объектов EDT; допущение проверяется живым шагом). У корня конфигурации образцами подтверждены
 * {@code managedApplicationModule} и {@code sessionModule}; для внешнего соединения и обычного приложения образца
 * нет, их имена не подтверждены и файл не правится ({@link Mark#known()}).
 *
 * <p>Utility-класс, в Guice не биндится.
 */
public final class ModuleMarks {

    private static final Map<String, String> BY_FILE = Map.of(
        "ObjectModule.bsl", "objectModule",
        "ManagerModule.bsl", "managerModule",
        "RecordSetModule.bsl", "recordSetModule",
        "ValueManagerModule.bsl", "valueManagerModule");

    /** Модули корня конфигурации: {@code src/Configuration/<Файл>.bsl}; значение: имя признака и подтверждён ли он образцом. */
    private static final Map<String, String> CONFIGURATION = Map.of(
        "ManagedApplicationModule.bsl", "managedApplicationModule",
        "SessionModule.bsl", "sessionModule",
        "ExternalConnectionModule.bsl", "externalConnectionModule",
        "OrdinaryApplicationModule.bsl", "ordinaryApplicationModule");

    /** Признаки модулей корня, которые встречаются в заимствованных конфигурациях расширений. */
    private static final java.util.Set<String> CONFIGURATION_KNOWN =
        java.util.Set.of("managedApplicationModule", "sessionModule");

    private ModuleMarks() { }

    /**
     * @param mdoPath путь {@code .mdo} владельца от корня проекта
     * @param element имя признака в блоке {@code extension}
     * @param commonModule это модуль общего модуля: флаги контекста у него отдельные
     * @param known имя признака подтверждено образцом заимствованного объекта; иначе файл не правится
     */
    public record Mark(String mdoPath, String element, boolean commonModule, boolean known) { }

    /** Признак для модуля по пути от корня проекта; пусто, если модуль не верхнего уровня объекта. */
    public static Optional<Mark> forModulePath(String path) {
        String[] s = path.replace('\\', '/').split("/");
        if (s.length == 3 && "src".equals(s[0]) && "Configuration".equals(s[1]) && CONFIGURATION.containsKey(s[2])) {
            String element = CONFIGURATION.get(s[2]);
            return Optional.of(new Mark("src/Configuration/Configuration.mdo", element, false,
                CONFIGURATION_KNOWN.contains(element)));
        }
        if (s.length != 4 || !"src".equals(s[0]) || s[1].isEmpty() || s[2].isEmpty()) {
            return Optional.empty();
        }
        String element = BY_FILE.get(s[3]);
        boolean common = false;
        if (element == null && "Module.bsl".equals(s[3]) && "CommonModules".equals(s[1])) {
            element = "module";
            common = true;
        }
        if (element == null) {
            return Optional.empty();
        }
        return Optional.of(new Mark("src/" + s[1] + "/" + s[2] + "/" + s[2] + ".mdo", element, common, true));
    }
}
