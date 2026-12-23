package ru.fedukhin.edt.mcp.core.privacy;

import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.api.EdtErrorChain;

/** Выборочная очистка свободных строк. Для значений полей ИБ нужна также проверка структуры. */
public final class PersonalText {
    private static final String PERSON = "[скрыто:фио]";
    private static final String ORGANIZATION = "[скрыто:организация]";
    private static final String PARTY = "[скрыто:контрагент]";
    private static final String ATTRIBUTE = "[скрыто:реквизит]";

    private static final String LEGAL_FORM = "ООО|АО|ОАО|ЗАО|ПАО|НАО|ИП|КФХ|АНО|НКО|ГУП|МУП|ФГУП|ТОО"
        + "|ТСЖ|СНТ|СПК|ФКУ|ФГУ|МОУ|МДОУ|(?:ФГ|Г|М)[БАК](?:У[ЗК]?|ОУ|ПОУ|ДОУ|НУ)";
    private static final String COMPANY_WORD = "[А-ЯЁA-Z][\\p{L}\\d_-]{1,63}";
    // В списках организаций юрформа бывает после названия. Не забираем слово перед обычным «ООО Название».
    private static final Pattern SUFFIX = Pattern.compile(
        "(?U)(?<!\\w)(?:(?:" + COMPANY_WORD + "\\h++){0,3}" + COMPANY_WORD
        + "|«[^«»\\r\\n]++»|(?:\\\\)?\"[^\"\\r\\n]++\")"
        + "(?:(?:,\\h*+|\\h++)(?:" + LEGAL_FORM + ")\\b|\\h*+\\((?:" + LEGAL_FORM + ")\\))"
        + "(?=\\h*+(?:$|[;,!?\\r\\n)\\]»]|[.\"'](?!\\w)|(?:не|от|код|сумма|ошибка)\\b))");

    // Не принимаем имя реквизита в пути метаданных или часть идентификатора за подпись значения.
    private static final Pattern PREFIX = Pattern.compile(
        "(?iU)(?<!\\w)(?:(?<!\\.)(?:(?<person>ф\\.?и\\.?о\\.?|фамилия|отчество|физ(?:ическое)?\\h*лицо"
        + "|имя|ответственный|сотрудник|водитель|контактное\\h*лицо|пользователь|представитель|full_?name|employee)"
        + "|(?<org>организация|фирма|компания|магазин|банк|филиал|обособленное\\h++подразделение"
        + "|юр(?:идическое)?\\h*лицо|наименование\\h*организации|organization|company)"
        + "|(?<party>контрагент|контрагенты|покупатель|заказчик|поставщик|продавец|клиент|партн[её]р"
        + "|получатель|плательщик|грузоотправитель|грузополучатель|наименование\\h*контрагента"
        + "|counterparty|customer|supplier|partner)"
        + "|инн|кпп|огрн(?:ип)?|окпо|бик|снилс|паспорт|дата\\h*рождения|телефон|e-?mail|почта"
        + "|(?<address>(?:(?:юридический|фактический|почтовый)\\h*)?адрес(?:\\h++доставки)?)"
        + "|расч[её]тный\\h*сч[её]т|р/с|к/с)"
        + "(?:(?<quote>[\"']?)\\h*+(?<separator>[:=])\\h*+|\\h++(?=[«„“\"']))"
        + "|(?<form>" + LEGAL_FORM + "|общество\\h+с\\h+ограниченной\\h+ответственностью"
        + "|(?:публичное\\h+)?акционерное\\h+общество|индивидуальный\\h+предприниматель)"
        + "(?:\\h++|(?=[«„“\"'])))");

    // Разделители внутри кавычек входят в значение. Учитываем экранирование JSON и удвоение кавычек в 1С.
    private static final Pattern QUOTED = Pattern.compile(
        "\"(?:[^\"\\\\\\r\\n]++|\\\\.|\"\")*+\"|«[^»\\r\\n]*+»|„[^“”\\r\\n]*+[“”]|“[^”\\r\\n]*+”|'[^'\\r\\n]*+'");
    private static final String FIELD_END = "[;|\\r\\n)}\\]\"'«»„“]"
        + "|(?<!\\h)\\h++(?=\\w{1,64}\\h*+[:=]|(?:не|от|код|сумма|ошибка|строка|уже|недоступен)\\b)";
    private static final Pattern END = Pattern.compile("(?U),|(?<!\\p{Lu})\\.(?=\\h|$)|" + FIELD_END);
    private static final Pattern ADDRESS_END = Pattern.compile("(?U)" + FIELD_END);
    private static final Pattern NON_VALUE = Pattern.compile(
        "(?iU)(?:null|true|false|неопределено|истина|ложь|не\\h++(?:заполнен|найден|указан)[аоы]?"
        + "|&\\w++|(?:справочник(?:ссылка)?|catalog(?:ref)?)\\.\\w++)(?=\\s|[,;)}\\]»\"']|\\.(?:\\s|[»\"']|$)|$)");
    // В строке запроса «ПО Организация = Т.Организация» правая часть — ссылка на поле.
    // Нужны ключевое слово, равенство и полный путь. Инициалы и начало email не подходят.
    private static final Pattern QUERY_CONDITION = Pattern.compile(
        "(?iU)(?<![\\w.])(?:где|по|и|или|когда|where|on|and|or|when)\\h++$");
    private static final Pattern QUERY_FIELD = Pattern.compile(
        "(?U)[\\p{L}_]\\w*+(?:\\.[\\p{L}_]\\w++)++(?=\\s|[,;)}\\]]|$)");

    private static final String WORD = "[А-ЯЁ](?:[а-яё]{1,40}|[А-ЯЁ]{1,40})(?:-[А-ЯЁ][А-ЯЁа-яё]{1,40})?";
    private static final String PATRONYMIC = "[А-ЯЁ][А-ЯЁа-яё]{1,36}(?iu:вич|вна|ич|ична|инична|вича|вичу|вны|вне|вичем|вной)";
    private static final String SURNAME = "[А-ЯЁ][А-ЯЁа-яё]{1,36}(?iu:ов|ев|ёв|ин|ын|ова|ева|ёва|ина|ына|ский|ская|енко)";
    private static final String INITIALS = "[А-ЯЁ]\\.\\h*+[А-ЯЁ]\\.";
    // В паре без фамилии требуем характерное окончание отчества: одного «ич» недостаточно.
    private static final String GIVEN_PATRONYMIC = WORD + "\\h++[А-ЯЁ][А-ЯЁа-яё]{1,36}(?iu:[оеё]в(?:ич|на)|ична)";
    // Для фамилий без характерного окончания нужны дополнительные признаки. Почта к этому
    // моменту уже заменена маской, в том числе при повторной обработке сообщения ошибки.
    private static final String MAIL_NAME = WORD + "\\h++" + WORD
        + "(?=\\h*+<\\h*+\\[скрыто(?::email)?\\]\\h*+>)";
    private static final String GIVEN_NAME = "(?:Ф[её]дор|Александр|Алексей|Андрей|Дмитрий|Иван|П[её]тр"
        + "|Сергей|Николай|Анна|Елена|Мария|Наталья|Ольга|Татьяна)";
    // В обратном порядке окончания фамилий совпадают с родительным падежом в заголовках
    // («Список Документов»). Исключаем названия операций и типичные множественные числа.
    private static final String FIRST_LAST = "(?!(?iu:список|настройка|выбор|поиск|проверка|импорт|экспорт"
        + "|загрузка|выгрузка|количество|обработка|обновление|уч[её]т|каталог|журнал|регистр|форма|ошибка"
        + "|получатель|ответственный|пользователь|сотрудник|контрагент|проект)\\b)" + WORD
        + "\\h++(?!(?iu:(?:документ|отч[её]т|проект|объект|элемент|реквизит|справочник|файл|параметр|товар"
        + "|заказ|запрос|контрагент|сотрудник|клиент|метод|вызов|результат|статус)ов)\\b)" + SURNAME;
    private static final Pattern NAME = Pattern.compile(
        "(?U)(?<!\\w)(?:" + WORD + "\\h++" + WORD + "\\h++" + PATRONYMIC
        + "|" + WORD + "\\h++" + PATRONYMIC + "\\h++" + WORD
        + "|" + WORD + "\\h++" + INITIALS + "|(?<![А-ЯЁ]\\.)" + INITIALS + "\\h*+" + WORD
        + "|(?iu:" + SURNAME + "\\h++" + WORD + "\\h++" + PATRONYMIC + ")"
        + "|" + GIVEN_PATRONYMIC + "|" + MAIL_NAME + "|" + GIVEN_NAME + "\\h++" + WORD
        + "|" + SURNAME + "\\h++(?:" + WORD + "|[А-ЯЁ]\\.)|" + FIRST_LAST + ")(?!\\w)");

    // Для произвольных девяти цифр и имён после @ нужна явная подпись.
    private static final Pattern BANK_CODE = Pattern.compile("(?iU)(?<!\\w)(БИК\\h++)\\d{9}(?!\\w)");
    private static final Pattern MESSENGER = Pattern.compile(
        "(?iU)(?<![\\w.])(?:((?:telegram|телеграмм?|тг|tg)(?:\\h*+[:=]\\h*+|\\h++))@"
        + "|((?:https?://)?t(?:elegram)?\\.me/))[a-z0-9_]++");

    // В адресах с кириллицей проверяем и локальную часть, и домен. Начинаем только с границы
    // адреса, чтобы длинное слово без @ не сканировалось заново с каждой следующей буквы.
    private static final Pattern EMAIL = Pattern.compile(
        "(?<![\\p{L}\\d._%+-])[\\p{L}\\d._%+-]++@[\\p{L}\\d.-]+\\.[\\p{L}]{2,}+");
    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_]++");

    // Последний блок UUID и квалификатор сборки похожи на ИНН, наносекунды в ISO 8601 — на БИК.
    // Непрерывная длинная ASCII-строка приводит к квадратичному поиску email в ContentPatterns.
    private static final Pattern TECHNICAL = Pattern.compile(
        "(?iU)(?<![0-9a-f])[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?![0-9a-f])"
        + "|(?<!\\d)\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[.,]\\d{1,9}+(?:Z|[+-]\\d{2}:?\\d{2})?(?!\\d)"
        + "|(?<![\\d.])(?:\\d{1,5}\\.){2,4}\\d{10,16}(?!\\d)"
        + "|(?<![\\w.])(?:timestamp|unixTime|durationMs|количество|сумма|quantity|amount)"
        + "[\"']?(?:\\h*+[:=]\\h*+|\\h++)[\"']?[+-]?\\d{9,19}+(?:[.,]\\d++)?"
        + "|(?<![A-Z0-9._%+-])(?:[A-Z0-9._%+-]{256,}+(?:@[A-Z0-9.-]*+)?"
        + "|[A-Z0-9._%+-]++@[A-Z0-9.-]{256,}+)|\\x00");
    private static final Pattern SAVED = Pattern.compile("\\x00(\\d+)\\x00");

    private PersonalText() { }

    public static String mask(String text) {
        // У большинства узлов дерева метаданных значение — одиночный идентификатор без цифр.
        if (text == null || text.isEmpty() || IDENTIFIER.matcher(text).matches()) return text;
        String cleaned = RequisiteText.mask(EdtErrorChain.maskSecrets(text));
        cleaned = BANK_CODE.matcher(cleaned).replaceAll("$1[скрыто:бик]");
        cleaned = MESSENGER.matcher(cleaned).replaceAll("$1$2" + ATTRIBUTE);
        cleaned = fields(SUFFIX.matcher(cleaned).replaceAll(ORGANIZATION));
        if (cleaned.indexOf('@') >= 0) cleaned = EMAIL.matcher(cleaned).replaceAll("[скрыто:email]");
        cleaned = NAME.matcher(cleaned).replaceAll(PERSON);
        var saved = new ArrayList<String>();
        // Изолируем технические фрагменты, не разрезая сообщения об ошибке СУБД. Входные нулевые
        // символы тоже сохраняем, поэтому текст не может подставить собственную ссылку.
        String prepared = TECHNICAL.matcher(cleaned).replaceAll(m -> {
            if (m.group().indexOf('@') >= 0) return "[скрыто:email]";
            saved.add(m.group());
            return "\0" + (saved.size() - 1) + "\0";
        });
        String masked = ContentPatterns.maskInline(prepared);
        if (saved.isEmpty()) return masked;
        return SAVED.matcher(masked).replaceAll(m -> Matcher.quoteReplacement(saved.get(Integer.parseInt(m.group(1)))));
    }

    private static String fields(String text) {
        Matcher label = PREFIX.matcher(text);
        Matcher quote = QUOTED.matcher(text);
        Matcher nonValue = NON_VALUE.matcher(text);
        var out = new StringBuilder();
        int from = 0;
        while (label.find(from)) {
            int value = label.end();
            boolean legalForm = label.group("form") != null;
            if ("=".equals(label.group("separator"))
                    && QUERY_FIELD.matcher(text).region(value, text.length()).lookingAt()
                    && QUERY_CONDITION.matcher(text).region(Math.max(0, label.start() - 64), label.start()).find()) {
                out.append(text, from, value);
                from = value;
                continue;
            }
            boolean quoted = quote.region(value, text.length()).lookingAt();
            int stop = quoted ? quote.end() : valueEnd(text, value, label.group("address") != null, quote);
            boolean status = !legalForm && (quoted ? nonValue.region(value + 1, stop - 1).matches()
                : nonValue.region(value, text.length()).lookingAt());
            if (stop <= value || text.startsWith("[скрыто:", value) || status) {
                out.append(text, from, value);
                from = value;
                continue;
            }
            String marker = legalForm || label.group("org") != null ? ORGANIZATION
                : label.group("person") != null ? PERSON : label.group("party") != null ? PARTY : ATTRIBUTE;
            boolean keepQuotes = quoted && !legalForm;
            out.append(text, from, legalForm ? label.start() : value + (keepQuotes ? 1 : 0));
            if (!quoted && "\"".equals(label.group("quote"))) out.append('"').append(marker).append('"');
            else out.append(marker);
            from = stop - (keepQuotes ? 1 : 0);
        }
        return from == 0 ? text : out.append(text, from, text.length()).toString();
    }

    /** В «Контрагент=ООО "Название"» кавычки закрывают имя компании, а не всё поле. */
    private static int valueEnd(String text, int start, boolean address, Matcher quote) {
        Matcher end = (address ? ADDRESS_END : END).matcher(text);
        if (!end.find(start)) return text.length();
        int pos = end.start();
        if (pos > start && ("«„“".indexOf(text.charAt(pos)) >= 0 || Character.isWhitespace(text.charAt(pos - 1)))
                && quote.region(pos, text.length()).lookingAt()) return quote.end();
        return pos;
    }
}
