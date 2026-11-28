package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRights;
import ru.fedukhin.edt.mcp.tools.md.internal.RoleRights.Grant;

/** T79/T55: набор прав разрешается целиком до первой записи; неизвестное право или условие - отказ. */
public class RoleRightsTest {

    private static Map<String, Object> entry(Object object, Object rights, Object conditions) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("object", object);
        m.put("rights", rights);
        if (conditions != null) {
            m.put("conditions", conditions);
        }
        return m;
    }

    private static List<Grant> parse(Object arg) throws ToolException {
        return RoleRights.parse(arg, fqn -> !fqn.endsWith(".Missing"));
    }

    private static void refused(Object arg, String... fragments) {
        try {
            parse(arg);
            fail("ожидался отказ");
        } catch (ToolException e) {
            for (String fragment : fragments) {
                assertTrue(e.getMessage(), e.getMessage().contains(fragment));
            }
        }
    }

    @Test
    public void validEntry_isParsed() throws Exception {
        List<Grant> grants = parse(List.of(entry("Catalog.Goods", List.of("Read", "Update"),
            Map.of("Read", "ГДЕ Истина"))));
        assertEquals(1, grants.size());
        assertEquals(List.of("Read", "Update"), grants.get(0).rights());
        assertEquals(Map.of("Read", "ГДЕ Истина"), grants.get(0).conditions());
    }

    @Test
    public void unknownRight_refused() {
        refused(List.of(entry("Catalog.Goods", List.of("Read", "Fly"), null)), "Fly", "Catalog.Goods");
    }

    @Test
    public void rightOfAnotherKind_refused() {
        refused(List.of(entry("InformationRegister.Prices", List.of("Insert"), null)), "Insert");
    }

    @Test
    public void unsupportedKind_refused() {
        refused(List.of(entry("CommonModule.Helper", List.of("Use"), null)), "CommonModule");
    }

    @Test
    public void missingObject_refused() {
        refused(List.of(entry("Catalog.Missing", List.of("Read"), null)), "Catalog.Missing");
    }

    @Test
    public void badObjectName_refused() {
        refused(List.of(entry("Goods", List.of("Read"), null)), "Вид.Имя");
        refused(List.of(entry("Catalog.Goods.Attribute.X", List.of("Read"), null)), "Вид.Имя");
    }

    @Test
    public void conditionOnRightWithoutRls_refused() {
        refused(List.of(entry("Catalog.Goods", List.of("View"), Map.of("View", "ГДЕ Истина"))), "View", "RLS");
    }

    @Test
    public void conditionForRightNotGranted_refused() {
        refused(List.of(entry("Catalog.Goods", List.of("Read"), Map.of("Update", "ГДЕ Истина"))), "Update");
    }

    @Test
    public void blankCondition_refused() {
        refused(List.of(entry("Catalog.Goods", List.of("Read"), Map.of("Read", "  "))), "Read", "RLS");
    }

    @Test
    public void duplicateObjectOrRight_refused() {
        refused(List.of(entry("Catalog.Goods", List.of("Read"), null), entry("Catalog.Goods", List.of("Update"), null)),
            "дважды");
        refused(List.of(entry("Catalog.Goods", List.of("Read", "Read"), null)), "дважды");
    }

    @Test
    public void unknownField_andShapes_refused() {
        refused(List.of(Map.of("object", "Catalog.Goods", "rights", List.of("Read"), "value", false)), "value");
        refused("Read", "спис");
        refused(List.of(), "спис");
        refused(List.of(entry("Catalog.Goods", List.of(), null)), "rights");
    }

    @Test
    public void minimalXml_hasThreeFalseFlags() {
        String xml = RoleRights.minimalXml();
        assertTrue(xml, xml.contains("<Rights xmlns=\"http://v8.1c.ru/8.2/roles\""));
        assertTrue(xml, xml.contains("<setForNewObjects>false</setForNewObjects>"));
        assertTrue(xml, xml.contains("<setForAttributesByDefault>false</setForAttributesByDefault>"));
        assertTrue(xml, xml.contains("<independentRightsOfChildObjects>false</independentRightsOfChildObjects>"));
    }

    @Test
    public void xml_roundTripCountsAndEscapes() throws Exception {
        List<Grant> grants = parse(List.of(
            entry("Catalog.Goods", List.of("Read", "Update"), Map.of("Read", "Сумма < 5 И Имя = \"&\"")),
            entry("Subsystem.Sales", List.of("View"), null)));
        String xml = RoleRights.toXml(grants);
        assertTrue(xml, xml.contains("Сумма &lt; 5 И Имя = \"&amp;\""));
        RoleRights.Counts counts = RoleRights.count(RoleRights.bytes(xml));
        assertEquals(new RoleRights.Counts(2, 3, 1), counts);
        assertEquals(counts, RoleRights.expected(grants));
    }

    @Test
    public void count_notRights_refused() {
        try {
            RoleRights.count(RoleRights.bytes("<other/>"));
            fail("корень не Rights");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Rights"));
        }
    }

    @Test
    public void enumKind_refusedWithNamedReason() {
        refused(List.of(entry("Enum.Kinds", List.of("View"), null)), "Enum", "не подтверждён");
    }

    @Test
    public void unsupportedKind_saysNotSupportedNotClassWithoutRights() {
        try {
            parse(List.of(entry("CommonModule.Helper", List.of("Use"), null)));
            fail("ожидался отказ");
        } catch (ToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("не поддержан"));
            assertTrue(e.getMessage(), !e.getMessage().contains("классу без прав"));
        }
    }

    @Test
    public void controlCharacterInCondition_refused() {
        refused(List.of(entry("Catalog.Goods", List.of("Read"), Map.of("Read", "ГДЕ\u0001Истина"))), "недопустимый символ");
    }
}
