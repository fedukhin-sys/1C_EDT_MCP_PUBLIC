package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.MetadataReferences;

public class MetadataReferencesTest {
    @Test public void managerScanMatchesBothLanguagesAndOnlyFullIdentifiers() {
        var query = Pattern.compile(MetadataReferences.managerPattern("Catalog.Товары"),
            Pattern.UNICODE_CHARACTER_CLASS | Pattern.CASE_INSENSITIVE);
        assertTrue(query.matcher("Справочники.Товары.НайтиПоКоду").find());
        assertTrue(query.matcher("catalogs . ТОВАРЫ").find());
        assertFalse(query.matcher("Справочники.ТоварыПоставщика").find());
        assertFalse(query.matcher("ВсеСправочники.Товары").find());
        assertFalse(query.matcher("Структура.Справочники.Товары").find());
    }
    @Test public void excludedKindsDoNotStartTextScan() {
        for (String kind : List.of("Role","Subsystem","FunctionalOption","CommonPicture"))
            assertNull(MetadataReferences.managerPattern(kind + ".Товары"));
    }
}
