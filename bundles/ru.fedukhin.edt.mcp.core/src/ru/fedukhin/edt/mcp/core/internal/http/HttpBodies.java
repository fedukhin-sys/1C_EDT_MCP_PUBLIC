package ru.fedukhin.edt.mcp.core.internal.http;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Чтение тела POST и читаемые JSON-RPC ответы транспорта (без сериализованных исключений). */
public final class HttpBodies {

    /** Типовой модуль бывает больше 4 МиБ, поэтому предел 64 МиБ. */
    public static final long MAX_BODY_BYTES = 64L * 1024 * 1024;

    /** Тело синтетического уведомления: у него нет {@code id}, ответа SDK не шлёт. */
    public static final byte[] SYNTHETIC_INITIALIZED =
        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}".getBytes(StandardCharsets.UTF_8);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpBodies() {}

    public static final class TooLargeException extends IOException {
        private static final long serialVersionUID = 1L;
        TooLargeException(long max) { super("тело запроса больше " + max + " байт"); }
    }

    /** Читает не больше {@code max} байт; лишний байт даёт {@link TooLargeException}. */
    public static byte[] read(InputStream in, long max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > max) throw new TooLargeException(max);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Кодировка из {@code charset=}; без заголовка, при {@code text/plain} и мусоре, UTF-8. */
    public static Charset charsetOf(String contentType) {
        if (contentType == null) return StandardCharsets.UTF_8;
        for (String part : contentType.split(";")) {
            String p = part.trim();
            if (p.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                String name = p.substring("charset=".length()).trim().replace("\"", "");
                try {
                    return Charset.forName(name);
                } catch (RuntimeException e) {
                    return StandardCharsets.UTF_8;
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    /** Битый или пустой JSON: 400 / -32700. */
    public static final class ParseException extends IOException {
        private static final long serialVersionUID = 1L;
        ParseException(String m) { super(m); }
    }

    /** Сработали ограничения разбора Jackson (глубина, длина): это не «битый JSON». */
    public static final class LimitsException extends IOException {
        private static final long serialVersionUID = 1L;
        LimitsException(String m) { super(m); }
    }

    /**
     * Разобранное сообщение: {@code method} (или null), {@code idJson} (готовый JSON-литерал
     * или {@code "null"}), {@code rpc} (объект с {@code method}, {@code result} или {@code error}).
     */
    public static final class Parsed {
        public final String method;
        public final String idJson;
        public final boolean rpc;
        /** Причина отказа -32602 для {@code tools/call} с битыми params; {@code null}, когда всё верно. */
        public final String invalidParams;

        Parsed(String method, String idJson, boolean rpc, String invalidParams) {
            this.method = method;
            this.idJson = idJson;
            this.rpc = rpc;
            this.invalidParams = invalidParams;
        }
    }

    /**
     * Один потоковый проход: {@code method} и {@code id} верхнего уровня, без построения дерева
     * (тело бывает до 64 МиБ). Пустое или битое тело даёт {@link ParseException},
     * превышение ограничений Jackson даёт {@link LimitsException}.
     */
    public static Parsed parse(String json) throws IOException {
        if (json == null || json.isBlank()) throw new ParseException("пустое тело");
        try (JsonParser p = MAPPER.getFactory().createParser(json)) {
            JsonToken t = p.nextToken();
            if (t == null) throw new ParseException("пустое тело");
            if (t != JsonToken.START_OBJECT) {
                p.skipChildren();
                return new Parsed(null, "null", false, null);
            }
            String method = null;
            String idJson = "null";
            boolean hasMethod = false;
            boolean hasResult = false;
            boolean hasParams = false;
            JsonToken paramsToken = null;
            JsonToken nameToken = null;
            JsonToken argumentsToken = null;
            while ((t = p.nextToken()) == JsonToken.FIELD_NAME) {
                String name = p.currentName();
                JsonToken v = p.nextToken();
                if ("method".equals(name)) {
                    hasMethod = true;
                    if (v == JsonToken.VALUE_STRING) method = p.getText();
                } else if ("id".equals(name)) {
                    if (v == JsonToken.VALUE_STRING) idJson = MAPPER.writeValueAsString(p.getText());
                    else if (v == JsonToken.VALUE_NUMBER_INT || v == JsonToken.VALUE_NUMBER_FLOAT) idJson = p.getText();
                } else if ("result".equals(name) || "error".equals(name)) {
                    hasResult = true;
                } else if ("params".equals(name)) {
                    hasParams = true;
                    paramsToken = v;
                    if (v == JsonToken.START_OBJECT) {
                        // только маркеры name и arguments на первом уровне params; вложенное пропускается
                        nameToken = null;
                        argumentsToken = null;
                        JsonToken f;
                        while ((f = p.nextToken()) == JsonToken.FIELD_NAME) {
                            String inner = p.currentName();
                            JsonToken iv = p.nextToken();
                            if ("name".equals(inner)) nameToken = iv;
                            else if ("arguments".equals(inner)) argumentsToken = iv;
                            p.skipChildren();
                        }
                        if (f != JsonToken.END_OBJECT) throw new ParseException("объект не закрыт");
                        continue;
                    }
                }
                p.skipChildren();
            }
            if (t != JsonToken.END_OBJECT) throw new ParseException("объект не закрыт");
            String invalid = null;
            if ("tools/call".equals(method)) {
                if (!hasParams) invalid = "tools/call требует params";
                else if (paramsToken != JsonToken.START_OBJECT) invalid = "params должен быть объектом";
                else if (nameToken != JsonToken.VALUE_STRING) invalid = "params.name обязателен и должен быть строкой";
                else if (argumentsToken != null && argumentsToken != JsonToken.START_OBJECT
                    && argumentsToken != JsonToken.VALUE_NULL) invalid = "params.arguments должен быть объектом";
            }
            return new Parsed(method, idJson, hasMethod || hasResult, invalid);
        } catch (StreamConstraintsException e) {
            throw new LimitsException("превышены ограничения разбора: " + e.getOriginalMessage());
        } catch (JsonProcessingException e) {
            // парсер оборачивает нарушение StreamReadConstraints в обычный JsonParseException
            String m = e.getOriginalMessage();
            if (m != null && m.contains("StreamReadConstraints")) {
                throw new LimitsException("превышены ограничения разбора: " + m);
            }
            throw new ParseException(m);
        }
    }

    public static String errorJson(int code, String message) {
        return errorJson(code, message, "null");
    }

    /** {@code idJson} — готовый JSON-литерал id запроса; {@code "null"}, когда id неизвестен. */
    public static String errorJson(int code, String message, String idJson) {
        try {
            return "{\"jsonrpc\":\"2.0\",\"id\":" + (idJson == null ? "null" : idJson)
                + ",\"error\":{\"code\":" + code + ",\"message\":" + MAPPER.writeValueAsString(message) + "}}";
        } catch (IOException e) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":" + code + ",\"message\":\"error\"}}";
        }
    }

    /** Код JSON-RPC для статуса HTTP, когда причина известна только по статусу. */
    public static int rpcCodeFor(int status) {
        if (status == 404) return -32001;
        if (status >= 500) return -32603;
        return -32600;
    }

    public static String messageFor(int status) {
        switch (status) {
            case 400: return "Invalid request";
            case 401: return "Unauthorized: missing or invalid Bearer token";
            case 404: return "Session not found: reconnect to /mcp/sse";
            case 413: return "Request body too large";
            case 503: return "Secure storage is not ready: retry in a minute";
            default: return status >= 500 ? "Internal error" : "Request rejected";
        }
    }

    /** Пишет читаемую JSON-RPC ошибку и ставит статус; сообщение берётся только отсюда. */
    public static void writeError(HttpServletResponse resp, int status, int code, String message)
            throws IOException {
        writeError(resp, status, code, message, "null");
    }

    public static void writeError(HttpServletResponse resp, int status, int code, String message, String idJson)
            throws IOException {
        resp.resetBuffer();
        resp.setStatus(status);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        byte[] body = errorJson(code, message, idJson).getBytes(StandardCharsets.UTF_8);
        resp.setContentLength(body.length);
        resp.getOutputStream().write(body);
        resp.getOutputStream().flush();
    }
}
