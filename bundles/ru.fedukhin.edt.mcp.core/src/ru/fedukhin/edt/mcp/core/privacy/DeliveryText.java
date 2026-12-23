package ru.fedukhin.edt.mcp.core.privacy;

import java.util.regex.Pattern;

/** Составные описания перевозок, в которых реквизиты получателей идут без имён полей. */
final class DeliveryText {
    private static final Pattern POSTCODE = Pattern.compile("(?<!\\d)\\d{6}\\h*+,");
    private static final Pattern BUILDING = Pattern.compile(
        "(?iU)(?<!\\w)(?:д\\.|дом\\b|корп(?:ус|\\.)|владение|стр\\.)\\h*+№?\\h*+\\d");
    private static final Pattern TRADE_NAME = Pattern.compile(
        "(?iU)(?<!\\w)торговый\\h++дом\\h*+[«„“\"']");
    private static final Pattern SHIPMENT = Pattern.compile(
        "(?iU)(?<!\\w)(?:поручени[ея]\\h++экспедитору|задани[ея]\\h++на\\h++перевозку"
        + "|транспортная\\h++накладная|грузо(?:отправитель|получатель))(?!\\w)");
    private static final Pattern CONTACT = Pattern.compile(
        "(?iU)(?<!\\w)(?:доставка|адрес|склад|водитель|телефон|контактное\\h++лицо|грузополучатель)"
        + "\\h*+[:=«„“\"']");

    private DeliveryText() { }

    /**
     * В сообщении бывают несколько адресов, маршрут и контакты на разных строках. Граница
     * последнего реквизита неизвестна. Скрываем весь комментарий, сохраняя поля события.
     */
    static String mask(String text) {
        if (POSTCODE.matcher(text).find() && BUILDING.matcher(text).find()
                || TRADE_NAME.matcher(text).find()
                || SHIPMENT.matcher(text).find() && CONTACT.matcher(text).find()) {
            return "[скрыто:реквизиты доставки]";
        }
        return text;
    }
}
