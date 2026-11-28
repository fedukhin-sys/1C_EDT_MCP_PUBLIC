package ru.fedukhin.edt.mcp.tools.form.internal;

import java.util.Set;

/**
 * Где EDT держит {@code <handlers>} события: на самом элементе (корне формы) или внутри его
 * {@code <extInfo>}. Таблица снята с корпуса из 4854 {@code Form.form} (UT-Demo): одно событие
 * в двух узлах одного вида элемента не встретилось ни разу, поэтому ключ — вид элемента и имя
 * события, регистр значим.
 *
 * <p>Обработчик, записанный не в тот узел, EDT не показывает на форме и не вызывает в клиенте
 * (на диске он выглядит как обычный {@code <handlers>}).
 */
public final class FormEventPlacement {

    /** Вид «элемента» для корня формы: у него нет {@code xsi:type} элемента. */
    public static final String ROOT = "Form";

    /** События записи и чтения: в {@code extInfo} формы объекта (справочник, документ, регистр...). */
    private static final Set<String> ROOT_WRITE = Set.of(
        "OnReadAtServer", "BeforeWrite", "BeforeWriteAtServer", "OnWriteAtServer",
        "AfterWrite", "AfterWriteAtServer");

    /**
     * События настроек и вариантов отчёта: в {@code extInfo} формы отчёта. Последние три в корпусе
     * встречаются только в {@code extInfo} (4, 3 и 2 раза), на корне формы — ни разу.
     */
    private static final Set<String> ROOT_SETTINGS = Set.of(
        "OnLoadUserSettingsAtServer", "OnSaveUserSettingsAtServer", "OnLoadVariantAtServer",
        "OnUpdateUserSettingSetAtServer", "BeforeLoadVariantAtServer",
        "BeforeLoadUserSettingsAtServer", "OnSaveVariantAtServer");

    private static final Set<String> TABLE = Set.of(
        "OnGetDataAtServer", "OnUpdateUserSettingSetAtServer",
        "BeforeLoadUserSettingsAtServer", "OnLoadUserSettingsAtServer");

    /** Виды {@code extInfo} формы, у которых нет событий записи (в корпусе их там нет ни разу). */
    private static final Set<String> NO_WRITE_KINDS = Set.of(
        "DynamicListFormExtInfo", "ReportFormExtInfo", "SettingsComposerFormExtInfo");

    private static final String REPORT_KIND = "ReportFormExtInfo";
    private static final String SETTINGS_COMPOSER_KIND = "SettingsComposerFormExtInfo";
    private static final String TABLE_KIND = "DynamicListTableExtInfo";

    private FormEventPlacement() {}

    /**
     * {@code true} — {@code <handlers>} события лежит внутри {@code <extInfo>} элемента,
     * {@code false} — на самом элементе. {@code itemType} — локальное имя {@code xsi:type}
     * ({@code FormField}, {@code Table}, {@code Decoration}, {@code FormGroup}, ...) либо
     * {@link #ROOT}.
     */
    public static boolean inExtInfo(String itemType, String event) {
        if (itemType == null || event == null) return false;
        switch (itemType) {
            case ROOT:
                return ROOT_WRITE.contains(event) || ROOT_SETTINGS.contains(event);
            case "FormField":
                return !"OnChange".equals(event);
            case "Table":
                return TABLE.contains(event);
            case "Decoration":
            case "FormGroup":
                return true;
            default:
                return false;
        }
    }

    /**
     * Может ли {@code extInfo} данного вида хранить событие. Для корня ключ — вид {@code extInfo}
     * формы, а не имя события: события записи в корпусе есть только у форм объектов, события
     * отчёта — только у {@code ReportFormExtInfo} ({@code OnUpdateUserSettingSetAtServer} ещё и
     * у {@code SettingsComposerFormExtInfo}); пустой {@code DynamicListFormExtInfo} их не имеет.
     * Для таблицы — только {@code DynamicListTableExtInfo}. Остальным видам ограничение не
     * известно, и они принимают любое событие своей группы.
     */
    public static boolean extInfoAccepts(String itemType, String extInfoKind, String event) {
        if (ROOT.equals(itemType)) {
            if (ROOT_WRITE.contains(event)) return !NO_WRITE_KINDS.contains(extInfoKind);
            if (ROOT_SETTINGS.contains(event)) {
                return REPORT_KIND.equals(extInfoKind)
                    || ("OnUpdateUserSettingSetAtServer".equals(event)
                        && SETTINGS_COMPOSER_KIND.equals(extInfoKind));
            }
            return false;
        }
        if ("Table".equals(itemType)) return TABLE_KIND.equals(extInfoKind);
        return true;
    }
}
