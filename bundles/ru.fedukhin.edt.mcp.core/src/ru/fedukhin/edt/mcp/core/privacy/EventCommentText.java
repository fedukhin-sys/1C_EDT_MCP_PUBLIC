package ru.fedukhin.edt.mcp.core.privacy;

import java.util.regex.Pattern;

/** Уточняет контекст ссылок и документов в комментариях журнала регистрации. */
final class EventCommentText {
    private static final String MASK = "[скрыто:реквизит]";
    private static final String METADATA = "(?:Справочник(?:Ссылка)?|Документ(?:Ссылка)?|Catalog(?:Ref)?"
        + "|Document(?:Ref)?)\\.[\\p{L}_]\\w*+";
    private static final String ENTITY = "организаци[яи]|контрагент(?:а|ы)?|партн[её]р(?:а|ы)?|клиент(?:а|ы)?"
        + "|поставщик[аи]?|покупател[ьяи]|заказчик[аи]?|получател[ьяи]|отправител[ьяи]|перевозчик[аи]?"
        + "|сотрудник[аи]?|пользовател[ьяи]|водител[ьяи]|(?:физ(?:ическ(?:ое|ого))?|контактн(?:ое|ого))\\h*+лиц[оа]";
    private static final String SEPARATOR = "(?:\\h*+[:=]\\h*+|\\h++)";
    // У UUID задания или метаданных нет такой подписи. Произвольные UUID остаются техническими.
    private static final Pattern REFERENCE = Pattern.compile("(?iU)(?<!\\w)((?:" + METADATA + "|" + ENTITY + ")"
        + SEPARATOR + "(?:(?:uuid|guid|идентификатор|ссылка)" + SEPARATOR + ")?[({<\"'«]?)"
        + "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?!\\w)");

    // Тип документа может быть произвольным. Дату и время смотрим без включения в замену.
    private static final Pattern DATED_NUMBER = Pattern.compile("(?iU)(?<![\\w-])[\\p{L}\\d]{1,6}+-\\d{3,}+"
        + "(?=\\h++от\\h++\\d{2}\\.\\d{2}\\.\\d{4}\\b)");
    private static final Pattern TRANSPORT_NUMBER = Pattern.compile("(?iU)(?<!\\w)"
        + "((?:заказ\\h*+\\(заявка\\)|поручение\\h++экспедитору|задание\\h++на\\h++перевозку)"
        + "\\h*+(?:[:=]\\h*+(?:№\\h*+)?|№\\h*+))"
        + "(?!\\d{2}\\.\\d{2}\\.\\d{4}\\b|\\d{4}-\\d{2}-\\d{2}\\b|\\d{1,2}:\\d{2})"
        + "(?=[\\p{L}./_\\-–]*+\\d)[\\p{L}\\d]++(?:[./_\\-–][\\p{L}\\d]++)*+");

    private EventCommentText() { }

    /** Выполняется до общей обработки, которая сохраняет технические UUID целиком. */
    static String mask(String text) {
        String out = REFERENCE.matcher(text).replaceAll("$1" + MASK);
        out = DATED_NUMBER.matcher(out).replaceAll(MASK);
        out = TRANSPORT_NUMBER.matcher(out).replaceAll("$1" + MASK);
        return DeliveryText.mask(out);
    }
}
