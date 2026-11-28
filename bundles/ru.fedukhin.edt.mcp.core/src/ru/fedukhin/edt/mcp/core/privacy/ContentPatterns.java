package ru.fedukhin.edt.mcp.core.privacy;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Content-regex подстраховка (слой 3, fail-closed) для свободных строк. */
public final class ContentPatterns {

    // email
    private static final Pattern EMAIL = Pattern.compile(
        "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    // СНИЛС: 123-456-789 01
    private static final Pattern SNILS = Pattern.compile(
        "(?<!\\d)\\d{3}-\\d{3}-\\d{3}\\s?\\d{2}(?!\\d)");
    // телефон: +7/8 с разделителями, минимум 10 цифр
    private static final Pattern PHONE = Pattern.compile(
        "(?<!\\d)(?:\\+7|8)[\\s\\-()]*\\d{3}[\\s\\-()]*\\d{3}[\\s\\-()]*\\d{2}[\\s\\-()]*\\d{2}(?!\\d)");
    // ОГРН(13)/ОГРНИП(15)
    private static final Pattern OGRN = Pattern.compile("(?<!\\d)(?:\\d{13}|\\d{15})(?!\\d)");
    // Границы цифровых групп: (?<!\d)…(?!\d), а не \b. \b в Java 19+ ASCII-only, и поведение на
    // «ИНН7707083893» зависело от версии JDK. Теперь номер вплотную к тексту (кириллица, латиница)
    // маскируется на любой Java, а внутри более длинного числа не режется.
    // ИНН юрлица(10)/физлица(12).
    // Примечание: любое «голое» 10/12-значное число (номер заказа, счёта,
    // штрихкод и т.п.) будет излишне замаскировано как ИНН — это осознанный
    // fail-closed компромисс для этого backstop-слоя.
    private static final Pattern INN = Pattern.compile("(?<!\\d)(?:\\d{10}|\\d{12})(?!\\d)");
    // паспорт РФ: 4 + 6 цифр, разделённые пробелом (реальный разделитель серии/номера).
    // Без обязательного пробела «голое» 10-значное число совпадало бы и с
    // паспортом, и с ИНН — паспорт шёл в цикле первым и маскировал бы его
    // неверной меткой, оставляя ветку ИНН(10) мёртвым кодом.
    private static final Pattern PASSPORT = Pattern.compile("(?<!\\d)(?:\\d{4}\\s\\d{6}|\\d{2}\\s\\d{2}\\s\\d{6})(?!\\d)");
    // Банковский счёт (р/с, к/с) — ровно 20 цифр, с разделителями или без.
    // CLAUDE.md заявлял охват «БИК/р/с», а паттернов на них не было вовсе.
    private static final Pattern ACCOUNT = Pattern.compile(
        "(?<!\\d)(?:\\d{20}|\\d{5}[\\s\\-]\\d{3}[\\s\\-]\\d[\\s\\-]\\d{4}[\\s\\-]\\d{7})(?!\\d)");
    // Карта: 16 цифр подряд либо группами по 4.
    private static final Pattern CARD = Pattern.compile(
        "(?<!\\d)(?:\\d{16}|\\d{4}[\\s\\-]\\d{4}[\\s\\-]\\d{4}[\\s\\-]\\d{4})(?!\\d)");
    // СНИЛС без разделителей — 11 цифр. Идёт ПОСЛЕ телефона: 8XXXXXXXXXX это тоже 11 цифр,
    // и телефон должен получить свою метку первым.
    private static final Pattern SNILS_PLAIN = Pattern.compile("(?<!\\d)\\d{11}(?!\\d)");
    // БИК — 9 цифр, российские начинаются на 04 или 05. Сужено до этих префиксов:
    // «любое 9-значное число» давало бы слишком много ложных срабатываний.
    private static final Pattern BIK = Pattern.compile("(?<!\\d)0[45]\\d{7}(?!\\d)");
    // Нарушение уникального индекса в PostgreSQL: «DETAIL: Key (поля)=(значения)», по-русски
    // «ПОДРОБНОСТИ: Ключ "(поля)=(значения)"». ФИО и наименования шаблоны выше не опознают, поэтому
    // значения скрываются целиком: до завершающих слов СУБД, значение может содержать перевод строки;
    // без этих слов до конца строки. Имена полей остаются: они нужны для диагностики. Пределы длины
    // {0,1000} и {0,4000} — против квадратичного времени на длинном тексте.
    private static final Pattern DB_KEY_VALUES = Pattern.compile(
        "(?iU)((?:Key|Ключ)\\s+\"?\\([^\\r\\n]{0,1000}?\\)\\s*=\\s*\\()"
        + "(?:[\\s\\S]{0,4000}?\\)\"?\\s+(?:already exists|is not present|уже существует|отсутствует)[^\\r\\n]*"
        + "|[^\\r\\n]*)");
    // Нарушение NOT NULL и CHECK в PostgreSQL: вся строка таблицы со значениями.
    private static final Pattern DB_FAILING_ROW = Pattern.compile(
        "(?iU)((?:Failing row contains|Ошибочная строка содержит)\\s*\\()"
        + "(?:[\\s\\S]{0,4000}?\\)\\.?[ \\t]*(?=\\r?\\n|\\z)|[^\\r\\n]*)");

    // Порядок важен: более специфичные и более длинные — раньше, иначе короткий
    // паттерн заберёт часть длинного номера и повесит неверную метку.
    private static final Pattern[][] LABELLED = {
        {EMAIL}, {SNILS}, {PHONE}, {PASSPORT}, {ACCOUNT}, {CARD}, {OGRN}, {SNILS_PLAIN}, {INN}, {BIK}
    };
    private static final String[] LABELS = {
        "email", "снилс", "телефон", "паспорт", "счёт", "карта", "огрн", "снилс", "инн", "бик"
    };

    private ContentPatterns() {}

    public static boolean hasPii(String text) {
        if (text == null) return false;
        return !maskInline(text).equals(text);
    }

    public static String maskInline(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = DB_KEY_VALUES.matcher(text).replaceAll("$1[скрыто:значение ключа])");
        out = DB_FAILING_ROW.matcher(out).replaceAll("$1[скрыто:значения строки])");
        for (int i = 0; i < LABELLED.length; i++) {
            out = replace(out, LABELLED[i][0], "[скрыто:" + LABELS[i] + "]");
        }
        return out;
    }

    private static String replace(String text, Pattern p, String repl) {
        Matcher m = p.matcher(text);
        return m.find() ? m.replaceAll(Matcher.quoteReplacement(repl)) : text;
    }
}
