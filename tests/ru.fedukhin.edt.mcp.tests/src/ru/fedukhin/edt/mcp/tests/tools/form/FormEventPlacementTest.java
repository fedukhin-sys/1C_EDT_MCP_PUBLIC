package ru.fedukhin.edt.mcp.tests.tools.form;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.form.internal.FormEventPlacement;

/**
 * Таблица размещения событий: где EDT держит {@code <handlers>} — на элементе или в его
 * {@code <extInfo>}. Строки сняты с корпуса из 4854 {@code Form.form} (UT-Demo): число — сколько
 * раз событие встретилось в этом узле; одно событие в двух узлах одного вида не встретилось ни
 * разу.
 */
public class FormEventPlacementTest {

    /** Вид, событие, в extInfo ли (по корпусу). По строке на вид элемента и группу событий. */
    private static final Object[][] CORPUS = {
        // Корень: на самом корне (число повторов в корпусе в комментарии не нужно: границы важны)
        {"Form", "OnCreateAtServer", false}, {"Form", "OnOpen", false},
        {"Form", "NotificationProcessing", false}, {"Form", "OnClose", false},
        {"Form", "BeforeClose", false}, {"Form", "FillCheckProcessingAtServer", false},
        {"Form", "ChoiceProcessing", false}, {"Form", "URLProcessing", false},
        {"Form", "NewWriteProcessing", false}, {"Form", "ExternalEvent", false},
        {"Form", "OnReopen", false}, {"Form", "BeforeLoadDataFromSettingsAtServer", false},
        {"Form", "OnLoadDataFromSettingsAtServer", false},
        {"Form", "OnSaveDataInSettingsAtServer", false},
        {"Form", "NavigationProcessing", false}, {"Form", "OnMainServerAvailabilityChange", false},
        {"Form", "URLGetProcessing", false}, {"Form", "URLListGetProcessing", false},
        {"Form", "OnChangeDisplaySettings", false},
        // Корень: в extInfo
        {"Form", "OnReadAtServer", true}, {"Form", "AfterWriteAtServer", true},
        {"Form", "AfterWrite", true}, {"Form", "BeforeWriteAtServer", true},
        {"Form", "BeforeWrite", true}, {"Form", "OnWriteAtServer", true},
        {"Form", "OnLoadUserSettingsAtServer", true}, {"Form", "OnSaveUserSettingsAtServer", true},
        {"Form", "OnLoadVariantAtServer", true}, {"Form", "OnUpdateUserSettingSetAtServer", true},
        {"Form", "BeforeLoadVariantAtServer", true},
        {"Form", "BeforeLoadUserSettingsAtServer", true}, {"Form", "OnSaveVariantAtServer", true},
        // FormField: на элементе только OnChange
        {"FormField", "OnChange", false},
        {"FormField", "StartChoice", true}, {"FormField", "ChoiceProcessing", true},
        {"FormField", "Clearing", true}, {"FormField", "AutoComplete", true},
        {"FormField", "URLProcessing", true}, {"FormField", "Click", true},
        {"FormField", "TextEditEnd", true}, {"FormField", "Opening", true},
        {"FormField", "Creating", true}, {"FormField", "EditTextChange", true},
        {"FormField", "OnClick", true}, {"FormField", "Tuning", true},
        {"FormField", "DetailProcessing", true}, {"FormField", "Selection", true},
        {"FormField", "DocumentComplete", true}, {"FormField", "OnActivate", true},
        {"FormField", "StartListChoice", true}, {"FormField", "AdditionalDetailProcessing", true},
        {"FormField", "OnPeriodOutput", true}, {"FormField", "Drag", true},
        {"FormField", "MultipleValueOpening", true}, {"FormField", "BeforeWrite", true},
        {"FormField", "OnChangeAreaContent", true}, {"FormField", "DragCheck", true},
        {"FormField", "BeforePrint", true},
        // Table: на элементе почти всё, в extInfo четыре события
        {"Table", "Selection", false}, {"Table", "OnActivateRow", false},
        {"Table", "BeforeAddRow", false}, {"Table", "BeforeDeleteRow", false},
        {"Table", "OnStartEdit", false}, {"Table", "OnChange", false},
        {"Table", "BeforeRowChange", false}, {"Table", "AfterDeleteRow", false},
        {"Table", "OnEditEnd", false}, {"Table", "OnActivateCell", false},
        {"Table", "Drag", false}, {"Table", "DragCheck", false}, {"Table", "ValueChoice", false},
        {"Table", "ChoiceProcessing", false}, {"Table", "DragStart", false},
        {"Table", "BeforeEditEnd", false}, {"Table", "BeforeExpand", false},
        {"Table", "DragEnd", false}, {"Table", "BeforeCollapse", false},
        {"Table", "OnActivateField", false}, {"Table", "RefreshRequestProcessing", false},
        {"Table", "NewWriteProcessing", false}, {"Table", "OnCurrentParentChange", false},
        {"Table", "OnGetDataAtServer", true}, {"Table", "OnUpdateUserSettingSetAtServer", true},
        {"Table", "BeforeLoadUserSettingsAtServer", true},
        {"Table", "OnLoadUserSettingsAtServer", true},
        // Decoration и FormGroup: всё в extInfo
        {"Decoration", "Click", true}, {"Decoration", "URLProcessing", true},
        {"Decoration", "Drag", true}, {"Decoration", "DragCheck", true},
        {"FormGroup", "OnCurrentPageChange", true},
        // Прочие виды: на элементе
        {"Button", "Click", false}, {"Addition", "OnChange", false},
    };

    @Test public void matchesCorpusTable() {
        for (Object[] row : CORPUS) {
            String type = (String) row[0];
            String event = (String) row[1];
            boolean expected = (Boolean) row[2];
            assertEquals(type + "/" + event, expected, FormEventPlacement.inExtInfo(type, event));
        }
    }

    @Test public void caseMatters() {
        assertFalse(FormEventPlacement.inExtInfo("Form", "onwriteatserver"));
        assertFalse(FormEventPlacement.inExtInfo("formfield", "StartChoice"));
    }

    @Test public void nullIsOnItem() {
        assertFalse(FormEventPlacement.inExtInfo(null, "OnOpen"));
        assertFalse(FormEventPlacement.inExtInfo("FormField", null));
    }

    @Test public void rootWriteEvents_notInDynamicListOrReportExtInfo() {
        assertTrue(FormEventPlacement.extInfoAccepts("Form", "CatalogFormExtInfo", "OnWriteAtServer"));
        assertTrue(FormEventPlacement.extInfoAccepts("Form", "DocumentFormExtInfo", "AfterWrite"));
        assertFalse(FormEventPlacement.extInfoAccepts("Form", "DynamicListFormExtInfo", "BeforeWrite"));
        assertFalse(FormEventPlacement.extInfoAccepts("Form", "ReportFormExtInfo", "OnWriteAtServer"));
    }

    /** Ключ отчётных событий — вид extInfo, а не имя события. */
    @Test public void rootReportEvents_keyedByExtInfoKind() {
        assertTrue(FormEventPlacement.extInfoAccepts("Form", "ReportFormExtInfo", "OnLoadVariantAtServer"));
        assertFalse(FormEventPlacement.extInfoAccepts("Form", "CatalogFormExtInfo", "OnLoadVariantAtServer"));
        assertFalse(FormEventPlacement.extInfoAccepts("Form", "DynamicListFormExtInfo",
            "OnLoadUserSettingsAtServer"));
        assertTrue(FormEventPlacement.extInfoAccepts("Form", "SettingsComposerFormExtInfo",
            "OnUpdateUserSettingSetAtServer"));
        assertFalse(FormEventPlacement.extInfoAccepts("Form", "SettingsComposerFormExtInfo",
            "OnLoadVariantAtServer"));
    }

    @Test public void tableEvents_onlyDynamicListTableExtInfo() {
        assertTrue(FormEventPlacement.extInfoAccepts("Table", "DynamicListTableExtInfo", "OnGetDataAtServer"));
        assertFalse(FormEventPlacement.extInfoAccepts("Table", "TableExtInfo", "OnGetDataAtServer"));
    }
}
