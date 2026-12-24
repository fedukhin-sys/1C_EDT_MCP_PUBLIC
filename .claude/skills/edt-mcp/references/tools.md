# Инструменты EDT_MCP (138 в версии 1.39.5)

Снимок `check_list_markers(saveBaseline=true)` охватывает весь проект. При `deploy_project` проверьте `dataLossCheck` и `dataLoss`. Известное удаление требует отдельного `acceptDataLoss:true`. Имена аргументов сверены с `inputSchema()` в коде.
Если параметра нет в списке — он будет отвергнут (`additionalProperties: false`).
Required помечены `*`.

Сверить актуальный набор — `tools/list`; счётчик по бандлам в репо:
`grep -c "<tool " bundles/*/plugin.xml`.

## Запись в метаданные: замок и гейт редактируемости

С 1.28.0 правка метаданных проходит две разные проверки, и покрытие у них разное.

- **Замок файла** держат DOM-правки `.mdo`, `.form`, `.dcs` (`add_attribute`, `add_form_*`, `add_dcs_*`, `borrow_*` и другие) и заглушка модуля в `set_form_handler`. Параллельные DOM-правки одного файла идут по очереди. Предел 30 с, затем отказ «файл занят другой операцией (другой вызов MCP или ожидание сборки)»: ничего не записано, вызов можно повторить. Замок есть и у модулей `.bsl`: `write_module`, `add_extension_method_override`, `add_test_method`, `create_test_module`, правки `ManagedApplicationModule.bsl` и модуля раннера идут по очереди; весь цикл «чтение, сверка `expectedHash`, правка, запись» внутри замка.
- **Гейт редактируемости** отказывает до записи: «на поддержке, не редактируется» (`IModelEditingSupport`). Настройки поддержки плагин не меняет, расширения не проверяются. Проходят через него DOM-правки и `set_md_property`, `rename_*`, `create_md_object`, `create_form`, `write_module`, `install_test_runner`. Нет сервиса EDT, файл не сопоставился с объектом или модель не ответила: запись идёт, в ответе `warning`.

**Смешанные правки одного `.mdo` не защищены.** BM-инструменты (`set_md_property`, `rename_*`, `create_form`) меняют модель, и файл пишет сам EDT, асинхронно и без замка. Вперемешку с DOM-правкой того же объекта результат может потерять часть изменений: выполняйте их по очереди и дожидайтесь ответа.

## Workspace + projects (13)
| Tool | Args |
|---|---|
| `get_edt_log` | Строки из последнего МиБ журнала текущего workspace. Фильтры `sinceMs` (Unix-время в мс), `severity` (ok/info/warning/error/cancel) относятся к записи Eclipse, `grep` ищет подстроку в обезличенной строке без учёта регистра. Возвращает до `maxLines` последних совпадений (по умолчанию 50, максимум 200) в исходном порядке. |
| `get_workspace_info` | — В ответе `serverVersion` и `bundles` с именем, версией и состоянием каждого бандла MCP. Общий режим защиты указан в `alwaysHidePersonalData`. |
| `list_projects` | Открытые проекты 1С. registered показывает регистрацию проекта в EDT. У открытого проекта с природой 1С вне реестра version равна null. |
| `list_runtime_versions` | — |
| `get_project` | `name*` |
| `list_project_files` | `name*`, `glob` С параметрами `offset` или `limit` ответ содержит `files`, `total`, `nextOffset`. |
| `open_project` | `name*`, `waitSeconds` (0–240, по умолчанию 45). Задание: не успело за `waitSeconds`, ответ `jobId`, итог в `get_job_status`; повтор подключается к живому заданию |
| `close_project` | `name*`, `waitSeconds` (0–240, по умолчанию 45). Задание, как `open_project`. При идущем `deploy_project` этого проекта отказа нет: не закрывай проект до конца деплоя |
| `create_project` | `name*`, `type*` (`configuration`/`extension`/`external-object`), `version*`, `parentConfigurationName` (для extension/external-object), `namePrefix` (префикс имён объектов расширения — закрывает warning «Имя объекта должно содержать префикс») |
| `answer_edt_dialog` | Без аргументов показывает модальные окна текущей EDT. Для ответа передайте `title`, `button` и идентификатор `dialogId` из списка. Для «Обновить и запустить» требуется `allowUpdateAndLaunch=true`. |
| `get_job_status` | `jobId*`, `waitSeconds` (0–240, по умолчанию 60). Окна всей EDT перечислены в `openWorkbenchDialogs`. Если поток задания ждёт вопрос синхронизации через SWT, появляется `blockedByDialog`. Статус `HUNG`: лимит вышел >60 с назад, тело не вернулось, замок держится; `hungFor`, `stage`, `stack`; позднее возвращение даёт настоящий итог и `lateNote` |
| `list_jobs` | — |
| `cancel_job` | `jobId*`. Отмена кооперативная: идущее задание держит замок базы, пока операция EDT её не заметит; сделанное не откатывается. Не услышало за 60 с: `cancelHint` с подсказкой перезапустить EDT, задание не убивается и замок не снимается. В `get_job_status` `cancelRequested` булево, причина в `cancelReason` |

Предел ответа MCP после обезличивания — 256 000 символов. При превышении инструмент возвращает ошибку с подсказкой. Для постраничных списков размер страницы по умолчанию 100, максимум 1000. Значение `null` в поле продолжения означает последнюю страницу.

## Infobase + deploy (23)
| Tool | Args |
|---|---|
| `list_infobases` | `folder`, `type`. В ответе версия, проект и UUID снимка. |
| `reload_infobases` | Перечитать список баз. Параметров нет. |
| `set_infobase_version` | `infobase*`, `version*` (три или четыре числа). |
| `get_agent_log` | Журнал открытого агента конфигуратора для базы по имени или UUID. При закрытом соединении или удалённом файле возвращает `available=false`. У строк агента нет обязательной метки времени, поэтому `sinceMs` ограничивает время изменения файла целиком. Свободный текст после заголовка списка сеансов или с неизвестным началом скрывается. Параметры поиска и размера хвоста совпадают с `get_edt_log`. |
| `get_infobase` | `name`, `uuid` |
| `wait_project_ready` | `project*`, `timeoutSeconds`, `waitSeconds`. Ждёт завершения сборки, вычислений модели и активной синхронизации связанных баз. При `waitSeconds=0` сразу возвращает номер задания. |
| `get_infobase_sync_state` | `project*`, `infobase`, `details`, `maxFiles`. Только чтение: покажет ли EDT при запуске клиента окно «…не синхронизирована с проектом…» и из-за каких проектов (конфигурация + каждое расширение). Проект расширения — проверяется его конфигурация; несвязанная `infobase` — `launchDialogExpected: null` С `details=true` в `zeroByteFiles` перечислены пустые файлы внутри `src`, по пределу `maxFiles`. |
| `repair_infobase_sync_state` | Предпросмотр ремонта снимка выбранного проекта и базы. Долгий предпросмотр `fullResync` и `fix` возвращает `jobId`. Результат доступен через `get_job_status`. `dryRun=false` запускает задание. `reset` сбрасывает поколение для повторного сравнения. Явный `mark` принимает текущие подписи проекта и может скрыть расхождения с базой. `downgradeFormat` исправляет версию 2.21 для агента 8.3.27. `fullResync` заново загружает проект из базы. Замена незалитых правок требует `discardProjectChanges=true`. В расширении `reset` с `fix=true` предлагает нулевые модули без ссылок в метаданных, отсутствующие в обоих снимках. При выполнении они переносятся в `zero-byte-modules` рядом с копией снимка. До изменения сохраняется копия всего снимка базы, включая расширения. В результате доступны `signatureDiff`, а при создании копии — `backupPath` и путь относительно workspace `backupWorkspacePath`. |
| `set_project_runtime_version` | Укажите `version` и один из параметров `project` или `infobase`. Задание меняет ветку `Runtime-Version` в основном разделе `DT-INF/PROJECT.PMF`, сохраняя остальные байты. Для базы последовательно обрабатывает конфигурацию и связанные расширения. Открытые проекты с изменившейся версией переоткрываются и проходят проверку через EDT. Закрытые остаются закрытыми. При сбое групповой операции сервер пытается вернуть прежние версии. Предпроверка деплоя предупреждает при расхождении ветки проекта и версии платформы базы. |
| `create_infobase` | `name*`, `type*` (только `FILE`), `location*`, `version`, `folder`, `timeoutSeconds` |
| `associate_infobase` | Привязывает базу к конфигурации в контексте текущей ветки. `setDefault` по умолчанию true. Расширение и внешний объект с подтверждённой связью через родителя получают `inherited=true` и имя родителя в `via`. Если переданы `user` и `password`, EDT сохраняет их в настройках доступа перед привязкой. |
| `release_designer_agent` | `infobase` задаёт зарегистрированную ИБ. Закрывает сеанс агента конфигуратора этой EDT под межпроцессным замком базы. |
| `get_infobase_lock` | `infobase*`. `locked`, `holder`, `heldByThisProcess` (у занятого `false` значит другая инстанция EDT), `key`, `jobId` и `cancelHint` у задания этой инстанции. Только чтение |
| `set_infobase_cluster_flags` | `infobase*`, `scheduledJobsDenied`, `sessionsDenied` (нужен хотя бы один; значений по умолчанию нет). Серверная база; `rac` к уже работающему `ras` (порт менеджера + 4, сам `ras` плагин не запускает: нет соединения — отказ «запустите ras вручную»); значение подтверждается перечитыванием: `<флаг>`, `<флаг>Before`, `<флаг>Changed`. Сеансы не завершает |
| `list_infobase_extensions` | `infobase*` (имя или UUID). Установленные расширения, их флаги и хеш. |
| `set_extension_flags` | `infobase*`, `extension*`, минимум одно из `safeMode`, `unsafeActionProtection`, `active`. Для нелокальной базы предусмотрен `confirmNonLocal`. Возвращает перечитанные свойства. |
| `export_extension_from_infobase` | `infobase*`, `extension*`, `outPath*`, `overwrite`. [Выгрузка установленного расширения в CFE](export-cfe-from-session.md). |
| `check_platform_verdict` | Проверка файлов `configurationFile` (.cf) и `extensionFile` (.cfe) на установленной `platform`. Задание создаёт отдельную файловую базу. `applies` равно true при успешной проверке, false при распознанном отказе платформы и null при операционной ошибке или неизвестной диагностике. `refusedAt` указывает этап, `platformSaid` содержит обезличенную диагностику, `stagingRemoved` сообщает об очистке. Каталог временных баз можно задать свойством JVM `edt.mcp.verdict.directory`. |
| `deploy_project` | После установки расширения оба защитных флага снимаются и перечитываются. `verifyApply` проверяет применимость. `waitIfBusySeconds` (0–240) задаёт ожидание синхронизации базы. `project*`, `infobase*`, `mode` (`incremental` по умолчанию / `full` = `reloadInfobase`), `allowFullLoad` (нужен для `full` в основную конфигурацию), `force` (устарел, игнорируется с предупреждением), `timeoutSeconds` (30–3600, default 600, лимит задания), `waitSeconds` (0–240, по умолчанию 45), `allowForeignInfobase` (по умолчанию false), `skipPrecheck` (снимает отказ по маркерам и висячим ссылкам, но не `allowFullLoad`). Предпроверка до замка: `precheck{loadMode, compileBlockers, warnings, danglingRefs}`. Итог: `applied` (`true`/`false`/`unknown`), `reason` (`noChanges`/`notApplied`), `holders`, `syncState{equality, sameAsMemory}`; у подключённого вызова `applied: unknown`, итог задания в `attachedJobApplied`. Задание: не успело за `waitSeconds`, ответ `jobId` и `poll`, итог в `result` у `get_job_status`. Занятая база: отказ через 10 с с именем держателя. Повтор того же вызова подключается к живому заданию (`attachedToRunningJob`, `attachedJobStartedAt`): правка после его старта могла не попасть. `deployed:false` с `warning` «обновление не выполнено»: платформа отменила обновление. `deployed:true` при `CANCELLED`/`FAILED` (`appliedDespiteStop`): база обновлена, повторять не нужно. Перед деплоем `refreshLocal` проекта и родителя расширения + ожидание модели; в ответе `changedResources`, `relatedProjects`, `durationMs`, `updateMs`. Ответ и отказ обезличиваются. База сверяется с ассоциацией проекта: связан с другими — отказ, обходится `allowForeignInfobase: true`; ассоциации нет — деплой идёт с предупреждением. Подробно: [deploy.md](deploy.md) |
| `create_infobase_from_dt` | `project*`, `dtFile*`, `type*` (`FILE`/`SERVER`), `infobase`, `location` (FILE), `server`, `ref`, `dbms`, `dbServer`, `dbName`, `dbUser` (SERVER), `dbPassword`, `createDatabase`, `lockScheduledJobs`, `clusterUser`, `clusterPassword`, `version`, `user`, `password`, `discardProjectChanges`, `timeoutMinutes`. Первым шагом `check-dt`. SERVER: `dbName` защищён — БД с таким именем в СУБД уже есть → отказ сразу после создания, до загрузки `.dt` (регистрацию в кластере удалить без `--drop-database`, повторить с новым `dbName`) |
| `update_extensions_from_cfe` | `project*`, `extensions*` (`[{file*, name}]`), `infobase`, `updateProjects`, `user`, `password`, `discardProjectChanges`, `allowForeignInfobase`, `timeoutMinutes`. `.cfe` грузится пакетным конфигуратором с `-Extension`; `name` — имя, под которым расширение загружается (по умолчанию имя файла без `.cfe`), должно совпадать с собственным именем расширения внутри `.cfe` (иначе применение может упасть «Расширение с таким именем уже существует!»); сбой не оставляет заготовку: новое расширение удаляется, бывшее не трогается, итог `cleanup`; два проекта с одним именем расширения — отказ; проекты расширений не связываются с базой (следуют за родителем), связанный только с другой базой — `WARNING`; `discardProjectChanges: true` — полная замена их содержимого |
| `restore_infobase_from_dt` | `project*`, `dtFile*`, `infobase`, `updateExtensionProjects`, `backupTo`, `user`, `password`, `discardProjectChanges`, `allowForeignInfobase`, `lockScheduledJobs` (default true), `releaseScheduledJobs`, `timeoutMinutes`. Первым шагом `check-dt` (сигнатура `1CIBDmpF`, нулевой хвост = оборванное копирование → отказ). Серверной базе перед загрузкой, после неё и после её сбоя ставит `scheduled-jobs-deny` в кластере (`rac` к работающему `ras`, порт менеджера + 4; `ras` плагин не запускает), не вышло — отказ до загрузки (обход `lockScheduledJobs=false`); стоявший флаг оставляет, итог `scheduledJobsLock`/`scheduledJobsDenied`. Обновляет проекты расширений без своей связи с базой (или связанные с этой); прочие — `extensionProjectsOfOtherInfobases`; `discardProjectChanges: true` — полная замена их содержимого |
| `update_project_from_infobase` | `project*`, `infobase`, `user`, `password`, `discardProjectChanges`, `allowForeignInfobase`, `timeoutMinutes`. Только проекты конфигурации и расширений. Проект расширения без `infobase` берёт базу родительской конфигурации; удалённые в базе объекты удаляются и из проекта; `discardProjectChanges: true` — полная замена (вся конфигурация из базы, лишние файлы проекта удаляются); если EDT всё же ответила «изменений нет», `warning` говорит, что проект не заменён |

Задания синхронизации (инструменты выше, включая `deploy_project`): первый шаг `wait-edt-checks` ждёт фоновые проверки EDT после запуска или открытия проекта **до 10 мин** (не дождалось — `FAILED` «…повторите позже; ничего не тронуто»); у `.cfe`/`.dt` без `discardProjectChanges` второй шаг `check-projects` (отказ до загрузки: правки — в git, у `.dt` ещё `backupTo`, повторить с флагом; `deploy_project` не поможет); после загрузки любой исход обновления проекта — `deploy_project` не вызывать, `update_project_from_infobase` с `discardProjectChanges: true`. Подробно: [infobase-sync.md](infobase-sync.md).

## Metadata (41)

Инструменты СКД (`create_data_composition_schema`, `add_dcs_*`, `set_dcs_*`) принимают только `Report.X`, не `ExternalReport.X`.

| Tool | Args |
|---|---|
| `list_md_objects` | `project*`, `kind` (без учёта регистра, неизвестный — отказ), `textFilter` (имя/синоним). Знает все 19 borrow-kind'ов; на external-object проектах читает `src/` файловым сканом Для страницы задайте `offset` или `limit`. Ответ содержит `total` и `nextOffset`. |
| `get_md_object` | `project*`, `fqn*`. Возвращает в т.ч. `tabularSections` (ТЧ с колонками) и `values` (значения Enum) Для `fqn=Configuration` читает корень. В `properties` возвращает скалярные атрибуты, значения enum и заполненные карты переводов. |
| `list_interceptors` | Возвращает перехваты BSL расширения `project`. При заданном `baseProject` проверяет сигнатуры и исходный текст для `&ИзменениеИКонтроль`. Ошибки чтения и синтаксиса перечислены в `errors`. Применимость проверяет платформа. |
| `check_release_fitness` | Сверяет UUID заимствованных объектов и контролируемые типы с сохранёнными файлами основы. Требуются `project` и `baseProject`. Возвращает до 500 записей, сначала расхождения. |
| `create_md_object` | `project*`, `kind*`, `name*`, `synonym`, `comment`, `uuid`. С 1.20.0 создаются и Task/BusinessProcess/ChartOf*/ExchangePlan/DocumentJournal; не-creatable остались CommonForm и CommonPicture (нужны Form.form/файл картинки) — отбиваются с подсказкой использовать `borrow_md_object`; CommonCommand нет. Фабрика EDT включает сервер для CommonModule и стандартные команды для DataProcessor/Report. У CommonModule доступны `context` и `returnValuesReuse` ([metadata.md](metadata.md)) · `waitMarkers` |
| `create_external_object` | `project*` (проект внешних объектов), `kind*` (`ExternalDataProcessor`/`ExternalReport`), `name*`, `synonym`, `comment` |
| `import_external_object` | `project*` (external-object проект), `file*` (`.epf`/`.erf`), `overwrite` (default `false`), `timeoutSeconds` (30–3600, default 600). Импорт готового файла тем же путём, что мастер IDE (`IExternalObjectRestorer` + `IImportOperationFactory`); версия платформы и базовый проект — из самого проекта, ИБ для распаковки — база родительской конфигурации, своя связь не нужна. Имя объекта берётся из содержимого файла, не из имени файла (1.22.0) |
| `build_external_object` | `project*`, `fqn*`, `outPath*`, `timeoutSeconds`, `force` (`true` обходит блокеры, обойдённые маркеры — в `bypassedMarkers`). Предусловие: разрабатываемое приложение базового проекта на базе, иначе отказ EDT с пояснением. Сборка `.epf`/`.erf` штатным экспорт-сервисом EDT (`IExternalObjectDumper`); ИБ/учётка/версия платформы — у родительской конфигурации (`Base-Project` в `DT-INF/PROJECT.PMF`), своя связь не нужна; на время сборки ИБ блокируется. Отказывает по блокирующим маркерам объекта. `outPath` вне проекта (в `bin/` проекта — отказ). Транзиентный «already connected» первым вызовом ретраит сам Результат содержит `sizeBytes`, `modifiedAt` и `sha256`. Путь внутри проекта вызывает предупреждение об автосборке. Перед экспортом сверяются формы .mdo и каталога Forms. С `verify=true` EDT распаковывает собранный файл до замены результата. Поле `composition` содержит формы и наличие их модулей, список макетов и наличие модуля объекта. |
| `add_md_template` | `project*`, `ownerFqn*` (`<Kind>.<Name>`), `templateName*`, `synonym`, `areaName` (default = templateName), `columns` (массив ширин), `rows` (массив строк), `overwrite` (default false) В `areas` укажи массив `{name, fromRow, toRow}`. Обе границы включены, строки считаются с 1. В ячейке флаги `borderLeft`, `borderTop`, `borderRight`, `borderBottom` включают сплошные границы. · `waitMarkers` |
| `rename_md_object` | `project*`, `fqn*`, `newName*`, `dryRun`, `previewToken`, `waitSeconds`. Сначала вызови с `dryRun=true`, затем подтверди переименование по [протоколу](metadata.md#переименование-и-удаление). |
| `delete_md_object` | `project*`, `fqn*`, `dryRun`, `previewToken`, `waitSeconds`. Предпросмотр обязателен. Проверь ссылки и вызовы, затем передай полученный токен. |
| `set_md_property` | `project`, `fqn`, `property`, `value`, необязательные `path` и `waitMarkers`. Принимает корень `Configuration`, в том числе версию, поставщика и синоним расширения. Поддерживает строки, логические значения, int, long, enum и их списки. Для локализованного текста передайте строку на языке проекта или карту переводов. У регламентного задания задайте `methodName` в формате `CommonModule.Модуль.Метод`. Для флагов допустимы JSON boolean и строки `true`/`false`. У CommonModule `client` соответствует `clientManagedApplication`, `serverCallsAllowed` соответствует `serverCall`. Из ссылок поддержаны `defaultForm` и `BusinessProcess.task` по FQN. Для заимствованного свойства EDT проверяет возможность переопределения. Синоним заимствованного объекта задаётся в основе. |
| `list_attributes` | `project*`, `fqn*`. Кроме `attributes`/`dimensions`/`resources` отдаёт `tabularSections` и `values` |
| `add_attribute` | `project*`, `fqn*` (owner FQN), `name*`, `type*` (строка или массив — составной тип), `role` (`Attribute`/`Dimension`/`Resource`), `synonym`, `comment` · `waitMarkers` |
| `rename_attribute` | `project*`, `fqn*`, `oldName*`, `newName*`, `role` |
| `add_enum_value` | `project*`, `fqn*` (`Enum.X`), `name*`, `synonym`, `comment` · `waitMarkers` |
| `borrow_md_object` | Заимствовать объект, включая роль и элемент стиля, либо вложенный реквизит, табличную часть, её колонку или значение перечисления. Селекторы, например, `DataProcessor.X.TabularSection.T.Attribute.Y` и `Enum.X.EnumValue.Y`. |
| `borrow_form` | Заимствовать форму объекта. По умолчанию заимствует используемые общие картинки, элементы стиля конфигурации и значения перечислений. Параметр `cascade=false` пропускает заимствование зависимостей. |
| `check_borrowed_form_freshness` | Сравнить сохранённую BaseForm с текущей канонической копией формы основы. `fresh=false` означает, что форма основы изменилась с момента заимствования или её копия отличается. |
| `update_borrowed_form` | Обновить заимствованную форму штатным сервисом EDT. Сверяет UUID основы и расширения и возвращает `updated` и `fresh`. |
| `set_role_rights` | Изменить права роли на объект метаданных. Параметр `rights` принимает пары «имя права — true/false», `conditions` — условия RLS для выдаваемых прав. EDT проверяет допустимые права объекта до записи. Условия остальных прав сохраняются. Необязательный `setForNewObjects` меняет флаг роли. Ответ содержит число обработанных прав и условий. |
| `set_default_roles` | Задать основные роли конфигурации в указанном порядке. Параметр `roles` принимает имена или FQN ролей, пустой список очищает основные роли. Неизвестная или повторно указанная роль отменяет изменение целиком. |
| `borrow_form_pictures` | `project*`, `formFqn*` (**обязательно Form-FQN**: `Document.X.Form.Y` или `CommonForm.Y` — **не родитель**; `parentFqn` — deprecated-алиас) |
| `add_tabular_section` | Добавить табличную часть к объекту метаданных, включая обработку и отчёт. |
| `add_tabular_section_attribute` | `project*`, `tsFqn*` (`Catalog.X.TabularSection.Y`), `name*`, `type*` · `waitMarkers` |
| `add_extension_method_override` | Добавить процедуру-перехватчик (`&ИзменениеИКонтроль`/`&Перед`/`&После`/`&Вместо`) в модуль расширения. Сверяет вид метода, число параметров и передачу по значению с сохранённым модулем основы до записи. Для `generateFromBase=true` передайте в `source` пустой метод с аннотацией `&ИзменениеИКонтроль("ИмяОсновы")` и именем перехватчика. Сигнатура и тело копируются из основы. Необязательный `insertion` добавляет код в конце тела между директивами вставки. Повторная генерация существующего метода отклоняется. Настройка Eclipse `ru.fedukhin.edt.mcp.core/forbidAroundOverride=true` запрещает `&Вместо`. |
| `add_register_recorder` | `project*`, `register*` (`AccumulationRegister.X`; с 1.20.1 и `DocumentJournal.X` — регистрирует документ в журнале, односторонне), `document*` (`Document.Y`) · `waitMarkers` |
| `add_subsystem_content` | `project*`, `subsystemFqn*`, `contentFqn*` · `waitMarkers` |
| `set_constant_type` | `project*`, `fqn*`, `type*` |
| `set_md_type` | `project*`, `fqn*` (`Kind.Owner.Attribute/Dimension/Resource.Name`), `type*` (string или массив) · `waitMarkers` |
| `create_data_composition_schema` | `project*`, `reportFqn*`, `templateName` (default `ОсновнаяСхема`) В этом инструменте и операциях редактирования СКД reportFqn принимает Report.X и ExternalReport.X. |
| `add_dcs_data_set_query` | `project*`, `reportFqn*`, `dataSetName*`, `query*`, `templateName`, `dataSource` · `waitMarkers` |
| `add_dcs_field` | `project*`, `reportFqn*`, `dataSetName*`, `fieldName*`, `templateName`, `title` · `waitMarkers` |
| `add_dcs_parameter` | `project*`, `reportFqn*`, `parameterName*`, `templateName`, `valueType` (`Date`/`DateTime` ⇒ `xs:dateTime`, `CatalogRef.X` ⇒ `d4p1:`), `title` · `waitMarkers` |
| `add_dcs_calculated_field` | `project*`, `reportFqn*`, `dataPath*`, `expression*`, `templateName`, `title` · `waitMarkers` |
| `add_dcs_total_field` | `project*`, `reportFqn*`, `dataPath*`, `expression*`, `templateName`, `groupKeys` · `waitMarkers` |
| `add_dcs_dataset_link` | `project*`, `reportFqn*`, `source*`, `destination*`, `sourceExpression*`, `destinationExpression*`, `templateName`, `parameter` · `waitMarkers` |
| `set_dcs_query_text` | `project*`, `reportFqn*`, `dataSetName*`, `query*`, `templateName` |
| `add_dcs_setting_grouping` | `project*`, `reportFqn*`, `field*`, `templateName`, `variantName` (default `Основной`), `groupType` (`Items`/`Hierarchy`/`HierarchyOnly`, default `Items`) · `waitMarkers` |
| `add_dcs_setting_filter` | `project*`, `reportFqn*`, `leftField*`, `comparisonType*` (`Equal`/`NotEqual`/...), `templateName`, `variantName`, `use` (default `false`), `right`, `rightType` · `waitMarkers` |
| `set_dcs_setting_parameter_value` | `project*`, `reportFqn*`, `parameterName*`, `templateName`, `variantName`, `value` (omitted ⇒ `xsi:nil`), `valueType` (default inferred) |

## Eventlog (2)
| Tool | Args |
|---|---|
| `get_event_log_path` | **один из** `name` / `uuid`, `srvinfoDir`, `clusterPort` (для SERVER ИБ; с 1.26.0 нужны, только если каталог вне стандартных) |
| `query_event_log` | **один из** `name` / `uuid` / `logDir`, `from`, `to`, `severity[]`, `user[]`, `userUuid[]`, `application[]`, `event[]`, `session[]`, `eventContains`, `commentContains`, `metadataContains`, `limit` (≤10000), `offset`, `order` (`date_asc`/`date_desc`, default `date_asc`), `srvinfoDir`, `clusterPort` `waitForEvent=true` ожидает страницу с подходящей записью до 30 с. `waitSeconds` задаёт предел 0–180 с. `lastRecordAt` показывает время последней просмотренной записи, `maskedCount` показывает число скрытых значений. |

Для `get_event_log_path` укажите имя или UUID базы. Для `query_event_log` можно также передать путь `logDir`. Порт и каталог `srvinfo` с 1.26.0
определяются по строке соединения базы, `.lgd` не поддержан: [tests-runner.md](tests-runner.md).

`query_event_log` возвращает `partial: true`, если хвост активной `.lgp` не дочитан
(файл пишется прямо во время чтения).

## Поиск и структура BSL

| Инструмент | Назначение |
|---|---|
| `search_code` | Ищет по строкам модулей, форм и схем СКД с учётом несохранённых правок. `scope=modules\|forms\|dcs\|all`, `mode=full\|count\|files`, `regex`, `offset`, `limit`. В режиме files считаются уникальные файлы, в остальных режимах — совпавшие строки. При `complete=false` число совпадений является нижней границей. |
| `go_to_definition` | По позиции `line`, `column` в модуле `path` возвращает объявление, проект, путь и строку. Отсчёт с единицы. |
| `get_symbol_info` | По той же позиции возвращает символ, объявление и выведенные типы в средах модуля EDT. Пустая строка возвращает `symbol: null`. |
| `validate_query` | Проверяет текст в метаданных открытого проекта. Передайте `query`, `path+method`, `form+attribute` или `dcs+dataset`. Возвращает ошибки со строками и колонками, поля результата и неразрешённые источники. `PARTIAL` означает неполную статическую проверку. При загрузке модели вердикт равен null. |
| `get_module_structure` | Возвращает методы с номерами строк, признаками export и async, аннотациями, контекстом и областью, а также области и переменные модуля. `source=ast` означает разбор моделью EDT, `source=regex` — текстовый разбор. |
| `find_references` | Для `path` и `method` возвращает места вызова в индексе и AST. Для `fqn` возвращает ссылки BM и текстовые кандидаты обращений к менеджеру с меткой `managerTextCandidate`. |
| `get_call_hierarchy` | Входящие или исходящие вызовы метода. `depth` от 1 до 5, `limit` ограничивает число рёбер. Каждое ребро содержит исходный и целевой модуль и метод. |

## BSL модули (5)
| Tool | Args |
|---|---|
| `read_module` | `project*`, `path*`. Ответ: `content`, `hasBom`, `sha256`. Несохранённый редактор: `content` — текст окна, `dirtyBuffer`, `diskSha256`; открытый чистый: `editorOpen` `startLine` и `endLine` включают обе границы, отсчёт с 1. Ответ с диапазоном содержит `totalLines` и `nextStartLine`. Хеш относится ко всему модулю. |
| `write_module` | `project*`, `path*`, `content*`, `validate` (default true), `expectedHash` (sha256 из `read_module`/`write_module`: запись отказывает, если файл изменился), `mode` (`full` по умолчанию; `replace_method`/`insert_before`/`insert_after`/`append`/`search_replace` требуют `expectedHash`), `method`, `search`, `regex`, `allowMassDelete`, `dryRun`. Создаёт файл (и недостающие папки), если его ещё нет. `validated:true` подтверждает синтаксис итогового текста по штатному парсеру BSL. Для проверки разрешения имён вызовите `check_run`. BOM и перевод строки существующего файла сохраняются, `content` приводится к ним; точечные режимы остальные байты не трогают, цель не найдена или неоднозначна — отказ без записи. Потеря >50% строк или любого метода (и пустой `content` поверх существующего) — отказ без `allowMassDelete`. Несохранённый редактор — отказ. `dryRun` — `diff` и `sha256` без записи. Ответ несёт `sha256` записанного, `normalized`, `invalidCharacters`. `waitMarkers` добавляет маркеры записанного файла в пределах 20 с. Если `markersIncomplete=true`, см. `markersIncompleteReason`. `lint` содержит предупреждения о псевдонимах статических запросов с координатами в BSL. При активной синхронизации сохраняет в ZIP под `.mcp/backup` исходники с отличиями от снимка базы и новую версию модуля в `planned/`. Путь возвращается в `backupPath`. |
| `get_method` | `project*`, `path*`, `name*` |
| `list_module_methods` | `project*`, `path*` |
| `get_module_info` | `project*`, `path*` |

## Forms (11)
| Tool | Args |
|---|---|
| `list_forms` | `project*`, `parentFqn`. На внешних объектах не работает В проектах внешних объектов читает формы из папок владельцев. |
| `get_form` | Элементы, реквизиты и команды формы по FQN. `source=disk` (по умолчанию) читает Form.form, `source=model` читает модель EDT. Для страницы задайте `section=items/attributes/commands/tree`, `offset` и `limit`. Для дерева смещение считает корневые элементы. |
| `get_form_item` | `project*`, `fqn*`, `itemPath*`. Читает модель (BM) |
| `create_form` | `project*`, `parentFqn*`, `name*`, `formType` (`MANAGED`/`ORDINARY`, default `MANAGED` — закрытый список). Parent-kind'ы: Catalog, Document, DataProcessor, Report, ExternalDataProcessor, ExternalReport, InformationRegister, AccumulationRegister. Создаёт `Form.form`, пустой `Module.bsl`, `<commandInterface>` и проставляет форму основной у owner'а (kind-specific). Для внешних объектов поддерживается управляемая форма (`MANAGED`). Параметр `windowOpeningMode` задаёт режим открытия. По умолчанию справочник блокирует окно владельца, формы обработки и отчёта открываются независимо. Литерал выбирается по версии проекта. Для общей формы укажите `parentFqn=Configuration`. Кнопка может ссылаться на `CommonCommand.Имя`. |
| `add_form_attribute` | Добавить реквизит данных к существующей форме. Имя уникально среди реквизитов без учёта регистра; главный реквизит один: второй `main=true` отказ, `replaceMain=true` снимает признак (и `savedData`) с прежнего. Типы `Array`, `Structure` и прочие коллекции отказ. Для ValueTable и ValueTree параметр `columns` содержит колонки с именем, типом и необязательным заголовком. У ValueList типы элементов задаёт массив `itemTypes`. Для DynamicList укажите `mainTable`, например `Catalog.Номенклатура`. Поддержаны FormattedString и DefinedType.<имя>. |
| `add_form_command` | `project*`, `formFqn*`, `name*`, `title`, `handlerName` · `waitMarkers` |
| `add_form_field` | Добавить поле формы, привязанное к пути данных. Имя уникально по всей форме без учёта регистра (командные панели и контекстные меню тоже заняты). Поле на булев реквизит формы создаётся как `CheckBoxField`, иначе `InputField`; `fieldType` задаёт вид явно (для `Объект.Флаг` тип без метаданных неизвестен, в ответе предупреждение). Колонка динамического списка (`Список.Колонка`) регистрируется в `notDefaultUseAlwaysAttributes` реквизита: без этого сборка внешнего файла падает; вложенный путь не регистрируется. На заимствованной форме сервер проверяет, выгрузит ли EDT путь. При отказе восстанавливает исходную форму. С `generateProgrammaticField=true` поле создаётся в обработчике ПриСозданииНаСервере (После), ответ содержит `creationMode=programmatic`, путь модуля и имя обработчика. |
| `add_form_group` | `project*`, `formFqn*`, `name*`, `groupType*` (`Pages`/`Page`/`UsualGroup` — закрытый список, значения `Group` НЕТ), `parentPath`, `title` · `waitMarkers` |
| `add_form_button` | `project*`, `formFqn*`, `name*`, `commandName*`, `parentPath`, `title` · `waitMarkers` |
| `add_form_table` | Добавить таблицу, привязанную к табличной части или динамическому списку. Таблица получает шапку, командную панель, строку поиска, состояние просмотра, управление поиском, подсказки и контекстные меню. Для колонки, добавленной через `add_form_field`, режим редактирования — Auto. |
| `set_form_handler` | `project*`, `formFqn*`, `event*`, `handlerName*`, `itemPath`. Прописывает связку в `Form.form` **и создаёт `Module.bsl`, если его нет**, дописывая stub-процедуру с правильной аннотацией и стандартной сигнатурой по event'у (идемпотент по имени процедуры). Возвращает `stubAdded` (boolean) и `placement` (`item` | `extInfo`): обработчик пишется в тот узел, где его держит EDT (события записи формы, `StartChoice` поля, события декораций и групп — в `extInfo`; `OnChange` поля, события таблицы — на элементе); дубль ищется в обоих узлах Параметр `region` выбирает область для заглушки. `generateStub=false` записывает только привязку. В заимствованной форме `callType` задаёт вид перехвата события. |

## Quality (5)
| Tool | Args |
|---|---|
| `check_catalog` | `filter`, `severity`, `source` |
| `check_describe` | `checkId*` |
| `project_checks` | Перечисляет эффективные настройки активного профиля. Действия `setEnabled` и `setSeverity` меняют одну проверку и возвращают состояние до и после. Параметр `profile` сверяет имя активного профиля. Для отключения проверки целостности данных требуется `confirmCritical=true`. |
| `check_run` | `project*`, `path`, `checkIds` (запуск планировщика с ними не подтверждён, результат может быть пуст: не передавай; фильтр чтения принимает и короткий код), `waitSeconds`, `clearFirst`, `limit`/`offset`/`summaryOnly`. У маркера `category`, `blocksCompile`, `blocksDeploy`, `blocksBuild`; `summary.compileBlockers` — число блокирующих деплой или сборку; `clearFirst` без `checkIds` ничего не делает; в ответе `projectOpen`, `modelReady`, `staleMarkers`, у маркера `stale` (подсказка), `warning` только при `completed:false`; закрытый проект или нет BM-модели — отказ |
| `check_list_markers` | `project*`, `path` (префикс по границе сегмента), `severity` (error/warning/info, любой регистр, список), `checkId`, `source`, `objects[]` (FQN ru/en; ответ `objectsNotFound`, `objectsUnsupported`, `unattributed`, `warning`, `pathMatched`, `filteredOutWithoutPath`). DTO маркера несёт реальный путь. `checkId` — `sourceType` или короткий код, `summary.blocker/critical` — настоящие BLOCKER/CRITICAL, `ERRORS` — `error`; у маркера `code`, `syntaxError`, `category`, `blocksCompile`, `blocksDeploy`, `blocksBuild`; `summary.compileBlockers`; `limit` (500)/`offset`/`summaryOnly`, блокирующие первыми; `waitSeconds` (0–300, по умолчанию 0): обновить проект и дождаться модели и проверок; `projectOpen`, `modelReady`, `stale` у маркера, `staleMarkers`; при `modelReady:false` список неполон (`warning`); при `waitSeconds=0` нет `refreshLocal` (правка мимо workspace не видна), `stale` не ловит зависимые модули; [триаж](deploy.md). Закрытый проект — отказ |

## Privacy — обезличивание ПДн 152-ФЗ (4)
| Tool | Args |
|---|---|
| `build_pii_catalog` | `project*` — авто-посев каталога `.mcp/pii-catalog.json` по метаданным проекта |
| `get_pii_catalog` | — |
| `set_infobase_pii_flag` | Обязательные параметры `infobase*` и `containsRealPersonalData*` задают флаг базы. `redactionEnabled` в ответе показывает, действует ли маскирование с учётом общей настройки. |
| `get_privacy_audit` | `limit` — журнал фактов обезличивания (без самих ПДн) |

При включённой настройке «Всегда скрывать персональные данные» проверяются копии ответов всех 138 инструментов. Проверьте `alwaysHidePersonalData` в `get_workspace_info`. Значение `true` действует и для баз с `containsRealPersonalData=false`. Обычные права и условия выполнения операций сохраняются.

- Значения полей с идентифицирующими данными заменяются псевдонимами или масками. Псевдонимы подходят для сопоставления записей. Не записывайте их обратно в базу.
- В `query_event_log` счётчик `maskedCount` показывает число изменённых полей. Составной комментарий с реквизитами доставки может быть скрыт целиком.
- Если в копии BSL изменены строки или комментарии, ответ содержит `sourceRedacted=true` и предупреждение. Для записи выбирайте точечные правки по исходному тексту.
- Произвольный текст может содержать нераспознанные реквизиты. По возможности исключайте идентифицирующие поля при подготовке вывода.

При выключенной общей настройке действуют флаги отдельных баз и штатный фильтр 17 инструментов, помеченных `IMcpTool.returnsInfobaseData()`.

- Отладка — `get_variables`, `evaluate`, `get_stack`, `get_debug_state`, `debug_step`, `debug_resume`, `debug_pause`, `set_variable`.
- Деплой, задания и диалоги — `deploy_project`, `check_platform_verdict`, `get_job_status`, `answer_edt_dialog`.
- Журналы — `query_event_log`, `get_edt_log`, `get_agent_log`.
- Тесты — `run_tests`, `run_test_method`.

В этом режиме при включённой защите базы маскируются в том числе сообщения об ошибках и значения переменных отладчика без надёжной классификации. Признак `maskedBecause` поясняет причину скрытия.

## xUnit (8)
| Tool | Args |
|---|---|
| `create_test_module` | `project*`, `name*`, `language`, `kind` (`server`, `client`, `serverCall`; по умолчанию по суффиксу имени: «…Клиент»/«…Client» — клиентский модуль). Ответ несёт `kind` |
| `add_test_method` | `project*`, `moduleFqn*`, `methodName*` (без префикса `Тест_`, он добавляется сам), `body`. Возвращает честный `registered` + `warning`, если метод не попал в `ИсполняемыеСценарии` · `waitMarkers` |
| `list_test_modules` | `project*`, `language` |
| `get_test_methods` | `project*`, `moduleFqn*` |
| `install_test_runner` | `project*`. Имена общих модулей суффиксуются проектом (`EDT_MCP_TestRunner_Сервер_<Проект>`) — уникальность нужна на уровне ИБ; модули старого образца сносятся при установке. В проект применяется только деплоем. В проекте-конфигурации вставляет вызов первой строкой существующей `ПриНачалеРаботыСистемы` (две — отказ); если EDT считает конфигурацию нередактируемой (на поддержке) — отказ до записи, ставь раннер в расширение; подробности и дубль от прежних версий: [tests-runner.md](tests-runner.md) |
| `uninstall_test_runner` | `project*`. После снятия перепроверяет: `removed:true` только без остатков, иначе `leftovers[]` и `warning` |
| `run_tests` | `project*`, `infobase*`, `moduleFqn`, `user`, `password`, `timeoutSeconds`. С 1.26.0 работает по модулю и без фильтра, если раннер в базе обновлён; модули «…Клиент» — только `run_test_method`. Без установленного раннера (`install_test_runner`) — отказ сразу с подсказкой (1.20.0). `user`/`password` → `/N /P` для 1cv8 (без них — OS-аутентификация, иначе висит на диалоге логина). По таймауту процесс убивается принудительно → в результате `killed`, серверный вызов при этом дорабатывает. Есть `allowForeignInfobase` (по умолчанию false) — база сверяется с ассоциацией проекта |
| `run_test_method` | `project*`, `infobase*`, `moduleFqn*`, `methodName*`, `user`, `password`, `timeoutSeconds`, `allowForeignInfobase` (по умолчанию false) |

При сбое раннер указывает `diagnosis`, когда есть данные о причине. Возможные значения — `compile_error`, `auth_failed`, `safe_mode`, `modal_dialog` и `no_session`. Для теста расширения раннер читает его флаг безопасного режима в целевой ИБ. Включённый флаг указывается в тексте ошибки. Код `safe_mode` требует сообщения платформы об отказе в безопасном режиме. При таймауте на Windows раннер проверяет окна процесса до остановки. В ответе указывается число диалогов или распознанное сообщение о перемещении ИБ. `no_session` означает, что за время наблюдения журнал записывал начало сеансов, полный просмотр не нашёл подходящего Start. Для ошибки входа раннер также проверяет событие AuthenticationError с именем из профиля на том же компьютере и в том же типе клиента. В фоновом режиме код находится в `result.diagnosis` ответа `get_job_status`.

Для запуска из настроенного профиля передайте `launchConfiguration` без `user` и `password`. Параметр задаёт точное имя профиля из `list_launch_configurations`. Раннер передаёт селектор рабочей копии профиля через `run_launch_configuration`. Профиль определяет учётную запись и должен указывать на проект и базу прогона.

Для `run_tests` и `run_test_method` параметр `background=true` сразу возвращает `jobId` и `resultFile`. Результат и шаги доступны через `get_job_status`, остановка — через `cancel_job`. По умолчанию клиенту отводится 600 секунд. Диапазон `timeoutSeconds` — 30–3600 при обычном вызове и 30–14400 в фоне. Если после принудительной остановки журнал базы содержит начало сеанса, следующий прогон по той же базе проверяет его окончание и предупреждает при отсутствии подтверждения.

## Client + debug (19)
| Tool | Args |
|---|---|
| `run_client` | `infobase*`, `clientType` (`thin`/`thick`), `user`, `password`, `allowBusyInfobase`. Запуск напрямую, проект в базу не заливает; базу под замком (загрузка/деплой) не трогает: отказ с `jobId` держателя. Параметр `executeFile` принимает абсолютный путь к существующему .epf/.erf, `startupParam` задаёт значение /C. |
| `list_running_clients` | `infobase`, `clientType`, `includeForeign` (по умолчанию false — с ним в выдачу попадают процессы платформы других инстанций EDT, помеченные `foreign: true`; погасить их `stop_client` нельзя) |
| `stop_client` | `sessionId*`, `force`, `gracefulTimeoutSeconds` |
| `list_launch_configurations` | `project` (фильтр). Конфигурации EDT типа «Клиент 1С:Предприятия»: имя, проект, ИБ, `clientType` (`thin`/`thick`/`web`/`auto`), `user`, `hasPassword` (сам пароль не возвращается), версия платформы (1.21.0) |
| `run_launch_configuration` | `name*` (точное имя конфигурации), `mode` (`run`/`debug`, default `run`), `timeoutSeconds` (30–3600, default 300), `allowProjectSync`, `allowBusyInfobase` (default false). Запуск тем же кодом, что кнопка в IDE, — учётка/тип клиента/версия из конфигурации. **Перед стартом EDT заливает проект в базу, поэтому инструмент отказывает, если приложение основного проекта или любого расширения не `UPDATED` или состояние неизвестно, пока нет `allowProjectSync=true`** (отказ называет проект, `ATTR_PROJECT_NAME` и `run_client`; с флагом при неизвестном состоянии — `stateUnknown`, `warning`). Сначала `get_infobase_sync_state`, при недопустимом обновлении отложите запуск ([tests-runner.md](tests-runner.md)). Итог `launched` = `true`/`false`/`null` (неизвестно), `abandoned:true` — EDT отменила запуск без ошибки или нет ни процессов, ни целей отладки (веб-клиент не считается). При `waitSeconds=0` сервер сразу возвращает `jobId`. После истечения ожидания итог исходного запуска доступен через `get_job_status`; мгновенно умерший процесс → `warning` с exit-кодом (1.21.0) Если waitSeconds пропущен, сервер ждёт до min(timeoutSeconds, 240) секунд. |
| `debug_client` | `infobase*`, `clientType`, `user`, `password`, `stopOnError`, `allowBusyInfobase` (занятая база — отказ) |
| `stop_debug` | `debugSessionId*` |
| `list_debug_sessions` | — |
| `get_debug_state` | `debugSessionId*` |
| `set_breakpoint` | `project*`, `path*`, `line*`, `condition`. Точка на той же строке обновляется (без `condition` условие сбрасывается); в ответе `result` = `created`/`updated` |
| `list_breakpoints` | — |
| `remove_breakpoint` | `breakpointId*`. Неизвестный id: `removed=false` и `reason` |
| `get_stack` | `debugSessionId*`, `threadId*` |
| `get_variables` | `debugSessionId*`, `frameId*` |
| `evaluate` | `debugSessionId*`, `frameId*`, `expression*`. Значение до 10240 символов, обрезанное помечено `truncated=true`; `isEnabled()=false` не отменяет вычисление, при неудаче добавляется пометка |
| `set_variable` | `debugSessionId*`, `frameId*`, `variableName*`, `valueExpression*` |
| `debug_resume` | `debugSessionId*`, `timeoutSeconds` |
| `debug_pause` | `debugSessionId*` |
| `debug_step` | `debugSessionId*`, `threadId*`, `kind*` (`over`/`into`/`out`), `timeoutSeconds` |

## Типы (тип-выражения)

Используются в `add_attribute`, `set_md_type`, `set_constant_type`, `add_tabular_section_attribute`, `add_form_attribute`:

| Тип | Запись |
|---|---|
| Строка | `String(50)` (с длиной) или `String` (unlimited) |
| Число | `Number(10,2)` (precision, scale), `Number(10)` |
| Дата | `Date` |
| Булево | `Boolean` |
| УникальныйИдентификатор | `UUID` |
| ХранилищеЗначения | `ValueStorage` |
| Ссылка | `CatalogRef.Name`, `DocumentRef.Name`, `EnumRef.Name`, `ChartOfCharacteristicTypesRef.Name`, `ChartOfAccountsRef.Name`, `ExchangePlanRef.Name`, `BusinessProcessRef.Name`, `TaskRef.Name` |
| Любая ссылка | `AnyRef` |
| Составной тип | массив: `["CatalogRef.Партнеры", "CatalogRef.Контрагенты", "String(50)"]` |

`add_attribute` принимает строку или **массив строк** (составной тип). Если простой
`add_attribute` для составного не сработал — добавь атрибут с одним типом, потом
`set_md_type` массивом.
