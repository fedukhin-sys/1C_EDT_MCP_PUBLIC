# СКД-инструменты EDT_MCP

Читать перед первым вызовом `create_data_composition_schema`, `add_dcs_*`, `set_dcs_*` и когда инструмент ответил ошибкой или `added=false`. Имена владельцев сверены с реализацией версии 1.38.

## Содержание

- Рабочий процесс через EDT_MCP: 11 инструментов и аргументы
- Общее для всех инструментов
- Что пишет каждый инструмент
- Свойства `.mdo` отчёта
- Чего инструментов нет

## Рабочий процесс через EDT_MCP

MCP-сервер покрывает СКД одиннадцатью инструментами (остальные инструменты сервера — в [edt-mcp](../../edt-mcp/SKILL.md)). У всех обязательны `project` и `reportFqn`, необязателен `templateName`; в таблице остальные аргументы, `*` — обязательный:

| Что покрыто | Инструмент | Аргументы |
|---|---|---|
| Создать схему-макет у отчёта | `create_data_composition_schema` | нет |
| Набор-запрос с текстом запроса | `add_dcs_data_set_query` | `dataSetName*`, `query*`, `dataSource` |
| Поле набора данных | `add_dcs_field` | `dataSetName*`, `fieldName*`, `title` |
| Параметр схемы | `add_dcs_parameter` | `parameterName*`, `valueType` (`Date`, `DateTime`, `xs:*`, `v8:StandardPeriod`, `CatalogRef.X`), `title` |
| Вычисляемое поле | `add_dcs_calculated_field` | `dataPath*`, `expression*`, `title` |
| Ресурс (итоговое поле) | `add_dcs_total_field` | `dataPath*`, `expression*`, `groupKeys` |
| Связь наборов | `add_dcs_dataset_link` | `source*`, `destination*`, `sourceExpression*`, `destinationExpression*`, `parameter` |
| Переписать текст запроса набора | `set_dcs_query_text` | `dataSetName*`, `query*` |
| Группировка в `settingsVariant` (Items/Hierarchy) | `add_dcs_setting_grouping` | `field*`, `variantName`, `groupType` (`Items`, `Hierarchy`, `HierarchyOnly`) |
| Условие отбора в `settingsVariant` | `add_dcs_setting_filter` | `leftField*`, `comparisonType*`, `variantName`, `use`, `right`, `rightType` |
| Значение параметра в `settingsVariant` | `set_dcs_setting_parameter_value` | `parameterName*`, `variantName`, `value`, `valueType` |

Готовая последовательность вызовов: базовый рецепт в [SKILL.md](../SKILL.md).

## Общее для всех инструментов

- Параметр `reportFqn` принимает `Report.<Имя>` и `ExternalReport.<Имя>`. Путь внешнего макета и порядок сборки приведены в [рецепте для внешнего отчёта](external-report.md).
- **`templateName` по умолчанию `ОсновнаяСхема`, у каждого инструмента отдельно.** Схема создана с `templateName=ОсновнаяСхемаКомпоновкиДанных`, значит, передавай его в каждый следующий вызов, иначе `Template.dcs not found at src/Reports/<Имя>/Templates/ОсновнаяСхема/Template.dcs`; ответ называет переданный `templateName` и подсказывает этот параметр.
- **`variantName` по умолчанию `Основной`** у трёх инструментов настроек. В схеме, скопированной с типовой, вариант называется иначе: `settingsVariant 'Основной' not found in .dcs`.
- **Повтор не обновляет.** При том же ключе ответ `added=false`, файл не меняется, новые `query`, `title`, `valueType`, `expression`, `groupKeys` не применяются. Ключи: `dataSetName`; (`dataSetName`, `fieldName`); `parameterName`; (`dataPath`, `expression`, набор `groupKeys`); четвёрка полей связи; (`variantName`, `field`); (`leftField`, `comparisonType`, `right`, применённый тип правого значения). Перезаписывают только `set_dcs_query_text` и `set_dcs_setting_parameter_value`.
- **Файл пересохраняется целиком:** отступ два пробела, пробельные текстовые узлы удаляются, спецсимволы экранируются сами. Diff получается шумным.
- **Порядок корня.** `add_dcs_data_set_query` вставляет набор сразу после последнего `dataSet` (перед связями, ресурсами и параметрами), порядок добавления не важен. Остальные встают на место сами: связь перед `calculatedField`, вычисляемое поле перед `totalField`, ресурс перед `parameter`, параметр перед `settingsVariant`.
- **Порядок в настройках как в реальных файлах.** Новые `filter` и `dataParameters` встают по порядку `userFields`, `selection`, `filter`, `dataParameters`, `order`, `conditionalAppearance`, `outputParameters`, затем `item` ([settings-variants.md](settings-variants.md)). Уже стоящие элементы существующего варианта не переставляются: если там `dataParameters` стоит первым, так и останется.

## Что пишет каждый инструмент

- **`create_data_composition_schema`.** Скелет: `dataSource` `ИсточникДанных` (Local), **пустой `DataSetObject` `НаборДанных1`**, вариант `Основной` с корневой `StructureItemGroup` (`OrderItemAuto`, `SelectedItemAuto`), без корневого `selection`. В `.mdo`: `<templates uuid>` с `<name>` и `<templateType>DataCompositionSchema</templateType>`, `<mainDataCompositionSchema>Report.X.Template.Y`. Существующий `.dcs` не перезаписывает (`dcsCreated=false`), уже заданный `mainDataCompositionSchema` не меняет: второй макет основным не станет.
- **Пустой `НаборДанных1`:** первый `add_dcs_data_set_query` заменяет его на месте. Заменяется только единственный набор-объект с именем и `objectName` `НаборДанных1`, без `field` и без связей; набор с полями или чужой набор остаётся, и новый встаёт рядом.
- **`add_dcs_data_set_query`:** `<name>`, `<dataSource>` (первый в схеме, если не задан), `<query>`; без `<field>` и без `<autoFillFields>`, то есть с автозаполнением. Сохранённые реальные наборы с автозаполнением всегда перечисляют `<field>`, поэтому поля, которым нужны `title` или роли, добавь через `add_dcs_field`.
- **`add_dcs_field`:** `<field xsi:type="DataSetFieldField">` с `dataPath`, `field`, `title`. Только в набор верхнего уровня, не в `<item>` объединения. Без `role`, `valueType`, `appearance`.
- **`add_dcs_parameter`:** `name`, `title`, `<valueType><v8:Type>…</v8:Type></valueType>`, `<value xsi:nil="true"/>`, `<useRestriction>false</useRestriction>`. `Date`, `DateTime` и явный `xs:dateTime` пишутся как `xs:dateTime` с `<v8:DateQualifiers>` (`DateFractions` `Date` или `DateTime`). Тип с точкой (`CatalogRef.X`, `v8:CatalogRef.X`, `EnumRef.X`) пишется как `d4p1:CatalogRef.X` с `xmlns:d4p1` на самом `<v8:Type>` (правило 7 в [dcs-structure.md](dcs-structure.md)). Остальное (`xs:string`, `xs:decimal`, `xs:boolean`, `v8:StandardPeriod`) как есть, без проверки.
- **`add_dcs_calculated_field`:** `dataPath`, `expression`, `title`. Без `appearance`, `valueType`.
- **`add_dcs_total_field`:** `dataPath`, `expression`, по `<group>` на каждый элемент `groupKeys`. Ключ повтора (`dataPath`, `expression`, набор `groupKeys`): второй ресурс с тем же полем и другой формулой или другими группами добавляется (в реальных схемах так 245 из 2674).
- **`add_dcs_dataset_link`:** четыре обязательных поля и при `parameter` ещё `<parameterListAllowed>false</parameterListAllowed>`. Оба набора должны быть верхнего уровня. Без `<startExpression>`, `<required>`, `<linkConditionExpression>`.
- **`set_dcs_query_text`:** только `DataSetQuery` верхнего уровня, иначе отказ.
- **`add_dcs_setting_grouping`:** добавляет поле в `groupItems` первой корневой `StructureItemGroup`. Повторный вызов с другим полем даёт составную группировку, а не вложенную; детальные записи ниже не создаются. Вложенность, таблица, диаграмма: правка файла. Без корневой группировки ответ `has no root StructureItemGroup`.
- **`add_dcs_setting_filter`:** `<dcsset:use>` (по умолчанию `false`, условие выключено), `<dcsset:left xsi:type="dcscor:Field">`, `<dcsset:comparisonType>`, при `right` ещё `<dcsset:right xsi:type="…">`. Тип правого значения берётся из `rightType` (`xs:decimal`, `xs:string`, `xs:boolean`, `xs:dateTime`, `dcscor:DesignTimeValue`), без него выводится по виду значения (`true`/`false`, число без ведущего нуля и не длиннее 15 цифр, дата-время, иначе строка; коды вроде `0001` остаются строкой). Составные типы (`v8:StandardBeginningDate`, `v8:StandardPeriod`, `v8:ValueListType`) инструмент отвергает. В ответе `rightType` и `rightTypeInferred` показывают применённый тип; `rightType` без `right` отвергается; ссылку на пустое значение задавай `rightType=dcscor:DesignTimeValue`. **`userSettingID` не пишет,** `comparisonType` не проверяет. Только корневой `<dcsset:filter>` варианта, не отбор группировки.
- **`set_dcs_setting_parameter_value`:** `<dcscor:value xsi:type="…">` текстом; тип из `valueType` или по виду значения (`true`/`false`, число без ведущего нуля и не длиннее 15 цифр, дата-время, иначе строка; в ответе `valueType` и `valueTypeInferred`), составные типы отвергаются, без `value` ставит `xsi:nil="true"`. Составное значение (`v8:StandardPeriod` с `variant`, `startDate`) инструмент не строит: пиши правкой файла (пример: [parameters.md](parameters.md)). Наличие параметра в схеме не проверяет, `<dcscor:use>` и `userSettingID` не пишет, всегда отвечает `changed=true`. Повторный вызов заменяет значение на месте.

## Свойства `.mdo` отчёта

- Основная форма: `set_md_property property=defaultForm value=CommonForm.ФормаОтчета` (в расширении общую форму сначала заимствовать: `borrow_md_object`, см. edt-mcp).
- При создании отчёта через `create_md_object kind=Report` версия 1.38 включает стандартные команды. Для видимости отчёта в разделе проверьте включение в подсистему и права пользователя.
- `defaultSettingsForm` и `variantsStorage` на конфигурации с БСП тоже правкой `.mdo`: блок в [external-report.md](external-report.md), у `Report` те же элементы, префикс ссылки на схему `Report.`.

## Чего инструментов нет

**Чего инструментов НЕТ — правится прямой Edit-правкой `.dcs`:**
- наборы `DataSetObject` и `DataSetUnion`;
- роли полей (`<role>` — `dimension`, `periodNumber` + `periodType`, `balance`);
- структура `settingsVariant` за пределами grouping/filter/parameter-value: выбранные поля (`selection`), сортировка (`order`), условное оформление (`conditionalAppearance`), параметры вывода (`outputParameters`);
- производные параметры (`<expression>&Период.ДатаНачала`), типы `StandardPeriod`;
- предопределённые макеты `<template>`, вложенные схемы `<nestedSchema>`.

Также правкой файла: `<value>`, `<use>`, `useRestriction=true` у параметра (`add_dcs_parameter valueType=v8:StandardPeriod` запишет только тип); `userSettingID` условия отбора, отбор в группировке, вложенные группировки, составное значение параметра варианта; любое удаление.

MCP-инструменты создают **минимальную** валидную схему — selection/order/conditionalAppearance в `settingsVariant` и роли полей почти всегда дописываются вручную. После генерации **всегда читай `.dcs` с диска** и дорабатывай.
