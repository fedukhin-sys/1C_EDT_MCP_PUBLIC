package ru.fedukhin.edt.mcp.tools.tests.internal;

import jakarta.inject.Singleton;
import ru.fedukhin.edt.mcp.core.api.BslMethodInsertion;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.tools.tests.internal.XUnitTemplates.Language;

/**
 * Дописывает тестовый метод xUnitFor1C в текст модуля и регистрирует его в
 * {@code ИсполняемыеСценарии}/{@code ExecutableScenarios}.
 *
 * <p>Правила (регрессии 2026-10-08):
 * <ul>
 * <li>имя метода получает префикс {@code Тест_}/{@code Test_} ровно один раз; под тем же именем
 *     идут строка регистрации и {@link AppendResult#fqn} — иначе {@code run_test_method} по
 *     {@code fqn} из ответа падал «Метод объекта не обнаружен»;</li>
 * <li>метод всегда {@code Экспорт}/{@code Export}, {@code КонецПроцедуры} — на своей строке;</li>
 * <li>метод вставляется внутрь области {@code ПрограммныйИнтерфейс}/{@code Public} перед её
 *     {@code #КонецОбласти}; нет такой области — перед первым {@code #КонецОбласти} вне тел
 *     методов; нет областей — в конец модуля. До и после метода — пустая строка;</li>
 * <li>переводы строк — как в файле (CRLF или LF, по большинству), BOM сохраняется.</li>
 * </ul>
 */
@Singleton
public class BslTestMethodAppender {

    private static final String BOM = String.valueOf((char) 0xFEFF);

    private static final Pattern RU_END_PROC = Pattern.compile(
            "(?isU)Процедура\\s+ИсполняемыеСценарии\\s*\\(.*?\\)\\s*Экспорт\\s*\\r?\\n(.*?)(КонецПроцедуры)");
    private static final Pattern EN_END_PROC = Pattern.compile(
            "(?isU)Procedure\\s+ExecutableScenarios\\s*\\(.*?\\)\\s*Export\\s*\\r?\\n(.*?)(EndProcedure)");

    public static final class AppendResult {
        public final String newText;
        public final boolean alreadyExisted;
        /**
         * Тест реально зарегистрирован в {@code ИсполняемыеСценарии}/{@code ExecutableScenarios}.
         * {@code false}, если в модуле нет этой процедуры (регистрировать негде) — тогда метод
         * в модуле есть, но раннер xUnitFor1C его не запустит.
         */
        public final boolean registered;
        /** Фактическое имя метода в модуле (с префиксом Тест_/Test_ ровно один раз). */
        public final String fqn;
        public AppendResult(String t, boolean e, boolean r, String fqn) {
            this.newText = t; this.alreadyExisted = e; this.registered = r; this.fqn = fqn;
        }
    }

    public AppendResult append(String moduleText, String methodName, Language lang, String userBody) {
        // BOM — не часть текста: с ним первая строка не распознаётся как директива области.
        boolean bom = moduleText.startsWith(BOM);
        String text = bom ? moduleText.substring(BOM.length()) : moduleText;
        String eol = BslMethodInsertion.detectEol(text);
        String fqn = XUnitTemplates.fqn(methodName, lang);

        if (methodExists(text, fqn)) {
            // Идемпотентный повтор: метод есть — но регистрация могла и отсутствовать
            // (например, метод дописан прошлым вызовом в модуль без ИсполняемыеСценарии).
            return new AppendResult(moduleText, true, isRegistered(text, fqn), fqn);
        }

        // Add ДобавитьТест/AddTest to ExecutableScenarios body — insert right before
        // КонецПроцедуры/EndProcedure (group(2)). We splice on absolute offsets
        // instead of String.replace(existing, …): when the body is empty (fresh
        // scaffold), String.replace("", X) would insert X between every character
        // of the surrounding match and corrupt the file.
        Pattern endProc = (lang == Language.RU) ? RU_END_PROC : EN_END_PROC;
        Matcher m = endProc.matcher(text);
        boolean registered = m.find();
        if (registered) {
            String registerLine = (lang == Language.RU)
                ? "\tЮнитТесты.ДобавитьТест(\"" + fqn + "\");" + eol
                : "\tUnitTests.AddTest(\"" + fqn + "\");" + eol;
            int insertAt = m.start(2);
            text = text.substring(0, insertAt) + registerLine + text.substring(insertAt);
        }

        String method = XUnitTemplates.methodBody(fqn, lang, userBody, eol);
        text = BslMethodInsertion.insertMethod(text, method, eol, null);
        return new AppendResult((bom ? BOM : "") + text, false, registered, fqn);
    }

    /** Есть ли в модуле процедура {@code fqn} (регистр имени не важен, как в BSL). */
    private static boolean methodExists(String moduleText, String fqn) {
        return Pattern.compile("(?imU)^\\s*(Процедура|Procedure)\\s+" + Pattern.quote(fqn) + "\\s*\\(")
                .matcher(moduleText).find();
    }

    /** Есть ли в модуле строка регистрации {@code ДобавитьТест("fqn")} / {@code AddTest("fqn")}. */
    private static boolean isRegistered(String moduleText, String fqn) {
        return Pattern.compile("(?iU)(ДобавитьТест|AddTest)\\s*\\(\\s*\"" + Pattern.quote(fqn) + "\"")
                .matcher(moduleText).find();
    }

}
