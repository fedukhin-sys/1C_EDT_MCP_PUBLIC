package ru.fedukhin.edt.mcp.tools.quality.internal;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Единый классификатор EDT-маркеров: отвечает на вопрос «что этот маркер реально блокирует» —
 * деплой в базу и сборку внешней обработки. Чистый класс без обращений к EDT: на входе DTO
 * {@link CheckMarker}, на выходе категория и два решения.
 *
 * <p>Порядок правил:
 * <ol>
 *   <li>признак {@code syntaxError} (не зависит от языка интерфейса и серьёзности);</li>
 *   <li>короткий код проверки {@code Marker.getCheckId()}; сравнение по суффиксу, чтобы префикс
 *       {@code bsl-legacy-} и подобные не ломали таблицу;</li>
 *   <li>вкладчик проверки: {@code com.e1c.v8codestyle.*} никогда не компиляция;</li>
 *   <li>источник маркера ({@code FormValidationChecker}, {@code MdValidationChecker});</li>
 *   <li>запасной путь по тексту сообщения (старые ветки EDT без кода);</li>
 *   <li>если категория осталась {@link MarkerCategory#UNKNOWN} - решение по сырой серьёзности
 *       {@code rawSeverity}.</li>
 * </ol>
 *
 * <p>Подстроки вроде «безопасн» намеренно не используются: «Переменная 'НебезопасныйВызов'
 * не определена» обязана блокировать. Правило неопределённого символа проверяется раньше
 * остальных текстовых.
 */
public final class MarkerClassifier {

    private MarkerClassifier() { }

    /** Категория маркера; {@link #wire()} - имя в JSON. */
    public enum MarkerCategory {
        SYNTAX, COMPILE, CASCADE, UNDEFINED_SYMBOL, ENV_RISK, RUNTIME_RISK, FORM_HANDLER,
        DANGLING_REF, QUERY_SYNTAX, DCS_SCHEMA, MD_FLAGS, MD_ORPHAN, DEPRECATION, SECURITY, PERFORMANCE,
        STYLE, QUALITY, UNKNOWN;

        /** Имя для ответа инструмента: {@code undefined-symbol}. */
        public String wire() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /** Что делать с маркером при операции. */
    public enum Decision { BLOCK, STRONG_WARN, WARN, SKIP }

    /**
     * Итог классификации.
     *
     * @param category категория
     * @param deploy   решение для деплоя в базу
     * @param build    решение для сборки {@code .epf}
     */
    public record Classified(MarkerCategory category, Decision deploy, Decision build) {
        /** Блокирует деплой. */
        public boolean blocksDeploy() {
            return deploy == Decision.BLOCK;
        }

        /** Блокирует сборку {@code .epf}. */
        public boolean blocksBuild() {
            return build == Decision.BLOCK;
        }

        /** Блокирует хотя бы одну из операций: деплой или сборку. */
        public boolean blocksCompile() {
            return blocksDeploy() || blocksBuild();
        }
    }

    private static final String BSL_EDITOR = "BslEditor";
    private static final String FORM_CHECKER = "FormValidationChecker";
    private static final String MD_CHECKER = "MdValidationChecker";

    // --- таблица кодов (BslErrorCode, BslLinkingDiagnosticErrorCodes) ---

    private static final List<String> COMPILE_CODES = List.of(
            "wrong-grammar-order", "method-already-defined", "variable-already-defined",
            "parameter-already-defined", "label-already-defined", "exported-local-variable",
            "break-without-loop", "continue-without-loop", "return-without-method",
            "return-without-expression", "procedure-return-value", "raise-operator-without-expression",
            "wrong-goto-label", "built-in-function-used-in-expression", "invalid-variable-name",
            "illegal-date-format", "wrong-number-literal", "unknown-pragma",
            "one-line-preprocessor-expression", "new-line-before-preprocessor-part",
            "no-context-directive-for-variables", "expected-method-annotation",
            "repeated-annotation-symbol", "duplicate-method-extension-module",
            "unknown-adoptable-method",
            "unknown-operator", "unsupported-operator");
    /** Префиксы: {@code annotation-*}, {@code not-allowed-pragma*} и т.д. */
    private static final List<String> COMPILE_PREFIXES = List.of(
            "not-allowed-pragma", "annotation-", "adoptable-method-", "preprocessor-instruction",
            "await-expression-", "async-methods-");

    private static final List<String> CASCADE_CODES = List.of(
            "only-mehtods-in-module", "only-methods-in-module",
            "expression-preprocessor-line-left", "expression-preprocessor-line-right");

    /**
     * Перехват (&ИзменениеИКонтроль) расходится с текстом базового метода: платформа не блокирует загрузку, а выключает
     * этот перехват, и работает типовой код. Ошибка выполнения, не компиляции; в деплое и сборке — сильное предупреждение.
     */
    private static final List<String> OVERRIDE_MISMATCH_CODES = List.of("method-text-has-differences-base-method");

    /**
     * Живая EDT отдаёт в коде маркера короткий номер (SU241), а не имя: перехват распознаётся и по тексту. Без этого маркер
     * уходит в {@code unknown} с серьёзностью BLOCKER и блокирует деплой (живой повтор 1.28.0).
     */
    private static final Pattern OVERRIDE_MISMATCH_TEXT = Pattern.compile(
            "(?iU)Текст\\s+метода\\s+имеет\\s+отличия\\s+от\\s+базового|method\\s+text\\s+has\\s+differences");

    private static final String OVERRIDE_MISMATCH_NOTE = "при такой разнице платформа выключает этот перехват "
        + "(&ИзменениеИКонтроль), и работает типовой код расширяемого метода";

    private static final List<String> RUNTIME_CODES = List.of(
            "unknown-method-property", "property-not-writable", "property-not-readable",
            "many-actual-parameters", "not-enough-parameters", "procedure-call-as-function",
            "wrong-number-constructor-parameters", "type-not-used-in-operator-new",
            "transfer-object-between-client-server", "environments-method-not-set",
            "global-element-with-the-same-name", "object-not-accessible-concrete-compatiblity-mode",
            "object-not-accessible-concrete-compatibility-mode",
            "record-manager-used-subordinate-recorder");
    private static final List<String> RUNTIME_PREFIXES = List.of("handler-");

    private static final List<String> QUALITY_CODES = List.of(
            "empty-method", "code-never-compiled", "variable-not-initialized",
            "variable-never-initialized", "expression-not-collection", "operator-[]-not-supported",
            "wrong-type-expression", "wrong-string-literal-content");
    private static final List<String> QUALITY_PREFIXES = List.of(
            "unused-", "unreachable-", "assign-form-attribute");

    // --- запасной путь по тексту (ru/en) ---

    private static final Pattern UNDEFINED_TEXT = Pattern.compile(
            "(?iU)не\\s*определ[её]н\\w*|is\\s+not\\s+defined|\\bundefined\\b");
    private static final Pattern DEPRECATED_TEXT = Pattern.compile("(?iU)устарел\\w*|deprecated");
    private static final Pattern SECURITY_TEXT = Pattern.compile(
            "(?iU)безопасного\\s+режима|безопасный\\s+режим|safe\\s+mode");
    private static final Pattern PERFORMANCE_TEXT = Pattern.compile(
            "(?iU)Цикл\\s+содержит|Запрос\\s+в\\s+цикле|query\\s+in\\s+(a\\s+)?loop");
    private static final Pattern STYLE_TEXT = Pattern.compile(
            "(?iU)Возвращаемое\\s+значение|Описание\\s+экспортируемой|недекларируемое\\s+свойство"
            + "|Декларируемое\\s+свойство|не\\s+имеет\\s+определения\\s+типа"
            + "|не\\s+содержит\\s+возвращаемые\\s+типы");
    private static final Pattern RUNTIME_TEXT = Pattern.compile(
            "(?iU)Свойство\\s+объекта\\s+не\\s+обнаружено|Окружение\\s+для\\s+метода\\s+не\\s+установлено");
    private static final Pattern CASCADE_TEXT = Pattern.compile(
            "(?iU)Данный\\s+модуль\\s+может\\s+содержать\\s+только\\s+процедуры\\s+и\\s+функции"
            + "|не\\s+разрешена\\s+(слева|справа)\\s+от\\s+ключевого\\s+слова\\s+препроцессора");
    private static final Pattern SYNTAX_TEXT = Pattern.compile("(?iU)Синтаксическая\\s+ошибка|syntax\\s+error");
    private static final Pattern COMPILE_TEXT = Pattern.compile(
            "(?iU)^Ожидается\\b|Встроенная\\s+функция\\s+может\\s+быть\\s+использована\\s+только"
            + "|с\\s+таким\\s+именем\\s+уже\\s+определена");
    private static final Pattern FORM_HANDLER_TEXT = Pattern.compile(
            "(?iU)обработчик.*(отсутствует|не\\s+найден)|handler.*(not\\s+found|missing|does\\s+not\\s+exist)");
    private static final Pattern DANGLING_TEXT = Pattern.compile("(?iU)потерянн\\w*\\s+ссылк|dangling");
    private static final Pattern MD_FLAGS_TEXT = Pattern.compile(
            "(?iU)некорректные\\s+настройки|incorrect\\s+settings|invalid\\s+settings");
    private static final Pattern MD_ORPHAN_TEXT = Pattern.compile("(?iU)orphan|не\\s+найден\\w*\\s+объект|uuid");
    private static final Pattern QUERY_TEXT = Pattern.compile(
            "(?iU)Недопустимая\\s+лексема|Синтаксическая\\s+ошибка|syntax\\s+error|ошибк\\w*\\s+в\\s+запрос|query\\s+error");
    private static final Pattern ENV_CONTEXT_TEXT = Pattern.compile(
            "(?iU)web|веб|мобильн|mobile|внешнее\\s+соединение|external\\s+connection|обычное\\s+приложение|ordinary");

    /** Классифицирует маркер. */
    public static Classified classify(CheckMarker m) {
        MarkerCategory cat = categoryOf(m);
        Decision deploy = deployDecision(cat, m);
        Decision build = buildDecision(cat, m);
        if (isOverrideMismatch(m)) {
            deploy = Decision.STRONG_WARN;
            build = Decision.STRONG_WARN;
        }
        if (cat == MarkerCategory.UNKNOWN && isFormChecker(m) && isMajorOrHigher(m)) {
            // Нераспознанное замечание проверки форм: сильное предупреждение и в деплое, и в сборке.
            deploy = Decision.STRONG_WARN;
            build = Decision.STRONG_WARN;
        }
        return new Classified(cat, deploy, build);
    }

    /** Пояснение к маркеру для предупреждения деплоя или сборки; {@code null} — пояснять нечего. */
    public static String note(CheckMarker m) {
        return isOverrideMismatch(m) ? OVERRIDE_MISMATCH_NOTE : null;
    }

    private static boolean isOverrideMismatch(CheckMarker m) {
        String code = normalizeCode(m.code());
        return code != null && hasAny(code, OVERRIDE_MISMATCH_CODES)
            || m.message() != null && OVERRIDE_MISMATCH_TEXT.matcher(m.message()).find();
    }

    // ------------------------------------------------------------------ категория

    private static MarkerCategory categoryOf(CheckMarker m) {
        String message = m.message() == null ? "" : m.message();
        if (m.syntaxError()) return MarkerCategory.SYNTAX;
        if (isOverrideMismatch(m)) return MarkerCategory.RUNTIME_RISK;

        String code = normalizeCode(m.code());
        // SU24 описывает тип возвращаемого свойства, включая штатный тип Неопределено.
        if ("su24".equals(code) && m.checkId() != null && m.checkId().endsWith(BSL_EDITOR)) return MarkerCategory.STYLE;
        if (code != null) {
            MarkerCategory byCode = byCode(code, message);
            if (byCode != null) return byCode;
        }

        if (isV8CodeStyle(m)) {
            return byV8CodeStyle(code, message);
        }

        String sourceType = m.checkId() == null ? "" : m.checkId();
        if (sourceType.endsWith(FORM_CHECKER)) {
            if (FORM_HANDLER_TEXT.matcher(message).find()) return MarkerCategory.FORM_HANDLER;
        } else if (sourceType.endsWith(MD_CHECKER)) {
            MarkerCategory md = byMdValidation(m, message);
            if (md != null) return md;
        }

        return byText(message);
    }

    private static MarkerCategory byCode(String code, String message) {
        if (code.startsWith("undefined-") || code.contains("-undefined-") || has(code, "type-not-defined")) {
            return undefinedByContext(message);
        }
        if (hasAny(code, COMPILE_CODES) || startsAny(code, COMPILE_PREFIXES)) return MarkerCategory.COMPILE;
        if (hasAny(code, CASCADE_CODES)) return MarkerCategory.CASCADE;
        if (has(code, "object-deprecated")) return MarkerCategory.DEPRECATION;
        if (hasAny(code, RUNTIME_CODES) || hasAny(code, OVERRIDE_MISMATCH_CODES) || startsAny(code, RUNTIME_PREFIXES)) return MarkerCategory.RUNTIME_RISK;
        if (hasAny(code, QUALITY_CODES) || startsAny(code, QUALITY_PREFIXES)) return MarkerCategory.QUALITY;
        return null;
    }

    private static MarkerCategory byV8CodeStyle(String code, String message) {
        if (SECURITY_TEXT.matcher(message).find() || (code != null && (code.contains("safe-mode")
                || code.contains("security")))) return MarkerCategory.SECURITY;
        if (PERFORMANCE_TEXT.matcher(message).find() || (code != null && code.contains("loop"))) {
            return MarkerCategory.PERFORMANCE;
        }
        return MarkerCategory.STYLE;
    }

    private static MarkerCategory byMdValidation(CheckMarker m, String message) {
        String path = m.path() == null ? "" : m.path().toLowerCase(Locale.ROOT);
        if (DANGLING_TEXT.matcher(message).find()) return MarkerCategory.DANGLING_REF;
        if (QUERY_TEXT.matcher(message).find()) return MarkerCategory.QUERY_SYNTAX;
        // Остальное в схеме компоновки (имя варианта, настройки) не текст запроса.
        if (path.endsWith(".dcs")) return MarkerCategory.DCS_SCHEMA;
        if (MD_FLAGS_TEXT.matcher(message).find()) return MarkerCategory.MD_FLAGS;
        if (MD_ORPHAN_TEXT.matcher(message).find()) return MarkerCategory.MD_ORPHAN;
        return null;
    }

    private static MarkerCategory byText(String message) {
        // При отсутствии кода тип «Неопределено» внутри документированного результата тоже допустим.
        if (message.startsWith("Декларируемое свойство ") && message.endsWith(" не возвращается")) {
            return MarkerCategory.STYLE;
        }
        // Неопределённый символ - раньше всего: «НебезопасныйВызов не определена» обязана блокировать.
        if (UNDEFINED_TEXT.matcher(message).find()) return undefinedByContext(message);
        if (DEPRECATED_TEXT.matcher(message).find()) return MarkerCategory.DEPRECATION;
        if (SECURITY_TEXT.matcher(message).find()) return MarkerCategory.SECURITY;
        if (PERFORMANCE_TEXT.matcher(message).find()) return MarkerCategory.PERFORMANCE;
        if (STYLE_TEXT.matcher(message).find()) return MarkerCategory.STYLE;
        if (RUNTIME_TEXT.matcher(message).find()) return MarkerCategory.RUNTIME_RISK;
        if (CASCADE_TEXT.matcher(message).find()) return MarkerCategory.CASCADE;
        if (SYNTAX_TEXT.matcher(message).find()) return MarkerCategory.SYNTAX;
        if (COMPILE_TEXT.matcher(message).find()) return MarkerCategory.COMPILE;
        return MarkerCategory.UNKNOWN;
    }

    /**
     * Неопределённый символ: контексты в суффиксе {@code [..]}. Если все контексты - Web,
     * мобильный, внешнее соединение, обычное приложение, это риск окружения; иначе (есть
     * серверный/тонкий/управляемый или суффикса нет или он не разобран) - блокирующая ошибка.
     */
    private static MarkerCategory undefinedByContext(String message) {
        String[] ctx = contextsOf(message);
        if (ctx != null && onlyEnvContexts(ctx)) return MarkerCategory.ENV_RISK;
        return MarkerCategory.UNDEFINED_SYMBOL;
    }

    private static String[] contextsOf(String message) {
        int close = message.lastIndexOf(']');
        if (close < 0) return null;
        int open = message.lastIndexOf('[', close);
        if (open < 0) return null;
        String inner = message.substring(open + 1, close).trim();
        if (inner.isEmpty()) return null;
        return inner.split(",");
    }

    private static boolean onlyEnvContexts(String[] contexts) {
        for (String c : contexts) {
            if (!ENV_CONTEXT_TEXT.matcher(c).find()) return false;
        }
        return true;
    }

    private static boolean isFormChecker(CheckMarker m) {
        return m.checkId() != null && m.checkId().endsWith(FORM_CHECKER);
    }

    private static boolean isMajorOrHigher(CheckMarker m) {
        return switch (effectiveRaw(m)) {
            case "ERRORS", "BLOCKER", "CRITICAL", "MAJOR" -> true;
            default -> false;
        };
    }

    private static boolean isV8CodeStyle(CheckMarker m) {
        String id = m.checkId() == null ? "" : m.checkId();
        return "v8codestyle".equals(m.source()) || id.contains("v8codestyle");
    }

    // ------------------------------------------------------------------ решения

    private static Decision deployDecision(MarkerCategory c, CheckMarker m) {
        return switch (c) {
            case SYNTAX, COMPILE, CASCADE, UNDEFINED_SYMBOL -> Decision.BLOCK;
            case RUNTIME_RISK, FORM_HANDLER, QUERY_SYNTAX, DCS_SCHEMA -> Decision.STRONG_WARN;
            case DANGLING_REF -> isConfigurationRoot(m.path()) ? Decision.BLOCK : Decision.STRONG_WARN;
            case ENV_RISK, MD_FLAGS, MD_ORPHAN, DEPRECATION, SECURITY, PERFORMANCE, STYLE -> Decision.WARN;
            case QUALITY -> Decision.SKIP;
            case UNKNOWN -> switch (effectiveRaw(m)) {
                case "ERRORS", "BLOCKER", "CRITICAL" -> Decision.BLOCK;
                case "MAJOR" -> Decision.STRONG_WARN;
                case "MINOR" -> Decision.WARN;
                default -> Decision.SKIP;
            };
        };
    }

    private static Decision buildDecision(MarkerCategory c, CheckMarker m) {
        return switch (c) {
            case SYNTAX, COMPILE, CASCADE, UNDEFINED_SYMBOL, FORM_HANDLER -> Decision.BLOCK;
            case QUERY_SYNTAX, DCS_SCHEMA -> Decision.STRONG_WARN;
            case RUNTIME_RISK, ENV_RISK, DANGLING_REF, MD_FLAGS, MD_ORPHAN, DEPRECATION, SECURITY,
                 PERFORMANCE, STYLE -> Decision.WARN;
            case QUALITY -> Decision.SKIP;
            case UNKNOWN -> {
                boolean bsl = m.checkId() != null && m.checkId().endsWith(BSL_EDITOR);
                yield switch (effectiveRaw(m)) {
                    case "ERRORS", "BLOCKER", "CRITICAL" -> bsl ? Decision.BLOCK : Decision.STRONG_WARN;
                    case "MAJOR" -> bsl ? Decision.BLOCK : Decision.WARN;
                    case "MINOR" -> Decision.WARN;
                    default -> Decision.SKIP;
                };
            }
        };
    }

    /** Сырая серьёзность; для старых DTO без неё - из сведённой error/warning/info. */
    private static String effectiveRaw(CheckMarker m) {
        if (m.rawSeverity() != null && !m.rawSeverity().isBlank()) {
            return m.rawSeverity().trim().toUpperCase(Locale.ROOT);
        }
        String s = m.severity() == null ? "" : m.severity();
        return switch (s) {
            case "error" -> "MAJOR";
            case "warning" -> "MINOR";
            default -> "TRIVIAL";
        };
    }

    private static boolean isConfigurationRoot(String path) {
        if (path == null) return false;
        String p = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        return p.equals("configuration.mdo") || p.endsWith("/configuration.mdo");
    }

    // ------------------------------------------------------------------ коды

    /** Нижний регистр без пробелов; {@code null} для пустого. */
    private static String normalizeCode(String code) {
        if (code == null) return null;
        String c = code.trim().toLowerCase(Locale.ROOT);
        return c.isEmpty() ? null : c;
    }

    /** Совпадение по суффиксу: {@code bsl-legacy-undefined-variable} ~ {@code undefined-variable}. */
    private static boolean has(String code, String key) {
        return code.equals(key) || code.endsWith("-" + key);
    }

    private static boolean hasAny(String code, List<String> keys) {
        for (String k : keys) if (has(code, k)) return true;
        return false;
    }

    private static boolean startsAny(String code, List<String> prefixes) {
        for (String p : prefixes) {
            if (code.startsWith(p) || code.contains("-" + p)) return true;
        }
        return false;
    }
}
