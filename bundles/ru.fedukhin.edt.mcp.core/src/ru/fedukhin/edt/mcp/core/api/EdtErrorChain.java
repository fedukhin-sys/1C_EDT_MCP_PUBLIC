package ru.fedukhin.edt.mcp.core.api;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;

/**
 * Обход цепочки причин ошибки EDT.
 *
 * <p>Платформа вкладывает причину не только через {@link Throwable#getCause()}: {@link IStatus}
 * несёт дочерние статусы и своё исключение, {@link CoreException} (в том числе
 * {@code InfobaseSynchronizationException}) прячет статус в {@code getStatus()}. Берущий только
 * верхнее сообщение код видит «Ошибка получения списка изменений» и теряет настоящую причину.
 * Класс обходит всё это в глубину, в порядке «от обёртки к корню», без повторов и зацикливания.
 */
public final class EdtErrorChain {

    /** Одна запись обхода: текст и глубина вложенности (для выбора корневой причины). */
    private record Node(String message, int depth) { }

    private static final class Walk {
        final List<Throwable> throwables = new ArrayList<>();
        final List<Node> nodes = new ArrayList<>();
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        void add(String message, int depth) {
            if (message == null || message.isBlank()) {
                return;
            }
            for (Node n : nodes) {
                if (n.message.equals(message)) {
                    return;
                }
            }
            nodes.add(new Node(message, depth));
        }

        void throwable(Throwable t, int depth) {
            if (t == null || !seen.add(t)) {
                return;
            }
            throwables.add(t);
            add(t.getMessage(), depth);
            if (t instanceof CoreException ce) {
                status(ce.getStatus(), depth + 1);
            }
            Throwable cause = t.getCause();
            if (cause != t) {
                throwable(cause, depth + 1);
            }
            for (Throwable s : t.getSuppressed()) {
                throwable(s, depth + 1);
            }
        }

        void status(IStatus s, int depth) {
            if (s == null || !seen.add(s)) {
                return;
            }
            add(s.getMessage(), depth);
            throwable(s.getException(), depth + 1);
            if (s.isMultiStatus()) {
                for (IStatus child : s.getChildren()) {
                    status(child, depth + 1);
                }
            }
        }
    }

    /**
     * Значение секрета. В кавычках: {@code ""} внутри не закрывает, незакрытая кавычка тянется до конца
     * строки, символы сразу за закрывающей кавычкой входят в значение ({@code "ab"cd}). Без кавычек: до
     * пробела, поэтому {@code , ; ) "} внутри значения его не обрывают.
     *
     * <p>Пароль с пробелом без кавычек регуляркой не лечится: хвост после пробела от обычного текста не
     * отличить, {@code /P se cret} даёт {@code /P *** cret}. Буквальное вхождение вырезает тот, кто пароль
     * знает ({@code ThickClientOps}, {@code TestRunnerLauncher}). Квантификаторы ревнивые: на длинной строке
     * нет возвратов и переполнения стека.
     */
    private static final String SECRET_VALUE = "\"(?:[^\"\\r\\n]++|\"\")*+(?:\"\\S*|$)|\\S+";

    private static final int SECRET_FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.MULTILINE;

    /**
     * Опции 1cv8 с секретом: без учёта регистра, значение отдельным словом, слитно с опцией или через
     * запятую, если команду напечатали списком ({@code /P пароль}, {@code /pпароль}, {@code /UCкод},
     * {@code [/P, пароль]}). Слитный {@code /P…} может задеть постороннюю опцию на {@code P}: при сомнении
     * скрываем (fail-closed).
     */
    private static final Pattern SECRET_OPTION = Pattern.compile(
        "(?<![\\p{L}\\p{N}:/\\\\.])/(UC|DBPassword|DBPwd|P)(,?\\s*)(?:" + SECRET_VALUE + ")", SECRET_FLAGS);

    /**
     * Та же опция сразу после буквы, цифры или знака пути ({@code cmd:/P x}, {@code //P x},
     * {@code a./P x}, {@code user/P x}): считается опцией, только если значение отделено пробелом или
     * взято в кавычки. Слитное значение здесь неотличимо от пути ({@code C:/Program Files},
     * {@code http://P/x}, {@code src/Catalogs/Products}) и остаётся: скрывать пришлось бы половину путей
     * в диагностике, а {@code user/Pпароль} в командной строке не встречается, опции идут через пробел.
     */
    private static final Pattern SECRET_OPTION_AFTER_TOKEN = Pattern.compile(
        "(?<=[\\p{L}\\p{N}:/\\\\.])/(UC|DBPassword|DBPwd|P)([ \\t]+|(?=\"))(?:" + SECRET_VALUE + ")", SECRET_FLAGS);

    /**
     * Пароли в строке подключения: {@code Pwd=}, {@code DBPwd=}, {@code SPwd=}. Значение до {@code ;}, если он
     * есть на этой строке (пробел внутри пароля не обрывает), иначе до пробела: {@code Pwd=se cret} без
     * {@code ;} и кавычек оставляет хвост, его от текста не отличить. {@code ;} ищется не дальше 1000 символов:
     * иначе много ключей на длинной строке дают квадратичное время.
     */
    private static final String KEY_PREFIX = "(?<![\\p{L}\\p{N}_])((?:DB|S)?Pwd)\\s*=\\s*(?:\"(?:[^\"\\r\\n]++|\"\")*+(?:\"[^;\\s]*|$)|";
    private static final String KEY_END = "[^;\\s]*)";
    private static final Pattern SECRET_KEY = Pattern.compile(
        KEY_PREFIX + "[^;\\r\\n]{0,1000}+(?=;)|" + KEY_END, SECRET_FLAGS);
    // Без разделителя сразу применяем то же правило для значения до пробела.
    private static final Pattern SECRET_KEY_WITHOUT_SEPARATOR = Pattern.compile(KEY_PREFIX + KEY_END, SECRET_FLAGS);

    private EdtErrorChain() { }

    /** Все исключения цепочки от верхнего к корню: причины, исключения статусов, подавленные. */
    public static List<Throwable> causes(Throwable t) {
        Walk w = new Walk();
        w.throwable(t, 0);
        return w.throwables;
    }

    /** Непустые сообщения статуса, его детей и вложенных исключений в порядке обхода, без дублей. */
    public static List<String> messages(IStatus status) {
        Walk w = new Walk();
        w.status(status, 0);
        return texts(w);
    }

    /** То же для исключения: сообщение каждого звена цепочки (в том числе статусов внутри него). */
    public static List<String> messages(Throwable t) {
        Walk w = new Walk();
        w.throwable(t, 0);
        return texts(w);
    }

    /**
     * Корневая причина: сообщение самого глубокого звена (при равной глубине — первое в обходе).
     * Пустая строка, если во всей цепочке нет ни одного сообщения.
     */
    public static String rootMessage(IStatus status, Throwable t) {
        Walk w = new Walk();
        w.status(status, 0);
        w.throwable(t, 0);
        return deepest(w);
    }

    /** Корневая причина исключения; см. {@link #rootMessage(IStatus, Throwable)}. */
    public static String rootMessage(Throwable t) {
        return rootMessage(null, t);
    }

    /**
     * Дописывает к исходному тексту ошибки поле {@code rootCause}: сообщение самого глубокого звена
     * цепочки, если оно непусто и ещё не содержится в тексте. Исходный текст не меняется.
     */
    public static String withRootCause(String text, Throwable t) {
        String root = rootMessage(t);
        if (root.isBlank() || (text != null && text.contains(root))) {
            return text;
        }
        return text + " (rootCause: " + root + ")";
    }

    /** Все сообщения статуса и исключения вместе: статус впереди. */
    public static List<String> allMessages(IStatus status, Throwable t) {
        Walk w = new Walk();
        w.status(status, 0);
        w.throwable(t, 0);
        return texts(w);
    }

    /** Все исключения статуса и исключения вместе: исключения статуса впереди. */
    public static List<Throwable> allCauses(IStatus status, Throwable t) {
        Walk w = new Walk();
        w.status(status, 0);
        w.throwable(t, 0);
        return w.throwables;
    }

    /**
     * Прячет значения {@code /P}, {@code /UC}, {@code /DBPassword}, {@code /DBPwd} в командной
     * строке 1cv8 и {@code Pwd=}, {@code DBPwd=}, {@code SPwd=} в строке подключения, которые платформа
     * может повторить в тексте отказа. Пределы см. у {@link #SECRET_VALUE}.
     */
    public static String maskSecrets(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = SECRET_OPTION.matcher(text).replaceAll("/$1$2***");
        masked = SECRET_OPTION_AFTER_TOKEN.matcher(masked).replaceAll("/$1$2***");
        Pattern keys = masked.indexOf(';') < 0 ? SECRET_KEY_WITHOUT_SEPARATOR : SECRET_KEY;
        return keys.matcher(masked).replaceAll("$1=***");
    }

    /** Итог рефлексивного вызова: значение либо текст причины, по которой его получить не вышло. */
    public record Reflected(Object value, String failure) {
        public boolean present() {
            return value != null;
        }
    }

    /**
     * Вызывает публичный метод без аргументов по имени. Нужен для API, которого нет в
     * компилируемой ветке EDT или чей класс бандлу не виден ({@code DesignerClientException}).
     * Отсутствие метода не исключение: причина возвращается в {@link Reflected#failure()}.
     */
    public static Reflected invokeNoArg(Object target, String method) {
        if (target == null) {
            return new Reflected(null, "объекта нет");
        }
        try {
            Method m = target.getClass().getMethod(method);
            return new Reflected(m.invoke(target), null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return new Reflected(null, e.toString());
        }
    }

    private static List<String> texts(Walk w) {
        List<String> out = new ArrayList<>(w.nodes.size());
        for (Node n : w.nodes) {
            out.add(n.message);
        }
        return out;
    }

    private static String deepest(Walk w) {
        Node best = null;
        for (Node n : w.nodes) {
            if (best == null || n.depth > best.depth) {
                best = n;
            }
        }
        return best == null ? "" : best.message;
    }
}
