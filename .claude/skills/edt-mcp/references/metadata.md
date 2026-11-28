# Метаданные: рецепты и ограничения

Поведение версии 1.26.0 (чтение кода 05.11.2026, без живого прогона). Пометки `frm.*`, `chk.*` — записи сверки: при выходе релиза по ним ищут, что устарело. Точные аргументы: [tools.md](tools.md). Доводка до стандартов: [1c-standards.md](1c-standards.md).

## Рецепты

### Создание справочника с атрибутами и табличной частью
```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "Catalog", "name": "ТестСправочник" } },
  { "tool": "add_attribute", "args": { "project": "X", "fqn": "Catalog.ТестСправочник", "name": "Сумма", "type": "Number(15,2)" } },
  { "tool": "add_attribute", "args": { "project": "X", "fqn": "Catalog.ТестСправочник", "name": "Партнер", "type": "CatalogRef.Партнеры" } },
  { "tool": "add_tabular_section", "args": { "project": "X", "ownerFqn": "Catalog.ТестСправочник", "name": "Состав" } },
  { "tool": "add_tabular_section_attribute", "args": { "project": "X", "tsFqn": "Catalog.ТестСправочник.TabularSection.Состав", "name": "Номенклатура", "type": "CatalogRef.Номенклатура" } }
]
```

### Перечисление со значениями
```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "Enum", "name": "СтатусыЗаказа" } },
  { "tool": "add_enum_value", "args": { "project": "X", "fqn": "Enum.СтатусыЗаказа", "name": "Новый", "synonym": "Новый" } },
  { "tool": "add_enum_value", "args": { "project": "X", "fqn": "Enum.СтатусыЗаказа", "name": "ВРаботе", "synonym": "В работе" } },
  // прочитать текущие значения: ключ values
  { "tool": "list_attributes", "args": { "project": "X", "fqn": "Enum.СтатусыЗаказа" } }
]
```
Ссылка на значение из BSL/типов — `EnumRef.СтатусыЗаказа`.
### Регистр сведений с независимой записью
```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "InformationRegister", "name": "МойРС" } },
  { "tool": "add_attribute", "args": { "project": "X", "fqn": "InformationRegister.МойРС", "name": "Объект", "type": "AnyRef", "role": "Dimension" } },
  { "tool": "add_attribute", "args": { "project": "X", "fqn": "InformationRegister.МойРС", "name": "ДатаЗаписи", "type": "Date", "role": "Resource" } }
]
```
`writeMode=Independent` и `dataLockControlMode=Managed` ставятся **по умолчанию** при `create_md_object`. Менять `writeMode` потом — через `set_md_property property=writeMode value=Independent/RecorderSubordinate`.

### Регистр накопления с регистраторами
```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "AccumulationRegister", "name": "МойРН" } },
  { "tool": "add_attribute", "args": { "project": "X", "fqn": "AccumulationRegister.МойРН", "name": "Документ", "type": "DocumentRef.ТестДокумент", "role": "Dimension" } },
  // составной тип: добавили один, потом расширили
  { "tool": "set_md_type", "args": { "project": "X", "fqn": "AccumulationRegister.МойРН.Dimension.Документ", "type": ["DocumentRef.ТестДокумент", "DocumentRef.ЗаказКлиента"] } },
  { "tool": "add_attribute", "args": { "project": "X", "fqn": "AccumulationRegister.МойРН", "name": "Количество", "type": "Number(15,3)", "role": "Resource" } },
  { "tool": "add_register_recorder", "args": { "project": "X", "register": "AccumulationRegister.МойРН", "document": "Document.ТестДокумент" } },
  { "tool": "add_register_recorder", "args": { "project": "X", "register": "AccumulationRegister.МойРН", "document": "Document.ЗаказКлиента" } }
]
```

### СКД-отчёт

> **Для отчётов на Системе компоновки данных — отдельный скилл [edt-skd](../../edt-skd/SKILL.md).**
> Он содержит доменные паттерны СКД: реальный формат файла схемы `.dcs`, наборы данных
> (запрос/объект/объединение), роли полей и корректные остатки, ресурсы, вычисляемые поля,
> параметры периода, связи наборов, структуру настроек `settingsVariant`, условное оформление
> и программную компоновку из BSL. Ниже — только базовый MCP-рецепт; за паттернами и доводкой
> схемы иди в `edt-skd`.

```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "Report", "name": "МойОтчет" } },
  { "tool": "create_data_composition_schema", "args": { "project": "X", "reportFqn": "Report.МойОтчет" } },
  // templateName по умолчанию = ОсновнаяСхема
  { "tool": "add_dcs_data_set_query", "args": {
    "project": "X", "reportFqn": "Report.МойОтчет", "dataSetName": "DataSet1",
    "query": "ВЫБРАТЬ ... ИЗ РегистрНакопления.X ГДЕ Период МЕЖДУ &НачалоПериода И &КонецПериода" } },
  { "tool": "add_dcs_parameter", "args": { "project": "X", "reportFqn": "Report.МойОтчет", "parameterName": "НачалоПериода", "valueType": "xs:dateTime" } },
  { "tool": "add_dcs_parameter", "args": { "project": "X", "reportFqn": "Report.МойОтчет", "parameterName": "КонецПериода", "valueType": "xs:dateTime" } },
  { "tool": "add_dcs_total_field", "args": { "project": "X", "reportFqn": "Report.МойОтчет", "dataPath": "Сумма", "expression": "Сумма(Сумма)" } }
]
```
**Текст запроса — только по реально существующим данным.** Перед тем как писать `query` в наборе данных СКД, проверь по `.mdo` (через `list_project_files` + Read), что КАЖДАЯ таблица, реквизит, поле ТЧ и стандартный атрибут реально существуют. Не выдумывай реквизиты по аналогии и не предполагай «стандартные» имена. Частые ловушки: `ЭтоГруппа`/`Родитель` есть только у иерархических справочников — у иерархии «только элементы» поля `ЭтоГруппа` НЕТ; имя реквизита-контрагента бывает `Контрагент`/`Партнер`/`Клиент`. **Несуществующие поля и таблицы в запросе СКД `check_run` НЕ ловит** (синтаксис схемы проверяется лишь частично): «Поле не найдено» вылезет только в рантайме 1С при открытии отчёта.

Назначить основную форму отчёта/справочника/документа: `set_md_property property=defaultForm value=Kind.X.Form.Y` (универсальное имя; dispatch по kind на `setDefaultObjectForm` / `setDefaultForm` / `setDefaultRecordForm` / `setDefaultListForm`).
### Subsystem (командный интерфейс)
```jsonc
[
  { "tool": "create_md_object", "args": { "project": "X", "kind": "Subsystem", "name": "МояПодсистема" } },
  { "tool": "add_subsystem_content", "args": { "project": "X", "subsystemFqn": "Subsystem.МояПодсистема", "contentFqn": "Catalog.ТестСправочник" } },
  { "tool": "add_subsystem_content", "args": { "project": "X", "subsystemFqn": "Subsystem.МояПодсистема", "contentFqn": "Document.ТестДокумент" } }
]
```
Для вложенной подсистемы `subsystemFqn`: `Subsystem.Родитель.Subsystem.Дочерняя` (полный nested FQN).

## Умолчания новых объектов

`create_md_object` использует фабрику метаданных EDT для проекта. При недоступной фабрике инструмент выдаёт предупреждение и использует базовые значения EMF.

- **Общий модуль.** Включён сервер. Передайте `context` с нужными булевыми флагами из `server`, `serverCall`, `clientManagedApplication`, `clientOrdinaryApplication`, `externalConnection`. `returnValuesReuse` принимает `DontUse`, `DuringRequest` или `DuringSession`. Если SU186 для серверного модуля требует обычный клиент и внешнее соединение, задайте `context={"clientOrdinaryApplication":true,"externalConnection":true}` при создании. Эти два флага зависят от требуемого назначения модуля.
- **Обработка и отчёт.** Включены стандартные команды.
- **Блокировки данных.** При управляемом режиме конфигурации объект получает управляемый режим, при автоматическом — автоматический. При смешанном режиме выбор остаётся за инициализатором вида объекта.
- **Донастройка после создания (с 1.20.1).** Бизнес-процессу задай задачу (`set_md_property property=task value=Task.X`, иначе error «Не выбрана задача»), журналу — регистрируемые документы (`add_register_recorder register=DocumentJournal.X document=Document.Y`, иначе error «не заданы регистрируемые документы»). `ExchangePlan` получает `thisNode` автоматически.
- Общую форму создайте через `create_form` с `parentFqn=Configuration`, общую команду через `create_md_object` с `kind=CommonCommand`. Для существующей общей картинки используйте заимствование.
- **UUID нового объекта** (`frm.31`). Передай `uuid` в `create_md_object`, если объект должен иметь одинаковый идентификатор в разных проектах. EDT отдельно создаёт идентификаторы производных типов (`producedTypes`).
- **Пустой проект конфигурации** не готов к деплою (`frm.24`): затравка без `containedObjects`.

## Правка свойств

- **`set_md_property`** принимает у общего модуля `server`, `clientManagedApplication` (также `client`), `clientOrdinaryApplication`, `externalConnection`, `global`, `privileged`, `serverCall` (также `serverCallsAllowed`). Передавай флаги как JSON boolean или строки «true» и «false». Для `returnValuesReuse` передавай DontUse, DuringRequest или DuringSession.
- **`get_md_object`** возвращает флаги общего модуля и режим повторного использования в `properties`. После `set_md_property` можно сразу прочитать новое значение.
- Для обработки и отчёта задайте владельца по FQN. Создайте табличную часть через `add_tabular_section`, затем проверьте состав объекта через `get_md_object`. Допустимые владельцы и параметры других изменений указаны в [каталоге](tools.md).
- **Нет универсальной правки `.mdo`** (`frm.20`). Закрытый список свойств; остальное файлом, инструментом Edit (PowerShell ломает кодировку, правило 7).
- **Версия и поставщик расширения** (`frm.32`) — только правка `Configuration.mdo`: `set_md_property` корень не принимает. Смена корня может уронить деплой: «Файл объекта не существует» ([deploy.md](deploy.md)).
- Права роли меняет `set_role_rights`, основные роли задаёт `set_default_roles`. Чтобы обычный пользователь видел новую подсистему, проверьте право `View` на `Subsystem.X` и принадлежность пользователя к роли. Результат проверьте через профиль EDT с учётной записью обычного пользователя.

## Переименование и удаление

Проверь схему установленного сервера в `tools/list`. Наличие `previewToken` обозначает штатный рефакторинг EDT.

1. Вызови `rename_md_object` или `delete_md_object` с `project`, `fqn` и `dryRun=true`. Для переименования нужен также `newName`.
2. Просмотри затронутые проекты, действия EDT в `items` и совпадения в сохранённых исходниках в `textAudit`. При `canApply=false` проверь `problems` и `textAudit.limitations`. Для удаления общего модуля проверь также `qualifiedCalls`, `globalCalls` и `scheduledJobs`.
3. Подтверди тем же инструментом с теми же параметрами цели, `dryRun=false` и полученным `previewToken`. После изменения исходников потребуется свежий предпросмотр.
4. Опроси `get_job_status` с полученным `jobId`. При таймауте или `HUNG` продолжай опрашивать то же задание. Если оно завершилось с `outcome=unknown`, проверь модель и диск до новой попытки. При `outcome=verified` проверь изменённые файлы через `check_run` и маркеры проекта перед деплоем.

В старой схеме, где у `rename_md_object` отсутствует `previewToken`, для переименования и удаления используй штатное действие IDE.
