package ru.fedukhin.edt.mcp.tools.infobase.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.core.runtime.IStatus;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;

/**
 * Определяет вид ошибки деплоя по всей цепочке причин, а не по верхнему сообщению.
 *
 * <p>Порядок: сначала код {@code DesignerClientException.getErrorType()} (не зависит от языка
 * платформы), потом текст сообщений любого звена цепочки. Не распознанное не угадывается:
 * {@link DeployErrorKind#UNKNOWN} с корневым текстом платформы как есть. Классы
 * {@code DesignerClientException} и {@code ConfigurationLoadException} читаются рефлексией по имени
 * метода: бандл их не называет, а набор версий EDT разный.
 */
public final class DeployErrorClassifier {

    public enum DeployErrorKind {
        SNAPSHOT_FORMAT, EXTENSION_MISSING, IB_LOCKED, DANGLING_OBJECT, ROOT_UUID_MISMATCH,
        UNKNOWN_METADATA_OBJECT, OBJECT_FILE_MISSING, XDTO_FORM, MERGE_IN_PROGRESS, FLOW_RACE,
        ALREADY_CONNECTED, CONNECTION_FAILED, UNKNOWN
    }

    /** Итог разбора: вид, корневая причина (уже без секретов) и подсказка. */
    public record Classified(DeployErrorKind kind, String rootCause, String hint) {

        /** {@code deploy failed (<kind>): <rootCause>} и строка {@code Подсказка: <hint>}. */
        public String toMessage() {
            return "deploy failed (" + kind + "): " + rootCause + "\nПодсказка: " + hint;
        }
    }

    /** Правило: вид, признак в тексте и подсказка по тексту звена, в котором признак найден. */
    private record Rule(DeployErrorKind kind, Pattern pattern, Function<String, String> hint) { }

    private static final Pattern UUID_RX = Pattern.compile(
        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORMAT_VERSION_RX = rx("(?:версия формата|format version)\\s*:?\\s*(\\d+(?:\\.\\d+)*)");
    private static final Pattern XDTO_PROPERTY_RX = rx("(?:Свойство|Property)\\s*:\\s*'([^']+)'");

    private static final String MODE_FULL = "полная загрузка расширения (reloadInfobase; в deploy_project "
        + "это mode=full, когда параметр доступен), лечение живой проверкой не подтверждено";

    private static final String HINT_CANCELLED = "Исход неизвестен: операция прервана (Command execution "
        + "cancelled), платформа могла успеть применить часть изменений. Не повторяйте вслепую: сверьте "
        + "состояние (get_infobase_sync_state, check_list_markers) и только потом деплойте снова.";

    private static final String HINT_EXTENSION_MISSING = "Расширения с таким именем нет в информационной "
        + "базе: оно удалено или не создано. Проверьте имя расширения в проекте и список расширений базы; "
        + "при необходимости создайте расширение в базе заново и повторите деплой.";
    private static final String HINT_IB_LOCKED = "База занята. Частая причина после неудачного деплоя: "
        + "оставшийся процесс 1cv8 с ключом /AgentMode держит файловую базу. Найдите его по командной строке "
        + "(/AgentMode и путь этой базы) и завершите именно его, окно пользователя не трогайте; затем "
        + "повторите деплой. Если агента нет, базу держит другой сеанс или монопольная блокировка.";
    private static final String HINT_ALREADY_CONNECTED = "База уже подключена к проекту. Это не сбой по "
        + "существу: повторите деплой, подключение пропустится.";
    private static final String HINT_DANGLING = "В модели BM остался объект без файла (зомби-объект после "
        + "удаления при закрытом проекте). Верните файл объекта или удалите объект из проекта штатно, затем "
        + "повторите деплой.";

    private static final List<Rule> RULES = List.of(
        new Rule(DeployErrorKind.SNAPSHOT_FORMAT,
            rx("Неизвестная версия формата|unknown\\s+format\\s+version"),
            text -> {
                Matcher v = FORMAT_VERSION_RX.matcher(text);
                return "Снимок синхронизации записан более новой платформой"
                    + (v.find() ? " (формат " + v.group(1) + ")" : "")
                    + ", чем понимает установленный агент (типично: переход на 8.3.27 после 8.5). Проверьте "
                    + "get_infobase_sync_state; правка поля version снимка (бэкап, сохранить BOM) при открытой "
                    + "IDE подтверждена заметками, автоматического ремонта пока нет.";
            }),
        new Rule(DeployErrorKind.EXTENSION_MISSING,
            rx("расширение конфигурации с указанным именем не найдено"),
            text -> HINT_EXTENSION_MISSING),
        new Rule(DeployErrorKind.IB_LOCKED,
            rx("Ошибка блокировки (?:ИБ|информационной базы)"),
            text -> HINT_IB_LOCKED),
        new Rule(DeployErrorKind.ROOT_UUID_MISMATCH,
            rx("идентификатор[^\\n]*отличается"),
            text -> {
                List<String> ids = new ArrayList<>();
                Matcher u = UUID_RX.matcher(text);
                while (u.find()) {
                    ids.add(u.group());
                }
                return "Идентификатор корня расширения в базе не совпадает с проектом"
                    + (ids.size() >= 2 ? " (" + ids.get(0) + " и " + ids.get(1) + ")" : "")
                    + " (типично: вендорский .cfe со сменённым корнем). Частичная загрузка такое не "
                    + "принимает; попробуйте " + MODE_FULL + ".";
            }),
        new Rule(DeployErrorKind.XDTO_FORM,
            rx("Несоответствие свойства и элемента данных XDTO|Property and data element mismatch"),
            text -> {
                Matcher p = XDTO_PROPERTY_RX.matcher(text);
                String prop = p.find() ? p.group(1) : null;
                return "Загрузка формы отвергнута: свойство" + (prop == null ? "" : " '" + prop + "'")
                    + " формы не соответствует схеме XDTO платформы. Типичная причина: ссылка формы на "
                    + "картинку или объект, не заимствованные в расширение (borrow_form_pictures), либо "
                    + "значение, которого нет в схеме этой версии платформы. Полный список замечаний даёт "
                    + "ConfigurationLoadException.getIssues().";
            }),
        new Rule(DeployErrorKind.UNKNOWN_METADATA_OBJECT,
            rx("Неизвестный объект метаданных"),
            text -> "Платформа не знает объект метаданных, на который ссылается загружаемая часть: объект "
                + "отсутствует в базе или не заимствован в расширение. Проверьте заимствование "
                + "(borrow_md_object) и порядок загрузки; при необходимости " + MODE_FULL + "."),
        new Rule(DeployErrorKind.MERGE_IN_PROGRESS,
            rx("в процессе объединения|merge (?:is )?in progress|being merged"),
            text -> "Над базой идёт объединение конфигураций. Дождитесь его завершения (или завершите "
                + "вручную в конфигураторе) и повторите деплой. Задания MCP показывает list_jobs, модальные окна EDT — answer_edt_dialog."),
        new Rule(DeployErrorKind.FLOW_RACE,
            rx("ib-sync[\\\\/]+flows"),
            text -> "Каталог потока синхронизации (ib-sync/flows) исчез во время операции: гонка с "
                + "параллельной синхронизацией EDT. Дождитесь окончания фоновых заданий (list_jobs) и "
                + "повторите деплой."),
        new Rule(DeployErrorKind.ALREADY_CONNECTED,
            rx("is already connected"),
            text -> HINT_ALREADY_CONNECTED),
        new Rule(DeployErrorKind.DANGLING_OBJECT,
            rx("null\\.xml"),
            text -> HINT_DANGLING),
        new Rule(DeployErrorKind.OBJECT_FILE_MISSING,
            rx("Файл объекта не существует"),
            text -> "Платформа не нашла файл объекта при частичной загрузке (типично после смены корня "
                + "расширения). Попробуйте " + MODE_FULL + "."));

    private DeployErrorClassifier() { }

    /** Разбирает статус и/или исключение; любой из аргументов может быть {@code null}. */
    public static Classified classify(IStatus status, Throwable thrown) {
        List<String> messages = new ArrayList<>(EdtErrorChain.allMessages(status, thrown));
        List<Throwable> causes = EdtErrorChain.allCauses(status, thrown);
        String errorType = null;
        for (Throwable c : causes) {
            if (errorType == null) {
                errorType = errorTypeOf(c);
            }
            for (String issue : issueMessages(c)) {
                if (!messages.contains(issue)) {
                    messages.add(issue);
                }
            }
        }
        String joined = String.join("\n", messages);

        // 1. Код типа ошибки платформы: не зависит от языка текста.
        if (errorType != null) {
            switch (errorType) {
                case "ExtensionNotFound":
                    return build(DeployErrorKind.EXTENSION_MISSING, messages, null, status, thrown,
                        HINT_EXTENSION_MISSING);
                case "InfoBaseExclusiveLockRequired":
                    return build(DeployErrorKind.IB_LOCKED, messages, null, status, thrown, HINT_IB_LOCKED);
                case "DesignerAlreadyConnectedToInfoBase":
                    return build(DeployErrorKind.ALREADY_CONNECTED, messages, null, status, thrown,
                        HINT_ALREADY_CONNECTED);
                default:
                    break;
            }
        }
        // 2. Текст любого звена цепочки: корневая причина берётся из звена, где найден признак.
        for (Rule rule : RULES) {
            if (!rule.pattern.matcher(joined).find()) {
                continue;
            }
            String carrier = null;
            for (String msg : messages) {
                if (rule.pattern.matcher(msg).find()) {
                    carrier = msg;
                    break;
                }
            }
            return build(rule.kind, messages, carrier, status, thrown, rule.hint.apply(carrier == null ? joined : carrier));
        }
        // 3. Исключение без сообщения: UnsupportedOperationException BM на зомби-объекте.
        for (Throwable c : causes) {
            if (c instanceof UnsupportedOperationException
                && (c.getMessage() == null || c.getMessage().isBlank())) {
                return new Classified(DeployErrorKind.DANGLING_OBJECT,
                    EdtErrorChain.maskSecrets(c.getClass().getSimpleName() + " без сообщения"
                        + (messages.isEmpty() ? "" : "; " + messages.get(messages.size() - 1))),
                    HINT_DANGLING);
            }
        }
        // 4. Не распознано: ничего не угадываем, отдаём текст платформы.
        if ("edt-especific-cancelled".equals(errorType) || containsIgnoreCase(joined, "Command execution cancelled")) {
            return build(DeployErrorKind.UNKNOWN, messages, null, status, thrown, HINT_CANCELLED);
        }
        if (containsIgnoreCase(joined, "InternalInfo")) {
            return build(DeployErrorKind.UNKNOWN, messages, null, status, thrown,
                "Платформа вернула служебную запись InternalInfo без распознаваемой причины. Её текст "
                    + "приведён как есть; подробности в .metadata/.log EDT и журнале агента 1cv8.");
        }
        if (containsIgnoreCase(joined, "Ошибка открытия соединения")) {
            return build(DeployErrorKind.CONNECTION_FAILED, messages, null, status, thrown,
                "Проверьте регистрацию нужной версии платформы в настройках EDT и параметры доступа к базе. "
                + "Подробности соединения покажет get_agent_log, состояние блокировки — get_infobase_lock.");
        }
        String hint = errorType == null
            ? "Вид ошибки не распознан; приведён корневой текст платформы без домыслов. Подробности: "
                + ".metadata/.log EDT."
            : "Вид ошибки не распознан; код платформы: " + errorType + ". Приведён корневой текст "
                + "платформы без домыслов; подробности: .metadata/.log EDT.";
        return build(DeployErrorKind.UNKNOWN, messages, null, status, thrown, hint);
    }

    private static Classified build(DeployErrorKind kind, List<String> messages, String carrier,
                                    IStatus status, Throwable thrown, String hint) {
        String root = carrier != null ? carrier : EdtErrorChain.rootMessage(status, thrown);
        if (root.isBlank() && !messages.isEmpty()) {
            root = messages.get(messages.size() - 1);
        }
        if (root.isBlank()) {
            root = thrown == null ? "платформа не сообщила причину" : thrown.getClass().getName() + " без сообщения";
        }
        return new Classified(kind, EdtErrorChain.maskSecrets(root), EdtErrorChain.maskSecrets(hint));
    }

    private static String errorTypeOf(Throwable t) {
        EdtErrorChain.Reflected r = EdtErrorChain.invokeNoArg(t, "getErrorType");
        if (!r.present()) {
            return null;
        }
        Object v = r.value();
        if (v instanceof Optional<?> o) {
            v = o.orElse(null);
        }
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    private static List<String> issueMessages(Throwable t) {
        List<String> out = new ArrayList<>();
        EdtErrorChain.Reflected r = EdtErrorChain.invokeNoArg(t, "getIssues");
        if (r.present() && r.value() instanceof Iterable<?> items) {
            for (Object item : items) {
                EdtErrorChain.Reflected m = EdtErrorChain.invokeNoArg(item, "getMessage");
                if (m.present() && !m.value().toString().isBlank()) {
                    out.add(m.value().toString());
                }
            }
        }
        return out;
    }

    private static boolean containsIgnoreCase(String text, String part) {
        return text.toLowerCase(Locale.ROOT).contains(part.toLowerCase(Locale.ROOT));
    }

    private static Pattern rx(String pattern) {
        return Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
            | Pattern.UNICODE_CHARACTER_CLASS | Pattern.DOTALL);
    }
}
