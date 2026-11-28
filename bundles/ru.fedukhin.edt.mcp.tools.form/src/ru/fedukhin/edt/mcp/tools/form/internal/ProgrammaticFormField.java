package ru.fedukhin.edt.mcp.tools.form.internal;

import java.util.regex.Pattern;
import ru.fedukhin.edt.mcp.core.api.BslMethodInsertion;
import ru.fedukhin.edt.mcp.core.api.ToolException;

/** Код поля и привязка После. Существующий обработчик продолжает получать оба параметра события. */
final class ProgrammaticFormField {
    private static final String EVENT = "OnCreateAtServer";
    private static final String BASE = "МСРПриСозданииНаСервереПосле";
    private static final String ANCHOR = "\t// Поля, созданные add_form_field.";
    private static final Pattern NAME = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_]*");
    private static final Pattern END = Pattern.compile("(?imU)^\\h*(КонецПроцедуры|EndProcedure)\\b");
    record Plan(String handler, String module) { }

    static Plan plan(String source, String previous, FormFileEditor.FieldSpec spec, String kind) throws ToolException {
        if (!NAME.matcher(spec.name()).matches() || previous != null && !NAME.matcher(previous).matches()) {
            throw new ToolException("Недопустимое имя поля или обработчика");
        }
        String eol = BslMethodInsertion.detectEol(source);
        String name = quote(spec.name());
        String guard = "\tЕсли Элементы.Найти(" + name + ") = Неопределено Тогда";
        String target = "Элементы[" + name + "]";
        StringBuilder code = new StringBuilder(guard).append(eol)
                .append("\t\tЭлементы.Добавить(").append(name).append(", Тип(\"ПолеФормы\")");
        if (spec.parentPath() != null && !spec.parentPath().isEmpty()) {
            String parent = spec.parentPath().substring(spec.parentPath().lastIndexOf('/') + 1);
            code.append(", Элементы[").append(quote(parent)).append("]");
        }
        code.append(");").append(eol).append("\t\t").append(target).append(".Вид = ВидПоляФормы.")
                .append("CheckBoxField".equals(kind) ? "ПолеФлажка" : "ПолеВвода").append(";").append(eol);
        code.append("\t\t").append(target).append(".ПутьКДанным = ").append(quote(spec.dataPath())).append(";").append(eol);
        if (spec.titleRu() != null) {
            code.append("\t\t").append(target).append(".Заголовок = ").append(quote(spec.titleRu())).append(";").append(eol);
        }
        code.append("\tКонецЕсли;").append(eol);
        if (previous != null) {
            var proc = declaration(previous).matcher(source);
            if (proc.find()) {
                var end = END.matcher(source);
                if (!end.find(proc.end())) throw new ToolException("Не найден конец процедуры " + previous);
                int anchor = source.indexOf(ANCHOR + eol, proc.end());
                if (anchor >= 0 && anchor < end.start()) {
                    String body = source.substring(proc.end(), end.start());
                    if (body.contains(code)) return new Plan(previous, source);
                    if (Pattern.compile(Pattern.quote(guard), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(body).find()) throw new ToolException("В обработчике уже создаётся другое поле с именем " + spec.name());
                    return new Plan(previous, source.substring(0, anchor) + code + source.substring(anchor));
                }
            } else {
                throw new ToolException("В модуле заимствованной формы отсутствует процедура " + previous);
            }
        }
        String handler = BASE;
        for (int i = 2; declaration(handler).matcher(source).find(); i++) handler = BASE + i;
        String priorCall = previous == null ? "" : "\t" + previous + "(Отказ, СтандартнаяОбработка);" + eol;
        String stub = FormHandlerStubFactory.stub(EVENT, handler).replace("\n", eol)
                .replace("\t// TODO: implement" + eol, priorCall + code + ANCHOR + eol);
        return new Plan(handler, BslMethodInsertion.insertMethod(source, stub, eol, null));
    }

    private static Pattern declaration(String name) {
        return Pattern.compile("(?imU)^[\\h\\uFEFF]*(?:(?:Асинх|Async)\\h+)?(?:Процедура|Procedure|Функция|Function)\\h+"
                + Pattern.quote(name) + "\\h*\\(");
    }

    private static String quote(String text) {
        return "\"" + text.replace("\"", "\"\"").replace("\r", "\" + Символы.ВК + \"")
                .replace("\n", "\" + Символы.ПС + \"") + "\"";
    }

    private ProgrammaticFormField() { }
}
