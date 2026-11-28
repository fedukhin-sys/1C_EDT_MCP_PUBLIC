# Настройки и варианты отчёта

Читать, когда правишь `settingsVariant`: структура отчёта, выбранные поля, группировки, таблица, условное оформление, вложенная схема. Иерархия: П11 в [dataset-links.md](dataset-links.md). Служебный отбор по группировкам из кода: правило 20 в [programmatic-composition.md](programmatic-composition.md).

## Содержание

- П12. Структура отчёта и настройки
- Выбор полей и состав группировки: правила 32, 33
- Параметры вывода в XML
- П13. Условное оформление
- Таблица: правила 24, 25, 26
- П15. Вложенная схема

## П12. Структура отчёта и настройки (`settingsVariant`)

**Когда:** всегда — `settingsVariant` определяет, как отчёт выглядит при открытии. Минимум один вариант обязателен.

**Структура** `<dcsset:settings>` (порядок важен): `userFields` → `selection` → `filter` → `dataParameters` → `order` → `conditionalAppearance` → `outputParameters` → элементы структуры (`StructureItem*`) → `itemsViewMode` → `itemsUserSettingID`. Порядок снят с реальных схем: `dataParameters` ни разу не стоит раньше `selection` и `filter`.

Порядок внутри `StructureItemGroup`: `use` → `name` → `groupItems` → `filter` → `order` → `selection` → `conditionalAppearance` → `outputParameters` → вложенные `item` → `viewMode` → `userSettingID` → `userSettingPresentation` → `itemsViewMode` → `itemsUserSettingID`.

Элементы структуры отчёта:
- **`dcsset:StructureItemGroup`** — группировка (линейный вывод по строкам, итоги по вертикали).
- **`dcsset:StructureItemTable`** — таблица (группировки по строкам и колонкам, ресурсы на пересечении).
- **`dcsset:StructureItemChart`** — диаграмма.

Группировка с вложенными группировками (реальный фрагмент: Документ → Контрагент → Договор):

```xml
<dcsset:item xsi:type="dcsset:StructureItemGroup">
  <dcsset:groupItems>
    <dcsset:item xsi:type="dcsset:GroupItemField">
      <dcsset:field>Документ</dcsset:field>
      <dcsset:groupType>Items</dcsset:groupType>
      <dcsset:periodAdditionType>None</dcsset:periodAdditionType>
      <dcsset:periodAdditionBegin xsi:type="xs:dateTime">0001-01-01T00:00:00</dcsset:periodAdditionBegin>
      <dcsset:periodAdditionEnd xsi:type="xs:dateTime">0001-01-01T00:00:00</dcsset:periodAdditionEnd>
    </dcsset:item>
  </dcsset:groupItems>
  <dcsset:order><dcsset:item xsi:type="dcsset:OrderItemAuto"/></dcsset:order>
  <dcsset:selection><dcsset:item xsi:type="dcsset:SelectedItemAuto"/></dcsset:selection>
  <!-- вложенная группировка — снова <dcsset:item xsi:type="dcsset:StructureItemGroup"> -->
  <dcsset:itemsViewMode>Normal</dcsset:itemsViewMode>
</dcsset:item>
```

- Группировка без полей (`groupItems` пуст) = «Детальные записи». `groupType`: `Items` (только элементы) / `Hierarchy` / `HierarchyOnly`.
- `<dcsset:selection>` с `<dcsset:item xsi:type="dcsset:SelectedItemAuto"/>` — автополе (все доступные поля). Конкретное поле — `dcsset:SelectedItemField` + `<dcsset:field>Имя</dcsset:field>`. Ресурсы автополе в строки группировок не добавляет: правило 33.
- Системные поля — через `<dcsset:field>` со спец-именами: `SystemFields.SerialNumber` (№ п/п), `SystemFields.Level`.
- Параметры значений — `<dcsset:dataParameters>`; параметры вывода (`Заголовок`, `ВыводитьЗаголовок`, `ВертикальноеРасположениеОбщихИтогов`) — `<dcsset:outputParameters>`. Каждый настраиваемый элемент несёт `<dcsset:userSettingID>` (GUID — генерировать при ручном добавлении). Настраиваемый значит вынесенный в пользовательские настройки; видимость задаёт `<dcsset:viewMode>`: `Normal`, `QuickAccess`, `Inaccessible`.

**Несколько вариантов:** добавить ещё `<settingsVariant>` с другим `<dcsset:name>` — те же наборы/ресурсы/параметры, другая структура.

## Выбор полей и состав группировки

Обе ошибки `check_run` не видит. Ловит только тест штатного варианта в `ТабличныйДокумент`: правило 36 в [programmatic-composition.md](programmatic-composition.md).

**Правило 32.** **В группировке доступны только поля её состава (`groupItems`), поля родительских группировок и ресурсы.** Другое поле в `selection` даёт при компоновке «Поле "X" не может быть использовано в группировке "Y"». Лечение: внести поле в состав группировки, а не только в выбранные поля. Составная группировка по зависимым полям ([Номенклатура, КодОКПД2]) строк не прибавляет. Ресурс не замена: строковый или датовый ресурс (`Максимум(НомерУПД)`) в шапке группировки компонуется напрямую и через `КомпоновщикНастроек`, но при открытии формой падает той же ошибкой. Надёжно только включение поля в состав, значение считать на нужном уровне в запросе.

**Правило 33.** **Поля группировки и ресурсы при явном выборе перечисляй сам.** Поля группировки печатаются колонками, только если перечислены в `selection`; автоматика работает лишь через `SelectedItemAuto`, при явном списке заголовки группировок молча исчезают и остаются одни ресурсы без идентификации строк. А `SelectedItemAuto` в корневом выборе варианта ресурсы в строки группировок не добавляет: у строки группировки с выбором «Авто» итогов нет, пока ресурсы не перечислены явно в её `selection` и в корневом.

Корневой выбор в XML:

```xml
<dcsset:selection>
  <dcsset:item xsi:type="dcsset:SelectedItemField">
    <dcsset:field>Номенклатура</dcsset:field>
  </dcsset:item>
  <dcsset:item xsi:type="dcsset:SelectedItemField">
    <dcsset:field>Количество</dcsset:field>
  </dcsset:item>
</dcsset:selection>
```

## Параметры вывода в XML

```xml
<dcsset:outputParameters>
  <dcscor:item xsi:type="dcsset:SettingsParameterValue">
    <dcscor:parameter>ВертикальноеРасположениеОбщихИтогов</dcscor:parameter>
    <dcscor:value xsi:type="dcscor:DataCompositionTotalPlacement">None</dcscor:value>
  </dcscor:item>
  <dcscor:item xsi:type="dcsset:SettingsParameterValue">
    <dcscor:parameter>ВыводитьОтбор</dcscor:parameter>
    <dcscor:value xsi:type="dcsset:DataCompositionTextOutputType">DontOutput</dcscor:value>
  </dcscor:item>
</dcsset:outputParameters>
```

Типы значений: расположение итогов (`ВертикальноеРасположениеОбщихИтогов`, `ГоризонтальноеРасположениеОбщихИтогов`, `РасположениеИтогов`) — `dcscor:DataCompositionTotalPlacement`: `None`, `Begin`, `End`, `Auto`; `ВыводитьЗаголовок`, `ВыводитьОтбор`, `ВыводитьПараметрыДанных` — `dcsset:DataCompositionTextOutputType`: `Auto`, `Output`, `DontOutput`; `Заголовок` — `v8:LocalStringType`.

## П13. Условное оформление

**Когда:** подсветить строки по условию (просрочка — красным). Широко распространено.

**Как:** `<dcsset:conditionalAppearance>` внутри `<dcsset:settings>`, каждый `<dcsset:item>` содержит: `<dcsset:selection>` (оформляемые поля, пусто = все), `<dcsset:filter>` (условие), `<dcsset:appearance>` (оформление), `<dcsset:presentation>` (имя для пользователя):

```xml
<dcsset:conditionalAppearance>
  <dcsset:item>
    <dcsset:selection/>
    <dcsset:filter>
      <dcsset:item xsi:type="dcsset:FilterItemComparison">
        <dcsset:left xsi:type="dcscor:Field">ДолгПросрочен</dcsset:left>
        <dcsset:comparisonType>Greater</dcsset:comparisonType>
        <dcsset:right xsi:type="xs:decimal">0</dcsset:right>
      </dcsset:item>
    </dcsset:filter>
    <dcsset:appearance>
      <dcscor:item xsi:type="dcsset:SettingsParameterValue">
        <dcscor:parameter>ЦветТекста</dcscor:parameter>
        <dcscor:value xsi:type="v8ui:Color">web:red</dcscor:value>
      </dcscor:item>
    </dcsset:appearance>
    <dcsset:presentation xsi:type="v8:LocalStringType">
      <v8:item><v8:lang>ru</v8:lang><v8:content>Просрочка</v8:content></v8:item>
    </dcsset:presentation>
  </dcsset:item>
</dcsset:conditionalAppearance>
```

**Камни:** всегда задавай `<dcsset:presentation>` — иначе пользователь видит сырое условие. `comparisonType`: `Equal`/`NotEqual`/`Greater`/`GreaterOrEqual`/`Less`/`LessOrEqual`/`InList`/`InHierarchy`. Правое значение: `dcscor:DesignTimeValue` (выражение-конструктор: `Перечисление.X.Значение`), `xs:decimal`, `v8:ValueListType` (список).

В реальных схемах также: `comparisonType` `NotInList`, `InListByHierarchy`, `NotInListByHierarchy`, `Filled`, `NotFilled`, `Contains`, `NotContains`, `BeginsWith`; правое значение `xs:boolean`, `xs:string`, `dcscor:Field`, `v8:StandardBeginningDate`. У `FilterItemGroup` `groupType`: `AndGroup`, `OrGroup`, `NotGroup`.

## Таблица

**Правило 24.** **Таблица (`StructureItemTable`) со строками-детальными записями дублирует строки по группировке колонок.** Строка `<dcsset:row>` без полей группировки = по строке на каждую запись набора: при наборе «Номенклатура × Склад» и колонках по «Склад» каждый товар выходит двумя строками, у каждой заполнен только «свой» блок колонок. Лечение — группировать строки по полям строки (все поля, зависящие от ключа строки: тогда они же попадают в расшифровку строки). Тогда же начинает действовать `<group>` у ресурсов (на детальные записи он не действует, п. 23). Заголовок блока колонок (значение «Склад») появляется только если поле группировки колонок есть в её явном выборе. Live: отчёт по закупкам, 2026-10-10.

**Правило 25.** **Свой состав итоговой колонки таблицы** (ТЗ «Общее кол-во …» — 5 колонок из 13 блока): общий горизонтальный итог (`ГоризонтальноеРасположениеОбщихИтогов`) повторяет весь выбор группировки колонок, а выбор самих настроек (`<dcsset:settings><dcsset:selection>`) таблица не выводит. Вместо этого — `ГоризонтальноеРасположениеОбщихИтогов=None` и вторая `<dcsset:column>` с группировкой по вычисляемому полю-константе (`<calculatedField>` с `<expression>"Итого по складам"</expression>`) и своим выбором; заголовки колонок — `<dcsset:lwsTitle>` у `SelectedItemField`. Ресурсы в ней считаются по всем записям строки.

**Правило 26.** **Условное оформление с отбором по полю группировки колонок** (`Склад = X`, `ИтогоПоСкладам Заполнено`) красит и ячейки блока, и его шапку (`useInHeader`/`useInFieldsHeader` по умолчанию «использовать»). Если склады выбираются параметром — элементы оформления добавлять программно в копию настроек перед компоновкой (`УсловноеОформление.Элементы.Вставить(0)`), фон редактируемых ячеек ставить уже в табличном документе — он поверх оформления.

## П15. Вложенная схема (`<nestedSchema>`)

**Когда:** для каждой строки основного отчёта показать блок из другого готового отчёта. Редкий паттерн.

**Как:** `<nestedSchema>` несёт `<name>`, `<title>` и `<schema>` с полной вложенной `.dcs` внутри. В структуре основного отчёта добавить элемент «Вложенный отчёт», связать по общему полю через отбор `ОбъектНастройки.Владелец.<Поле>`.
