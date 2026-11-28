package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.MdFqnResolver;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectRegistry;

public class MdFqnResolverTest {
    @Test public void allKinds_folders() throws Exception {
        var expected = Map.ofEntries(
            Map.entry("Catalog","Catalogs"), Map.entry("Document","Documents"), Map.entry("InformationRegister","InformationRegisters"),
            Map.entry("AccumulationRegister","AccumulationRegisters"), Map.entry("Constant","Constants"), Map.entry("Enum","Enums"),
            Map.entry("CommonCommand","CommonCommands"), Map.entry("CommonModule","CommonModules"), Map.entry("Role","Roles"), Map.entry("StyleItem","StyleItems"), Map.entry("Subsystem","Subsystems"),
            Map.entry("DataProcessor","DataProcessors"), Map.entry("Report","Reports"), Map.entry("BusinessProcess","BusinessProcesses"),
            Map.entry("Task","Tasks"), Map.entry("ChartOfAccounts","ChartsOfAccounts"), Map.entry("ChartOfCalculationTypes","ChartsOfCalculationTypes"),
            Map.entry("ChartOfCharacteristicTypes","ChartsOfCharacteristicTypes"), Map.entry("ExchangePlan","ExchangePlans"),
            Map.entry("DocumentJournal","DocumentJournals"), Map.entry("CommonForm","CommonForms"), Map.entry("CommonPicture","CommonPictures"),
            Map.entry("ExternalReport","ExternalReports"), Map.entry("ExternalDataProcessor","ExternalDataProcessors"));
        var registry = new MdObjectRegistry();
        assertEquals(registry.allKinds().size()+2, expected.size());
        for (var entry : expected.entrySet()) {
            var parsed = MdFqnResolver.parse(entry.getKey() + ".Объект");
            assertEquals(entry.getValue(), parsed.folder());
            assertEquals(Path.of("src", entry.getValue(), "Объект", "Объект.mdo"), parsed.mdoPath());
            assertEquals(registry.get(entry.getKey()) == null, parsed.external());
        }
    }

    @Test public void formAndTemplatePaths() throws Exception {
        for (String kind : Set.of("AccountingRegister", "CalculationRegister")) {
            var register = MdFqnResolver.parse(kind + ".ⅣКвартал.Form.Форма");
            assertEquals(Path.of("src", kind + "s", "ⅣКвартал", "Forms", "Форма", "Form.form"), register.formPath());
        }
        assertThrows(ToolException.class, () -> MdFqnResolver.parse("Report.Отчет²"));
        var common = MdFqnResolver.parse("CommonForm.Подбор");
        assertEquals(Path.of("src/CommonForms/Подбор/Form.form"), common.formPath());
        var form = MdFqnResolver.parse("ExternalDataProcessor.Проверка.Form.Главная");
        assertEquals(Path.of("src/ExternalDataProcessors/Проверка/Forms/Главная/Module.bsl"), form.formModulePath());
        var report = MdFqnResolver.report("ExternalReport.Остатки", "Вариант");
        assertEquals(Path.of("src/ExternalReports/Остатки/Templates/Вариант/Template.dcs"), report.dcsPath());
    }

    @Test public void requiresCompleteLocalPathSegments() {
        for (String fqn : Set.of("Bad.X", "Report.", "Report.X.Form.", "Report.X.Attribute.Y",
                "CommonForm.X.Y", "Catalog.X.Form.a/b", "Report.../escape", "Catalog.a:b")) {
            assertThrows(ToolException.class, () -> MdFqnResolver.parse(fqn));
        }
        assertThrows(ToolException.class, () -> MdFqnResolver.report("Report.Остатки", "../Шаблон"));
    }
}
