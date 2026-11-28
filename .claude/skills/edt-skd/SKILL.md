---
name: edt-skd
description: Использовать при создании, правке или отладке отчёта 1С на СКД (система компоновки данных, DCS) в проекте 1C:EDT — схема компоновки, файл `.dcs` или `Template.dcs`, макет `ОсновнаяСхемаКомпоновкиДанных`, наборы данных, ресурсы, варианты настроек, внешний отчёт со схемой, инструменты `create_data_composition_schema`, `add_dcs_*`, `set_dcs_*`, а также при симптомах вида «отчёт пустой», «пропало поле», «задвоились итоги», «неверные остатки», «ошибка компоновки».
---

# СКД — построение отчётов Системы компоновки данных в 1C:EDT

Практический справочник по **СКД** (Система компоновки данных, англ. DCS — Data Composition System) — декларативному механизму отчётов «1С:Предприятие». Скилл — компаньон к [edt-mcp](../edt-mcp/SKILL.md): edt-mcp описывает MCP-инструменты и их баги, **этот** скилл — доменные паттерны СКД и реальный формат файла схемы `.dcs`.

Этот файл — маршрутизатор: критичные правила, порядок сборки, симптомы. Подробности в `references/`, читай только нужный файл. Номера паттернов П1–П15 и правил 1–36 едины во всех файлах.

## Какой файл читать

| Задача или вопрос | Файл |
|---|---|
| Вызвать `create_data_composition_schema`, `add_dcs_*`, `set_dcs_*`: аргументы, умолчания, что пишут, чего не умеют; свойства `.mdo` отчёта | [mcp-tools.md](references/mcp-tools.md) |
| Внешний отчёт `ExternalReport`, `.erf`: создание схемы, сборка и проверка | [external-report.md](references/external-report.md) |
| Править `.dcs` руками: модель СКД, расположение файла, корень, порядок и карта элементов, экранирование запроса | [dcs-structure.md](references/dcs-structure.md) |
| Написать запрос и выбрать набор: запрос (П1), объединение (П7), объект (П8), характеристики (П10), расширения `{...}` | [datasets.md](references/datasets.md) |
| Остатки и обороты: роли полей, измерения, периоды, баланс (П9) | [field-roles.md](references/field-roles.md) |
| Итоги: `<totalField>`, ограничение `<group>`, колонка правее ресурсов (П3) | [resources.md](references/resources.md) |
| Поле по формуле: `<calculatedField>` (П4), язык выражений, `СоединитьСтроки` | [calculated-fields.md](references/calculated-fields.md) |
| Период, `StandardPeriod`, значение по умолчанию, служебные параметры (П2) | [parameters.md](references/parameters.md) |
| Два набора и больше: связи (П5), связь по периодам (П6), иерархия (П11) | [dataset-links.md](references/dataset-links.md) |
| Вид отчёта: `settingsVariant` и порядок элементов в нём, выбор полей, группировки, таблица, условное оформление (П13), вложенная схема (П15), варианты (П12) | [settings-variants.md](references/settings-variants.md) |
| Отчёт из кода, вывод в коллекцию значений, тест штатного варианта (П14) | [programmatic-composition.md](references/programmatic-composition.md) |
| Отчёт ведёт себя неверно: ФО, отбор в ВТ, полный нумерованный список граблей | [gotchas.md](references/gotchas.md) |

## Паттерн-каталог

Каждый паттерн: **когда** → **как** (схема/запрос/настройки) → **подводные камни**. Паттерны П1–П15 разнесены по файлам таблицы выше.

## Критичные правила

- В EDT_MCP 1.38 инструменты СКД принимают `reportFqn=Report.<Имя>` и `ExternalReport.<Имя>`. Для внешнего отчёта передавайте проект внешних объектов и одно имя макета во всех вызовах. [Пример сборки](references/external-report.md).
- **`templateName` передавай в каждый вызов.** Умолчание каждого инструмента `ОсновнаяСхема`: при макете `ОсновнаяСхемаКомпоновкиДанных` без аргумента получишь `Template.dcs not found`.
- **Запрос сверяй по `.mdo`.** `check_run` не проверяет имена таблиц и полей в запросе и роли полей: ошибка всплывёт при открытии отчёта. `ВЫБРАТЬ РАЗРЕШЕННЫЕ` почти обязательно. Подробно: [datasets.md](references/datasets.md).
- **Инструменты дают заготовку.** В скелете пустой `DataSetObject НаборДанных1` (первый `add_dcs_data_set_query` его заменяет), у полей нет ролей, у отбора правое значение только по аргументу `right`. После генерации читай `.dcs` с диска: [mcp-tools.md](references/mcp-tools.md).
- **Итоги из нескольких источников** связывай наборами, а не соединением в `<query>`: соединение задваивает общий итог.
- **Неверные роли молча дают неверные остатки:** [field-roles.md](references/field-roles.md).
- **Выбор полей.** В группировке доступны только её поля, поля родителей и ресурсы; при явном `selection` поля группировки сами не печатаются; `SelectedItemAuto` в корне ресурсы в строки не добавляет: [settings-variants.md](references/settings-variants.md).
- **Реквизит под выключенной функциональной опцией** молча исчезает из отчёта: [gotchas.md](references/gotchas.md).
- **Проверяй штатный вариант выводом в `ТабличныйДокумент`.** Коллекция значений скрывает `<group>`, порядок колонок и пустые представления: [programmatic-composition.md](references/programmatic-composition.md).
- **Файл.** Открытый редактор EDT затирает правку: `close_project` → правка → `open_project`. UTF-8 без BOM, правка Edit-инструментом или MCP, не PowerShell `Set-Content`.

## Чек-лист построения отчёта СКД

Для внешнего отчёта выберите проект внешних объектов и соберите файл `.erf`. [external-report.md](references/external-report.md).

1. Определить данные: какие таблицы/регистры, разрезы, итоги, период. **Сверить имена по `.mdo`.**
2. `create_md_object` kind=Report → `create_data_composition_schema`. Свойства `.mdo` (основная форма, стандартные команды): [mcp-tools.md](references/mcp-tools.md).
3. `add_dcs_data_set_query` — набор(ы) с текстом запроса (`ВЫБРАТЬ РАЗРЕШЕННЫЕ`). Все наборы добавляй первыми.
4. `add_dcs_parameter` — параметры (период и др.); для канона периода дописать `StandardPeriod` + производные в `.dcs`.
5. `add_dcs_total_field` — ресурсы (для таблиц/диаграмм обязательно).
6. `add_dcs_calculated_field` — вычисляемые поля при необходимости.
7. `add_dcs_dataset_link` — связи, если наборов несколько.
8. Прочитать `.dcs` с диска. Дописать роли полей (`<role>`), `settingsVariant` со структурой группировок/выбранных полей/отбора, условное оформление. В корневом `selection` перечислить поля и ресурсы.
9. `check_run` + `check_list_markers` — фиксить только BLOCKER (см. edt-mcp).
10. Деплой, открыть отчёт в 1С, проверить числа и состав колонок в рантайме. Закрепить тестом штатного варианта.

### Базовый рецепт (один набор, период, ресурс)

```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "Report", "name": "МойОтчет" } },
  { "tool": "create_data_composition_schema", "args": {
      "project": "X", "reportFqn": "Report.МойОтчет",
      "templateName": "ОсновнаяСхемаКомпоновкиДанных" } },
  { "tool": "add_dcs_data_set_query", "args": {
      "project": "X", "reportFqn": "Report.МойОтчет", "templateName": "ОсновнаяСхемаКомпоновкиДанных",
      "dataSetName": "НаборДанных",
      "query": "ВЫБРАТЬ РАЗРЕШЕННЫЕ Т.Номенклатура КАК Номенклатура, Т.КоличествоОборот КАК Количество ИЗ РегистрНакопления.Продажи.Обороты(&НачалоПериода, &КонецПериода) КАК Т" } },
  { "tool": "add_dcs_parameter", "args": {
      "project": "X", "reportFqn": "Report.МойОтчет", "templateName": "ОсновнаяСхемаКомпоновкиДанных",
      "parameterName": "НачалоПериода", "valueType": "xs:dateTime" } },
  { "tool": "add_dcs_parameter", "args": {
      "project": "X", "reportFqn": "Report.МойОтчет", "templateName": "ОсновнаяСхемаКомпоновкиДанных",
      "parameterName": "КонецПериода", "valueType": "xs:dateTime" } },
  { "tool": "add_dcs_total_field", "args": {
      "project": "X", "reportFqn": "Report.МойОтчет", "templateName": "ОсновнаяСхемаКомпоновкиДанных",
      "dataPath": "Количество", "expression": "Сумма(Количество)" } }
]
```

Затем — прочитать `.dcs`, при необходимости вписать `settingsVariant` со структурой группировок и параметр-период `StandardPeriod` (см. П2), затем `check_run` + деплой. Вариант `Основной` скелет уже создал: дополняй его, а не добавляй новый.

## Симптом → куда смотреть

| Симптом или текст ошибки | Куда |
|---|---|
| `reportFqn must be 'Report.<Name>'` | [external-report.md](references/external-report.md) |
| `Template.dcs not found at …/ОсновнаяСхема/…` | не передан `templateName`: [mcp-tools.md](references/mcp-tools.md) |
| `added=false`, а правка не применилась | повтор не обновляет: [mcp-tools.md](references/mcp-tools.md) |
| «Поле не найдено», «Таблица не найдена» при открытии | [datasets.md](references/datasets.md) |
| «Недопустимая лексема "И"», «Неоднозначное поле» | алиас запроса: [datasets.md](references/datasets.md) |
| «Несоответствие типов (Параметр номер "1")» на `.Остатки` | правило 27: [parameters.md](references/parameters.md) |
| «Синтаксическая ошибка "ТекущаяДатаСеанса"» | правило 28: [parameters.md](references/parameters.md) |
| Запрос получает пустую дату, отчёт пуст | правило 29: [parameters.md](references/parameters.md) |
| «Поле "X" не может быть использовано в группировке "Y"» | правило 32: [settings-variants.md](references/settings-variants.md) |
| Нет ресурсов в строках, нет колонок группировки | правило 33: [settings-variants.md](references/settings-variants.md) |
| «В выборке должно быть указано хотя бы одно измерение или ресурс» | правило 19: [resources.md](references/resources.md) |
| Ресурс в чужой группировке, остатки протянуты в другие разрезы | правила 19, 23: [resources.md](references/resources.md) |
| Обычное поле не встаёт правее ресурсов | правило 34: [resources.md](references/resources.md) |
| Поле есть в `.dcs`, в отчёте его нет | функциональные опции: [gotchas.md](references/gotchas.md) |
| Строки исчезают при включении отбора | отбор в ВТ: [gotchas.md](references/gotchas.md) |
| Итог задвоен | П5, П6: [dataset-links.md](references/dataset-links.md) |
| Суммы задвоены только в тесте | правило 35: [programmatic-composition.md](references/programmatic-composition.md) |
| Остатки неверные | [field-roles.md](references/field-roles.md) |
| Ячейка со ссылкой пуста, в коллекции значение есть | правило 30: [datasets.md](references/datasets.md) |
| Значения в ячейке слиплись | правило 31: [calculated-fields.md](references/calculated-fields.md) |
| Строки таблицы дублируются по колонкам | правило 24: [settings-variants.md](references/settings-variants.md) |
| Компоновка висит минутами | правило 21: [programmatic-composition.md](references/programmatic-composition.md) |
