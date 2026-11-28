# Структура схемы СКД и файла `.dcs`

Читать перед ручной правкой `.dcs` и когда непонятно, какой элемент за что отвечает.

## Содержание

- Модель СКД — как это работает
- Файл схемы `.dcs`: расположение, корень, порядок элементов, карта элементов, текст запроса
- Грабли формата: правила 6, 7

## Модель СКД — как это работает

Разработчик НЕ строит таблицу отчёта вручную. Он декларативно описывает **схему компоновки данных** (источники, поля, ресурсы, параметры) и **настройки** (структуру группировок, отбор, сортировку, оформление); платформа сама генерирует запрос, считает итоги, рисует таблицу/диаграмму, обрабатывает расшифровку.

Этапы компоновки (в каждый можно вмешаться из BSL):
1. Разработчик создаёт **схему** + стандартные настройки.
2. `КомпоновщикМакетаКомпоновкиДанных` соединяет схему и настройки → **макет компоновки**.
3. `ПроцессорКомпоновкиДанных` извлекает и агрегирует данные → **результат**.
4. `ПроцессорВыводаРезультата…` выводит результат в табличный документ / дерево / таблицу значений.

Ключевые сущности схемы:
- **Набор данных** — источник: `Запрос` (язык запросов + расширения СКД), `Объект` (внешние данные из BSL), `Объединение` (контейнер нескольких наборов).
- **Связь наборов** — соединение наборов по полю; в СКД всегда **левое внешнее соединение**.
- **Вычисляемое поле** — поле по формуле на языке выражений СКД.
- **Ресурс** (totalField) — поле, по которому считаются групповые/общие итоги. Для таблиц и диаграмм ресурсы **обязательны**.
- **Параметр** — критерий получения данных (период, отбор).
- **Роль поля** — пометка `Измерение`/`Период`/`Остаток`/`Счёт`, по которой СКД правильно считает остатки и обороты.
- **Настройки / варианты** — стартовая структура отчёта; у отчёта может быть несколько вариантов.

## Файл схемы: `.dcs`

В формате 1C:EDT схема хранится как **макет объекта Report**:

```
src/Reports/<Отчёт>/Templates/<ИмяМакета>/Template.dcs
```

У внешнего отчёта тот же макет лежит в `src/ExternalReports/<Имя>/Templates/<ИмяМакета>/Template.dcs`: см. [external-report.md](external-report.md).

- Стандартное имя макета основной схемы в типовых конфигурациях — **`ОсновнаяСхемаКомпоновкиДанных`** (тогда из BSL: `ПолучитьМакет("ОсновнаяСхемаКомпоновкиДанных")`). MCP-инструмент `create_data_composition_schema` принимает `templateName` (default = `ОсновнаяСхема`; для совместимости с типовыми задавай `ОсновнаяСхемаКомпоновкиДанных` явно). Имя макета в `.mdo` отчёта и в `ПолучитьМакет(...)` должны совпадать. Тот же `templateName` передавай в каждый следующий `add_dcs_*` и `set_dcs_*`: см. [mcp-tools.md](mcp-tools.md).
- Один отчёт почти всегда = одна схема; несколько `.dcs` у одного отчёта — редкое исключение.
- Кодировка — **UTF-8 без BOM**. Правки делать Edit-инструментом или MCP, **не** PowerShell `Set-Content` (ломает кириллицу — см. edt-mcp).

### Корень и пространства имён (фиксированы)

```xml
<?xml version="1.0" encoding="UTF-8"?>
<DataCompositionSchema xmlns="http://v8.1c.ru/8.1/data-composition-system/schema"
    xmlns:dcscom="http://v8.1c.ru/8.1/data-composition-system/common"
    xmlns:dcscor="http://v8.1c.ru/8.1/data-composition-system/core"
    xmlns:dcsset="http://v8.1c.ru/8.1/data-composition-system/settings"
    xmlns:v8="http://v8.1c.ru/8.1/data/core"
    xmlns:v8ui="http://v8.1c.ru/8.1/data/ui"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
```

`dcscom` — роли полей; `dcscor` — параметры/значения; `dcsset` — настройки вариантов; `v8`/`v8ui` — типы данных и UI. Локально (на конкретных элементах) объявляются `dcsat` (макеты областей) и `style/sys/web/win` (на `<dcsset:settings>`).

### Порядок дочерних элементов корня

```
dataSource → dataSet+ → dataSetLink* → calculatedField* → totalField* → parameter* → template* → fieldTemplate* → groupTemplate* → groupHeaderTemplate* → totalFieldsTemplate* → nestedSchema* → settingsVariant+
```

`dataSource` первым, `settingsVariant` последним — строго. Порядок средних элементов EDT-валидатор переносит мягко, и EDT всё равно нормализует файл при сохранении. При ручной правке держись порядка из уже работающего файла. В 2674 реальных схемах порядок именно такой: `dataSetLink` всегда сразу после `dataSet`, раньше `calculatedField` и `totalField`. Порядок внутри `<dcsset:settings>` и `StructureItemGroup`: [settings-variants.md](settings-variants.md).

### Карта элементов

| Элемент | Назначение |
|---|---|
| `<dataSource>` | Источник: `<name>` + `<dataSourceType>Local</dataSourceType>`. Обычно один. |
| `<dataSet xsi:type="DataSetQuery">` | Набор-запрос: `<name>`, список `<field>`, `<dataSource>`, `<query>`. Опц. `<autoFillFields>false</autoFillFields>`: нет тега = автозаполнение включено. |
| `<dataSet xsi:type="DataSetObject">` | Набор-объект: вместо `<query>` — `<objectName>` (данные передаются из BSL). |
| `<dataSet xsi:type="DataSetUnion">` | Объединение: общие `<field>` + вложенные `<item xsi:type="DataSetQuery">`. |
| `<field>` внутри набора | `xsi:type`: `DataSetFieldField` (поле), `DataSetFieldFolder` (папка), `DataSetFieldNestedDataSet` (вложенный набор). Дочерние: `<dataPath>`, `<field>`, `<title>`, `<role>`, `<valueType>`, `<appearance>`, `<useRestriction>`, `<attributeUseRestriction>`, `<presentationExpression>`, `<orderExpression>`. `<appearance>` допустим в наборе любого вида. |
| `<calculatedField>` | Вычисляемое поле: `<dataPath>`, `<expression>`, `<title>`, `<appearance>`. |
| `<totalField>` | Ресурс (итог): `<dataPath>`, `<expression>`; опц. `<group>` (повторяется). |
| `<parameter>` | Параметр схемы: `<name>`, `<valueType>`, `<value>`, `<useRestriction>`, опц. `<expression>`, `<use>`. Также встречаются `<availableAsField>`, `<valueListAllowed>`, `<availableValue>`, `<denyIncompleteValues>`, `<inputParameters>`. |
| `<dataSetLink>` | Связь наборов: `<sourceDataSet>`, `<destinationDataSet>`, `<sourceExpression>`, `<destinationExpression>`; опц. `<parameter>` + `<parameterListAllowed>`, `<startExpression>`, `<required>`, `<linkConditionExpression>`. |
| `<nestedSchema>` | Вложенная схема: `<name>`, `<title>`, `<schema>` (полная вложенная `.dcs`). |
| `<template>` | Предопределённый макет области оформления (`dcsat:AreaTemplate`). К полю, группировке, шапке и итогам его привязывают `<fieldTemplate>`, `<groupTemplate>`, `<groupHeaderTemplate>`, `<totalFieldsTemplate>`. |
| `<settingsVariant>` | Вариант отчёта: `<dcsset:name>`, `<dcsset:presentation>`, `<dcsset:settings>`. |

### Текст запроса — это plain text, НЕ CDATA

`<query>` — обычный текстовый узел. Спецсимволы экранируются XML-сущностями:

- `<`  →  `&lt;`     `>`  →  `&gt;`     `&`  →  `&amp;`
- параметр запроса `&Параметр`  →  в XML  `&amp;Параметр`
- `<>` (не равно)  →  `&lt;&gt;`

Переводы строк сохраняются буквально. MCP-инструменты экранирование делают сами — экранировать вручную надо только при прямой правке `.dcs` Edit-инструментом.

## Грабли формата

**Правило 6.** **Имена элементов EDT-формата** не интуитивны: `<parameter>` (не `dataParameter`), `<nestedSchema>` (не `nestedDataCompositionSchema`), `<field xsi:type="DataSetFieldField">`. Полиморфизм — через `xsi:type`, его нельзя опускать.

**Правило 7.** **Ссылочные типы** в `<valueType>` пишутся с локальным namespace: `<v8:Type xmlns:d4p1="http://v8.1c.ru/8.1/data/enterprise/current-config">d4p1:CatalogRef.Валюты</v8:Type>`.
