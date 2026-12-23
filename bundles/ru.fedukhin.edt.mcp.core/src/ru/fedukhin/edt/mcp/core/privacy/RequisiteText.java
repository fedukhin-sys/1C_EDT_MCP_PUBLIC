package ru.fedukhin.edt.mcp.core.privacy;

import java.util.regex.Pattern;

/** Реквизиты в текстовых представлениях 1С без разделителя «:» или «=». */
final class RequisiteText {
    private static final String MASK = "[скрыто:реквизит]";
    private static final Pattern REGISTRATION = Pattern.compile("(?iU)(?<!\\w)"
        + "(?:(КПП\\h++)\\d{4}[0-9A-Z]{2}\\d{3}|(ОКПО\\h++)\\d{8}(?:\\d{2})?)(?!\\w)");

    private static final String DOCUMENT_TYPE = "(?:договор(?:а|у|ом|е)?|заказ(?:\\h++(?:клиента|покупателя|поставщику))?"
        + "|сч[её]т(?:-фактура|\\h++на\\h++оплату)?|накладная|акт|упд|документ"
        + "|(?:реализация|поступление)\\h++товаров\\h++и\\h++услуг)";
    private static final String NUMBER = "[\\p{L}\\d]++(?:[./_\\-–][\\p{L}\\d]++)*+";
    // У типового представления ссылки 1С знак № может отсутствовать. Тогда требуем цифру и дату.
    private static final Pattern DOCUMENT = Pattern.compile("(?iU)(?<!\\w)"
        + "((?:" + DOCUMENT_TYPE + "\\h*+№|номер\\h*+(?:документа|договора|заказа|сч[её]та)\\h*+[:=])\\h*+)"
        + "(?!не\\b|от\\b)" + NUMBER);
    private static final Pattern DATED_DOCUMENT = Pattern.compile("(?iU)(?<!\\w)(" + DOCUMENT_TYPE + "\\h++)"
        + "(?=[\\p{L}./_\\-–]*+\\d)" + NUMBER + "(?=\\h++от\\h++\\d{2}\\.\\d{2}\\.\\d{4}\\b)");
    // Маркер номера разрывает обычный цифровой шаблон паспорта. Проверяем подпись и обе группы.
    private static final Pattern PASSPORT = Pattern.compile("(?iU)(?<!\\w)"
        + "(паспорт(?:\\h++РФ)?(?:\\h++сери[яи])?\\h*+[:=]?\\h*+)"
        + "\\d{2}\\h*+\\d{2}\\h*+(?:№|номер)\\h*+\\d{6}(?!\\d)");

    // Захватываем телефон до обработки полей: закрывающая скобка кода города не завершает значение.
    private static final Pattern PHONE = Pattern.compile("(?iU)(?<!\\w)"
        + "((?:телефон|тел\\.?|моб\\.)(?!\\w)\\h*+[:=]?\\h*+)"
        + "(?:(?:(?:\\+7|8)\\h*+[-(]?\\h*+\\d{3}\\)?|\\(\\d{3}\\))[\\h-]*+\\d{3}|\\d{2,3})"
        + "[\\h-]*+\\d{2}[\\h-]*+\\d{2}(?!\\d)");
    private static final Pattern EXTENSION = Pattern.compile("(?iU)(?<=\\d)"
        + "([\\h,;]*+(?:доб\\.?|добавочный|внутренний|ext\\.?)\\h*+[:=]?\\h*+)\\d++");
    private static final Pattern VEHICLE = Pattern.compile("(?iU)(?<![\\w.])"
        + "((?:гос\\.?\\h*+номер|номер\\h++(?:авто|тс)|регистрационный\\h++знак)\\h*+[:=]?\\h*+)"
        + "[А-ЯA-Z][\\h-]*+\\d{3}[\\h-]*+[А-ЯA-Z]{2}[\\h-]*+\\d{2,3}(?!\\w)");

    // «Индекс, город, название улицы ул., дом». Индекс, тип улицы и дом обязательны.
    private static final Pattern POSTAL_ADDRESS = Pattern.compile(
        "(?iU)(?<!\\w)\\d{6},\\h*+(?:(?:г\\.|город\\b)\\h*+)?[\\p{L}][\\p{L} .-]{0,80}+,\\h*+"
        + "[\\p{L}\\d][\\p{L}\\d .-]{0,90}?\\h++(?:ул\\.?|улица|пер\\.?|переулок|пр-т|проспект),\\h*+"
        + "(?:(?:д\\.|дом\\b)\\h*+)?\\d[\\d\\p{L}/-]*+"
        + "(?:,\\h*+(?:кв\\.|квартира|корп\\.|корпус|стр\\.|строение|офис)\\h*+[\\d\\p{L}/-]++)*+");

    // Для адреса без подписи требуем и населённый пункт, и улицу. Не захватываем соседние поля.
    private static final String PLACE = "[\\p{L}\\d][\\p{L}\\d .-]{0,100}+";
    private static final Pattern ADDRESS = Pattern.compile("(?iU)(?<![\\w.])"
        + "(?:\\d{6},\\h*+)?(?:г\\.|город\\b)\\h*+" + PLACE + ",\\h*+"
        + "(?:ул\\.|улица\\b|пер\\.|переулок\\b|пр-т\\b|проспект\\b)\\h*+" + PLACE
        + "(?:,\\h*+(?:д\\.|дом|кв\\.|квартира|корп\\.|корпус|стр\\.|строение|офис)\\h*+[\\d\\p{L}/-]++)*+");

    private RequisiteText() { }

    static String mask(String text) {
        String out = REGISTRATION.matcher(text).replaceAll("$1$2" + MASK);
        out = DOCUMENT.matcher(out).replaceAll("$1" + MASK);
        out = DATED_DOCUMENT.matcher(out).replaceAll("$1" + MASK);
        out = PASSPORT.matcher(out).replaceAll("$1" + MASK);
        out = VEHICLE.matcher(out).replaceAll("$1" + MASK);
        out = EXTENSION.matcher(out).replaceAll("$1" + MASK);
        out = PHONE.matcher(out).replaceAll("$1" + MASK);
        out = POSTAL_ADDRESS.matcher(out).replaceAll(MASK);
        return ADDRESS.matcher(out).replaceAll(MASK);
    }
}
