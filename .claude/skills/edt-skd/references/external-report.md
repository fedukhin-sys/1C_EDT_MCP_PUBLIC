# Внешний отчёт (`ExternalReport`, `.erf`) со схемой СКД

Читать, когда схема нужна не в `Report.X` конфигурации или расширения, а во внешнем отчёте проекта внешних объектов.

## Сборка в EDT_MCP 1.38

1. Создайте отчёт через `create_external_object` с `kind=ExternalReport` в проекте внешних объектов.
2. Вызовите `create_data_composition_schema` с `project`, `reportFqn=ExternalReport.ИмяОтчета` и `templateName=ОсновнаяСхемаКомпоновкиДанных`. Полученный макет находится в `src/ExternalReports/ИмяОтчета/Templates/ОсновнаяСхемаКомпоновкиДанных/Template.dcs`.
3. Добавьте запрос, поля и ресурсы инструментами `add_dcs_data_set_query`, `add_dcs_field` и `add_dcs_total_field`. Передавайте ту же пару `reportFqn` и `templateName`. Проверьте ссылку на основную схему в файле отчёта и вариант настроек в макете.
4. Выполните `check_run` и `check_list_markers`, исправьте блокирующие маркеры. Соберите `build_external_object` с `fqn=ExternalReport.ИмяОтчета`, `outPath` и `verify=true`. Для функциональной проверки откройте отчёт в клиенте, запущенном по профилю EDT, и сформируйте штатный вариант.

## Блок `.mdo`

Три типовые настройки ставь у каждого внешнего отчёта на конфигурации с БСП: без них отчёт открывается «голым», не тянет общую форму отчёта, панель настроек и варианты не работают как у типовых.

```xml
<defaultForm>CommonForm.ФормаОтчета</defaultForm>
<mainDataCompositionSchema>ExternalReport.ИмяОтчета.Template.ОсновнаяСхемаКомпоновкиДанных</mainDataCompositionSchema>
<defaultSettingsForm>CommonForm.ФормаНастроекОтчета</defaultSettingsForm>
<variantsStorage>SettingsStorage.ХранилищеВариантовОтчетов</variantsStorage>
<templates uuid="00000000-0000-0000-0000-000000000000">
  <name>ОсновнаяСхемаКомпоновкиДанных</name>
  <synonym>
    <key>ru</key>
    <value>Основная схема компоновки данных</value>
  </synonym>
  <templateType>DataCompositionSchema</templateType>
</templates>
```

## Заготовка `Template.dcs`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<DataCompositionSchema xmlns="http://v8.1c.ru/8.1/data-composition-system/schema" xmlns:dcscom="http://v8.1c.ru/8.1/data-composition-system/common" xmlns:dcscor="http://v8.1c.ru/8.1/data-composition-system/core" xmlns:dcsset="http://v8.1c.ru/8.1/data-composition-system/settings" xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:v8ui="http://v8.1c.ru/8.1/data/ui" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dataSource>
    <name>ИсточникДанных1</name>
    <dataSourceType>Local</dataSourceType>
  </dataSource>
  <dataSet xsi:type="DataSetQuery">
    <name>НаборДанных</name>
    <dataSource>ИсточникДанных1</dataSource>
    <query>ВЫБРАТЬ РАЗРЕШЕННЫЕ Т.Номенклатура КАК Номенклатура, Т.КоличествоОборот КАК Количество ИЗ РегистрНакопления.Продажи.Обороты КАК Т</query>
  </dataSet>
  <totalField>
    <dataPath>Количество</dataPath>
    <expression>Сумма(Количество)</expression>
  </totalField>
  <settingsVariant>
    <dcsset:name>Основной</dcsset:name>
    <dcsset:presentation xsi:type="v8:LocalStringType">
      <v8:item>
        <v8:lang>ru</v8:lang>
        <v8:content>Основной</v8:content>
      </v8:item>
    </dcsset:presentation>
    <dcsset:settings xmlns:style="http://v8.1c.ru/8.1/data/ui/style" xmlns:sys="http://v8.1c.ru/8.1/data/ui/fonts/system" xmlns:web="http://v8.1c.ru/8.1/data/ui/colors/web" xmlns:win="http://v8.1c.ru/8.1/data/ui/colors/windows">
      <dcsset:selection>
        <dcsset:item xsi:type="dcsset:SelectedItemField">
          <dcsset:field>Номенклатура</dcsset:field>
        </dcsset:item>
        <dcsset:item xsi:type="dcsset:SelectedItemField">
          <dcsset:field>Количество</dcsset:field>
        </dcsset:item>
      </dcsset:selection>
      <dcsset:item xsi:type="dcsset:StructureItemGroup">
        <dcsset:order>
          <dcsset:item xsi:type="dcsset:OrderItemAuto"/>
        </dcsset:order>
        <dcsset:selection>
          <dcsset:item xsi:type="dcsset:SelectedItemAuto"/>
        </dcsset:selection>
      </dcsset:item>
    </dcsset:settings>
  </settingsVariant>
</DataCompositionSchema>
```

Заготовка составлена по скелету `create_data_composition_schema`; живьём этот текст не собирался. Запрос и имена полей замени, сверив по `.mdo`.

## Ловушки

- **Размер `.erf` не признак.** Отчёт со схемой может весить 9,2 КБ. Предупреждение `подозрительно быстро для реальной сборки (класс BUG-18)` приходит при сборке быстрее 3 с и здесь обычно ложное. Судить только по тесту из шага 7.
- **Схема или настройки не попали в `.erf`.** Значит, модель не увидела правку `.mdo`: повтори `close_project` + `open_project`. Не помогло: попроси пользователя проставить свойства в IDE (Основная форма, Основная форма настроек, Хранилище вариантов).
- **`project 'X' not found or not open`** при `get_project` с `open:true`: проект выпал из реестра EDT. Ожидание не лечит; `close_project` + `open_project`, пауза около минуты.
- **Отказ `associate_infobase`** (`already associated`) сборке не мешал: база бралась по `Base-Project` из `DT-INF/PROJECT.PMF`.
- **`СведенияОВнешнейОбработке()` в модуле объекта** документируй формой `См. ДополнительныеОтчетыИОбработки.СведенияОВнешнейОбработке`. Форма `Структура - см. …` даёт маркер BslEditor error «Возвращается недекларируемое свойство»; сборку в 1.26.0 он не блокирует.
