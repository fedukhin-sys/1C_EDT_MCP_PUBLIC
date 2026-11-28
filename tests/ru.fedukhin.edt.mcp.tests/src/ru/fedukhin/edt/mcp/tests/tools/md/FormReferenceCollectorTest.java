package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;

import java.io.StringReader;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.xml.sax.InputSource;
import ru.fedukhin.edt.mcp.tools.md.internal.FormReferenceCollector;

public class FormReferenceCollectorTest {
    private static FormReferenceCollector.FormRefs collect(String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(
                "<form xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'>" + xml + "</form>")));
        return FormReferenceCollector.collect(doc);
    }

    @Test public void pictures_styles_enumValues() throws Exception {
        var refs = collect("""
                <items><picture>CommonPicture.Доставка</picture><picture>StdPicture.ChooseValue</picture>
                  <backColor><color>Style.Фон</color></backColor><font>Style.Шрифт</font>
                  <presentation><key>ru</key><value>Enum.Тест.EnumValue.Текст</value></presentation>
                  <value xsi:type="core:ReferenceValue"><value>Enum.Доставка.EnumValue.СоСклада</value></value>
                  <value xsi:type="core:ReferenceValue"><value>Enum.Статусы.EmptyRef</value></value>
                  <picture>CommonPicture.Доставка</picture></items>
                """);
        assertEquals(List.of("CommonPicture.Доставка", "StyleItem.Фон", "StyleItem.Шрифт",
                "Enum.Доставка.EnumValue.СоСклада", "Enum.Статусы"), refs.dependencies(style -> true));
    }

    @Test public void builtinStyle_skipped() throws Exception {
        var refs = collect("<font>Style.NormalTextFont</font><color>Style.Выделение</color>");
        assertEquals(List.of("StyleItem.Выделение"), refs.dependencies("Выделение"::equals));
    }
}
