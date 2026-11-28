package ru.fedukhin.edt.mcp.core.internal.http;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Enumeration;

/** Проверка Origin для локальных браузерных клиентов. Имена из запроса не разрешаются через DNS. */
final class LocalOrigin {

    private LocalOrigin() { }

    static boolean allows(Enumeration<String> origins) {
        if (origins == null || !origins.hasMoreElements()) return true;
        String value = origins.nextElement();
        if (origins.hasMoreElements() || value == null) return false;
        try {
            URI origin = URI.create(value);
            return ("http".equalsIgnoreCase(origin.getScheme()) || "https".equalsIgnoreCase(origin.getScheme()))
                    && origin.getRawUserInfo() == null && "".equals(origin.getRawPath())
                    && origin.getRawQuery() == null && origin.getRawFragment() == null
                    && origin.getRawAuthority() != null && !origin.getRawAuthority().endsWith(":")
                    && origin.getPort() <= 65535 && isLoopback(origin.getHost());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static boolean isLoopback(String host) {
        if ("localhost".equalsIgnoreCase(host)) return true;
        if (host == null) return false;
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (!host.matches("127([.][0-9]{1,3}){3}") && !(host.contains(":") && host.matches("[0-9a-fA-F:]+"))) {
            return false;
        }
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
