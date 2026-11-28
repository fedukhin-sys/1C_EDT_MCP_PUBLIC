# Contributing — EDT_MCP

## Требования к окружению

- JDK 17.
- Maven 3.9+ (бинарь `mvn` не обязан быть в PATH; пример пути: `E:\Tools\maven\apache-maven-3.9.9\bin\mvn.cmd`).
- Локально установленный 1C:EDT 2026.x; target platform берёт бандлы **одной** его установки — см. `targets/default/default.target` и раздел ниже. Матрица поддерживаемых веток EDT в runtime — в [`README.md`](README.md#матрица-поддержки-1cedt).

### Пул бандлов для target platform

Общий p2-пул (`~/.p2/pool/plugins`) напрямую не годится, как только на машине стоят две
версии EDT (например, 2026.1 и 2026.2): в пуле тогда два набора бандлов с разными версиями
библиотек, компиляция проходит, а тестовый OSGi-рантайм tycho-surefire не стартует
(uses constraint violation на `com.google.common.base`, Guava 32 против 33). Поэтому
Directory-локация target-файла указывает на каталог жёстких ссылок ровно на бандлы из
`bundles.info` нужной установки. Каталог строится один раз и после каждого обновления EDT:

```powershell
./scripts/make-edt-target-pool.ps1 `
    -Installation "$env:LOCALAPPDATA/1C/1cedtstart/installations/1C_EDT 2026.1 (1)/1cedt" `
    -OutDir "$env:USERPROFILE/.p2/edt-target-2026.1"
./scripts/set-edt-pool.ps1 -TargetFile targets/default/default.target `
    -PoolPath "$env:USERPROFILE/.p2/edt-target-2026.1/plugins"
```

Жёсткие ссылки места не занимают, но должны лежать на одном томе с пулом; прав
администратора не нужно. Версию установки выбирайте ту, в которой реально работаете, —
плагин компилируется и тестируется против неё.

## Сборка

```
mvn clean verify
```

Артефакты:
- p2 update site: `repositories/ru.fedukhin.edt.mcp.repository/target/repository/`.
- Тестов: **2722, 0 failures, 11 skipped** (прогон 2026-11-28). Unit + integration с полным MCP SSE handshake; 11 `@Ignore` — Jackson LinkageError под tycho-surefire, headless-xtext ограничения и тест, который включается в T86; см. javadoc на самих классах. Число растёт с каждым PR — источник истины всегда вывод `mvn verify`, а не эта строка.

## Структура

15 bundles (13 tool-бандлов + `core` + `ui`) + feature + p2 repo + target platform:

- `bundles/ru.fedukhin.edt.mcp.core` — Bearer auth, embedded Jetty 12 (EE10), MCP SDK SSE servlet, tool registry, lifecycle, Guice wiring (`com._1c.g5.wiring`).
- `bundles/ru.fedukhin.edt.mcp.tools.edt` — workspace/project tools, `IV8ProjectManager` + `IRuntimeVersionSupport`.
- `bundles/ru.fedukhin.edt.mcp.tools.bslsem` — поиск по исходникам и чтение структуры BSL через модель EDT.
- `bundles/ru.fedukhin.edt.mcp.tools.bsl` — BSL-модули, regex-парсер (Xtext-путь не используется, см. Stage 2 spec).
- `bundles/ru.fedukhin.edt.mcp.tools.infobase` — `IInfobaseManager`, `IInfobaseAssociationManager`, `IInfobaseSynchronizationManager`, `IResolvableRuntimeInstallationManager` + `IRuntimeComponentManager`.
- `bundles/ru.fedukhin.edt.mcp.tools.eventlog` — парсер `.lgf`/`.lgp` (legacy text v2.0), `EventLogLocator` для FILE/SERVER ИБ.
- `bundles/ru.fedukhin.edt.mcp.tools.client` — `IResolvableRuntimeInstallationManager` + in-memory `@Singleton ClientProcessRegistry`.
- `bundles/ru.fedukhin.edt.mcp.tools.debug` — `IBslBreakpointFactory`, `IBreakpointManager`, `DebugPlugin` listener, `@Singleton DebugSessionRegistry`, `DebugStateReader`.
- `bundles/ru.fedukhin.edt.mcp.tools.md` — BM Framework (`IBmModelManager`, `IBmTransaction`) + DOM-route для `.mdo` + `.dcs` editor.
- `bundles/ru.fedukhin.edt.mcp.tools.form` — read + write `Form.form` (XDTO) для CommonForm и nested-form объектов.
- `bundles/ru.fedukhin.edt.mcp.tools.quality` — validator/marker API.
- `bundles/ru.fedukhin.edt.mcp.tools.tests` — xUnitFor1C-каркас (создание CommonModule + методов).
- `bundles/ru.fedukhin.edt.mcp.tools.testrun` — auto-run xUnitFor1C под живой ИБ (`ManagedApplicationModule` handler + `1cv8.exe ENTERPRISE`).
- `bundles/ru.fedukhin.edt.mcp.tools.privacy` — управляющий контур обезличивания ПДн 152-ФЗ (каталог ПДн, per-infobase флаг, журнал). Сам редактор — `ru.fedukhin.edt.mcp.core.privacy`.
- `bundles/ru.fedukhin.edt.mcp.ui` — `AbstractUIPlugin`, preference page, команды, status-bar.

Tools регистрируются через extension point `ru.fedukhin.edt.mcp.core.tool` — пример в `bundles/ru.fedukhin.edt.mcp.tools.edt/plugin.xml`.

## Implementation notes

- MCP SDK: `io.modelcontextprotocol.sdk:mcp-core:1.1.2` (+ `mcp-json-jackson2`).
  `McpJsonMapper` и `JsonSchemaValidator` передаются явно — SDK ServiceLoader / OSGi DS-путь нестабилен под tycho-surefire.
- Target platform — `<location type="Directory">` на пул одной локальной установки 1C:EDT 2026.x (см. «Пул бандлов для target platform»; онлайн p2 InstallableUnit-режим не разруливает EDT + Eclipse 2023-12 + Xtext set).
- Длинные операции — фоновые задания `ru.fedukhin.edt.mcp.core.jobs` (`McpJobs` — синглтон процесса, как `PrivacyState`): инструмент берёт межпроцессный замок базы, запускает Eclipse Job и сразу отвечает `jobId`; замок снимает само задание. Итог — `get_job_status`. Тесты заданий используют `JobLauncher.synchronous()`.
- Операция, которая обычно короткая, но бывает длиннее обрыва транспорта (`deploy_project`, `open_project`, `close_project`), — задание с синхронным ответом: `McpJobs.attachOrStart` и `JobAnswers.answer`, для базы `InfobaseJobs.startAndWait`. Повтор идентичного вызова подключается к живому заданию; ключ подключения наружу не выдаётся, адрес задания только `jobId`.
- Маркеры проверок классифицирует один класс, `MarkerClassifier` (`tools.quality.internal`): `category`, `blocksDeploy`, `blocksBuild`; `blocksCompile` в ответе — «блокирует деплой или сборку», `summary.compileBlockers` считает по нему. Деплой (`DeployPrecheck`) и сборка внешнего объекта (`BuildPrecheck`) берут решения только оттуда: новый текст маркера добавляется в таблицу классификатора и в `MarkerClassifierTest`, а не в место вызова. Порядок правил: `syntaxError`, короткий код проверки (по суффиксу), вкладчик `v8codestyle` (никогда не компиляция), источник маркера, текст сообщения (ru/en), сырая серьёзность. Тексты, которых нет на живых снимках, помечены в `CHANGELOG` как «не проверено живьём».
- Защита записи. Правка `.mdo`, `.form`, `.dcs`, `.bsl` идёт через `FileEditLocks.withLock` (замок на файл, предел 30 с, ключ — каноническое расположение без регистра; в Guice не биндится), перед ней — `EditGate` (редактируемость по `IModelEditingSupport`, рефлексией) и проверка несохранённого редактора (`EditorBuffers`, `OpenEditors`). Новый инструмент, который читает файл и пишет его обратно, обязан делать это внутри `edit(...)` редактора, иначе `SourceRatchetTest` (`domEditorsReadAndWriteUnderLock`, `everyMutationGoesThroughGate`) упадёт; исключения перечислены с причиной в `UNGATED_WRITES`. Инструменты на BM-транзакциях (`set_md_property`, `rename_*`, `create_form`) замок не берут: файл пишет сам EDT.
- Ожидание, которое может зависнуть (модель BM, `refreshLocal`, запись в `workspace.run`), идёт через `Bounded.call` с абсолютным сроком: поток-демон, два вида отказа («не начато» и «исход неизвестен, вслепую не повторять»). Прямой `waitModelSynchronization` в инструментах не вызывать — `BmSyncWaiter.awaitModel`/`refresh`.
- Тесты, которым нужен свободный порт, не берут его через `new ServerSocket(0)` и не рассчитывают на `порт+1`: Windows выдаёт временные порты подряд, поэтому соседний порт — именно тот, который следующим займёт чужой процесс. Занимайте порты сокетами теста (`McpHttpServicePortRangeTest.occupyConsecutive`) и не проверяйте точный номер.
- API синхронизации v2 (`IInfobaseSynchronizationStateManager` и т.п.) нельзя биндить в Guice: на EDT без него упадёт инжектор всего бандла. Классы, которые биндятся, обязаны загружаться и линковаться и без API v2, а тип грузится в двух случаях: (1) Guice при создании инжектора читает рефлексией сигнатуры конструкторов, методов и полей — v2-типов в них быть не должно; (2) верификатор при линковке класса проверяет присваиваемость — значение передаётся, возвращается или сохраняется туда, где ожидается тип с **другим** именем (так `HeadlessInfobaseChangesResolver`, переданный в параметр `IInfobaseChangesResolver`, заставил бы загрузить интерфейс). `checkcast`, вызовы методов (`invoke*`) и class-литералы (`ldc`) резолвят тип лениво, при первом исполнении. Образец ленивого доступа — `SyncV2`; вызов `retrieveInfobaseChanges` с обработчиком живёт в небиндящемся `HeadlessInfobaseChangesResolver`. Проверка — `ProjectFromInfobaseUpdaterLinkageTest`: прячет от загрузчика `sync.v2.*`/`IInfobaseChangesResolver`, заново определяет классы бандла и линкует каждый класс из `ToolsInfobaseModule` (список — из class-литералов модуля). Внутренний (не API) метод EDT — только рефлексией, без статических ссылок, а сбой — причина в предупреждении, не исключение: образец — `SyncV2.markSynchronized` (`getDelegate()` → `forceEdtSynchronization`, отметка проекта синхронизированным после обновления из базы). Классы значений, которых может не быть на старой ветке (`EdtResourceMetadata` — значения default-методов `IResourceStoreManager`), в биндящихся классах не называть вовсе: снимки подписей держатся как `Map<String, ?>` и сравниваются `Objects.equals`. Службу, чья регистрация на старой ветке не проверена (`IResourceStoreManager`), в Guice не биндить и в `@Inject`-конструктор не брать — иначе упадёт создание класса, и инструменты молча пропадут из tools/list вместо понятного отказа: брать лениво (`ServiceAccess` в момент вызова, держать как `Object`, шов `Supplier<Object>` для тестов — как `ProjectFromInfobaseUpdater`). Тест линковки прячет весь пакет `dt.core.resource` и сверяет параметры `@Inject`-конструктора `ProjectFromInfobaseUpdater` и привязки модуля.
- Внутренние (не API) члены EDT, на которые опирается бандл `tools.infobase`, — только рефлексией (без статических ссылок и без упоминания в сигнатурах и полях биндящихся классов); сбой — «не сделано» с причиной по-русски, не исключение. Все — в пакете `com._1c.g5.v8.dt.internal.platform.services.core.infobases.sync.v2` (`dt.platform.services.core`), сверены `javap -p` в 2026.1 (core 23) и 2026.2 (core 24) — одинаковы:
  - `InfobaseSynchronizationStateManager.getDelegate()` → `InfobaseSynchronizationStateManagerDelegate.forceEdtSynchronization(InfobaseReference, IProject)` (оба публичные) — `SyncV2.markSynchronized`, отметка проекта совпадающим с базой после обновления из базы (L8). Фолбэк — проект не отмечен, предупреждение с причиной;
  - у того же делегата `private` `calculateStoreProject`, `initLockStatesIfAbsent`, `findOrCreateProjectInfobaseSynchronizationStateHolder`, `lockInfobaseState`, `unlockInfobaseState` и поле `lock`; у держателя `…Delegate$ProjectInfobaseSynchronizationStateHolder` (пакетный класс) поля `state` и `synchronizationStore`; `InfobaseSyncState` — публичный конструктор `(long, String, Map, Map, String)`, геттеры, статический `UNDEFINED`; `InfobaseSynchronizationStateStore.writeEdtSyncrhonizationState`, `getMainPlatformResourceVersionsPath`, `getExtensionPlatformResourceVersionsPath`; природа `com._1c.g5.v8.dt.core.V8ExtensionNature` — `SyncV2.forceRecheck` → `EdtSyncStateRecheck` (в Guice не биндится): перед каждым обновлением проекта из базы — пустой идентификатор поколения данных в записанном состоянии, при полной замене ещё и перенос `ConfigDumpInfo` пары в сторону (`<имя>.mcp-prev`; F4: иначе EDT отвечает «изменений нет», не сравнивая конфигурацию). После забора `SyncV2.settleDumpInfo` → `EdtSyncStateRecheck.restore` под теми же замками: полной перезагрузки не было — копия возвращается на место (EDT записала свой — остаётся её), была — копия удаляется (fix round 9). Порядок — шаг в шаг как `forceEdtSynchronization`. Фолбэк — обновление идёт как раньше, при `NO_CHANGES` — предупреждение с причиной; копию не вернуть — предупреждение «ни разу не синхронизированным… перезапустите EDT».
  - только чтение — `get_infobase_sync_state` → `EdtSyncSnapshot` (в Guice не биндится): у того же делегата `calculateStoreProject` и `findProjectInfobaseSynchronizationStateHolder` — **только поиск** держателя, НЕ `findOrCreate…` (без держателя EDT считает пару «грязной»; созданный диагностикой держатель поменял бы её ответ); копия карт `InfobaseSyncState.getEdtResourceMetadata` / `getExtensionSyncStates` / `getTimestamp` — под монитором `lock`, снимок на диске — публичный `InfobaseSynchronizationStateStore.readState()` (свой замок чтения), вне монитора. `hasSynchronizationInfo` чтение не зовёт: для проекта расширения он идёт через `getExtensionPlatformResourceVersionsPath`, а тот создаёт каталог `ext/<проект>`. Итог запуска клиента — публичный `com.e1c.g5.dt.applications.IApplicationManager.getUpdateState(приложение)` (за ним `InfobaseApplicationProvisionDelegate.getUpdateState`), но без `Import-Package`: сервис — из OSGi-реестра по имени класса через контекст своего бандла (оттого у `tools.infobase` `Bundle-ActivationPolicy: lazy`: без неё EDT бандл не активирует — в `bundles.info` autostart=false — и `getBundleContext()` = `null`), методы — рефлексией (`EdtApplicationState`). Приложение НЕ берётся из `getApplications`/`findApplication…` — их `initIfNeeded` назначает и сохраняет в настройках порт отладки; его собирают как EDT: тип с id `com.e1c.g5.dt.applications.type.infobase` из `getApplicationTypes()` и публичный конструктор внутреннего `com.e1c.g5.dt.internal.applications.infobases.InfobaseApplication(String, IApplicationType, InfobaseReference, IProject)` (класс — загрузчиком бандла `com.e1c.g5.dt.applications.infobases`). Сверка с настоящими бандлами — `EdtApplicationsContractTest` (у тестов они — `Require-Bundle …;resolution:=optional`). Mockito в рантайме тестов типы `org.osgi.framework` не мокает — OSGi-контекст в тестах на `java.lang.reflect.Proxy`.
  Новая ветка EDT — сверить `javap -p` этих классов; юнит-тесты — подделки с теми же именами членов (`SyncV2Fakes`), настоящую EDT они не заменяют: после смены ветки нужен живой прогон сценария 3. Члены, на которые опирается чтение снимка, сверяет с настоящими классами target platform `EdtSyncInternalsContractTest` (`Bundle.loadClass`).
  - Не рефлексия, но то же внутреннее поведение EDT — «шлюз» соединения с базой (fix round 7): `DesignerSessionInfobaseConnection.externalChangesCheckRequired` после каждого забора `false`, и EDT отвечает `NO_CHANGES`, не спрашивая базу; `true` его делает только закрытие сеанса агента конфигуратора (слушатель `closed()`). Поэтому `ProjectFromInfobaseUpdater` перед каждым забором вызывает `ThickClientOps.releaseDesignerSession` — публичный `IDesignerSessionThickClientLauncher.closeDesignerSession` под замком базы. Фолбэк — сбой закрытия: `ConfigDumpInfo` не трогается, при `NO_CHANGES` — предупреждение с причиной. Закрытие без ошибки открытого шлюза не доказывает (флаг снаружи не виден), а сбой самой проверки `isFlowActive` — fail-closed: сеанс не закрывается (fix round 9). Новая ветка EDT — проверить в трассировке (`/trace/infobase`), что у забора после обновления `requiresSynchronization=true`.
  - Фоновая проверка EDT после запуска или открытия проекта (fix round 8, L9) — задание `com._1c.g5.v8.dt.internal.platform.services.core.infobases.sync.InfobaseSynchronizationManager$ProjectSynchronizationStateUpdateScheduler$SynchronizationStateUpdateJob` (в 2026.1 и 2026.2 — один класс, наследник `Job`, без правила планирования). `EdtSyncStateJobs` узнаёт его ТОЛЬКО по имени класса строкой (`Job.getJobManager().find(null)`, затем `Job.join` с пределом) — первым шагом каждого задания и в начале обновления проекта; `SyncV2.awaitNoActiveFlow` — спящий опрос `isFlowActive` перед закрытием сеанса агента, сбросом и отметкой. Фолбэк: класс переименован в новой ветке — ждать просто нечего (защита от столкновения пропадёт, но ничего не сломается); проверить `unzip -l` бандла `dt.platform.services.core` при смене ветки.
- Пакетный `1cv8` из Java (`DesignerBatch`, `RuntimeCli`): ключ и значение — **отдельными элементами** команды (`"/N", "Имя Фамилия"`, `"/F", "<каталог>"`), как их собирает сама EDT. `ProcessBuilder` JDK 17 (legacy-режим) берёт элемент с пробелом в кавычки целиком, и слитный `/N"Имя Фамилия"` 1cv8 не понимает. `importCfToInfobase` исполнителя EDT не передаёт `-Extension` (грузит `.cfe` как основную конфигурацию) — расширения загружает `ThickClientOps.loadExtension` через `DesignerBatch`, закрыв сеанс агента EDT на базе и добавив то же, что исполнитель EDT добавляет к каждой операции: «Дополнительные параметры» базы (`/UC…`, `/Z…`) и `/WA -`/`/WA +` с учётными данными.
- Расходящееся между ветками EDT платформенное API (`IInfobaseSynchronizationManager`: `resolveInfobaseChanges`, `isConnected`, `updateInfobase`; `SyncStateProbe` так же зовёт и `getEqualityState`) вызывается только через рефлексию с фолбэком — компилируемся против core 23, но обязаны работать и на core 18/19. Прямой вызов такого метода = `NoSuchMethodError` на 2023.x. Тесты фолбэка — подменой `protected`-обёртки в подклассе (отсутствие метода в юнит-тесте не сымитировать).
- Раннер тестов (`tools.testrun`). Параметр запуска `1cv8 ENTERPRISE /C` — селектор `EDT_MCP_TESTS=mode=<MTD|MOD|ALL>;rf=<base64 пути результата>[;mod=…][;mtd=…][;run=<серверный модуль раннера>][;lst=<base64 пути списка тестов>]` (`TestSelectorEncoder`; разбирает его клиентский модуль раннера из `BslRunnerTemplates.clientModuleBody`). Для MOD/ALL список «Модуль.Метод» собирает `TestCatalog` по исходникам проекта (текста модулей в рантайме 1С нет) и пишет файлом рядом с файлом результата: в `/C` он может не поместиться, а читает его клиент — у серверного процесса 1С может не быть доступа к `%TEMP%` пользователя. Обработчик старта есть у каждого раннера базы, поэтому `run` — адресат: раннер с другим именем серверного модуля выходит, без ключа (селектор старого плагина) исполняет, как раньше. Неизвестные ключи раннер пропускает — новый ключ в селектор добавлять можно, но раннеры в базах обновятся только повторным `install_test_runner` (переписывает модули, отличающиеся от шаблона не только переводами строк и BOM) и `deploy_project`. Шаблон клиентского модуля — единственный источник текста раннера: правка руками в базе сотрётся при обновлении, поэтому протокол клиентских тестов (модули «…Клиент», `EDT_MCP_ASYNC`, `ЗавершитьКлиентскийТест`) живёт в шаблоне.
- Ожидание прогона (`TestRunnerLauncher`): процесс идёт под наблюдателем `ProcessRunner.Watch` — `DefaultProcessRunner` ждёт выхода порциями по секунде (блокирующий `waitFor` с пределом, не холостой цикл) и между ними спрашивает наблюдателя. Тот останавливает процесс, когда файл результата разобран и клиент не закрылся за 30 с, или когда `SessionErrorProbe` нашёл в журнале регистрации `_$PerformError$_` сеанса прогона и за 30 с результата не появилось. Свой сеанс — по `_$Session$_.Start` после запуска: приложение `1CV8`/`1CV8C`, компьютер (`COMPUTERNAME`/имя хоста), пользователь `/N`. Журнал читается только дописанный: размеры партиций запоминаются перед запуском, чтение — с первой записи после этого места (запись `.lgp` начинается с новой строки `{ГГГГММДДччммсс,`), справочник `1Cv8.lgf` перечитывается каждый раз. Журнал не найден (`.lgd`, нет доступа к `srvinfo`) — детектора нет, прогон как раньше. Убитый клиент оставляет сеанс на сервере 1С до засыпания и держит лицензию — отсюда большие запасы, а не мгновенная остановка.
- Аргументы вызова проверяет `ArgumentGuard` (core) по `inputSchema` инструмента: неизвестное имя — отказ, типы приводятся по схеме (`"true"` у boolean, `"5"` у integer). Привычное, но неверное имя можно снабдить подсказкой через `IMcpTool.unknownArgumentHint` (пример — `add_attribute`: `synonym`/`comment` → `set_md_property`). Объявленный в схеме аргумент обязан читаться в коде (`ToolArgumentsSweepTest`).
- Ратчеты в `tests/.../contract/`: схемы инструментов сверяются с `tools-list.golden.tsv` (после смены схемы — `scripts/gen-tools-golden.ps1`), кириллическая регулярка требует `(?U)`, `catch` вокруг рефлексии не глотает ошибку (`SourceRatchetTest`). Перед коммитом с рефлексией: `python -I scripts/check-edt-api.py --pool <пул 2026.1>`; новое место вносится в `scripts/edt-reflection-registry.txt`, рост — `--write-sites`.
- Тесты используют in-memory token storage (`mcp.security.useInMemory=true`, см. parent pom tycho-surefire `<systemProperties>`); production — Equinox secure preferences.

Для изменений заимствованных форм проверяйте экспорт формы и деплой на тестовой базе. Для прав расширения отдельно проверяйте эффективное право пользователя и видимость команды в его клиентском сеансе.

При изменениях синхронизации проверяйте сохранность исходников, соседних индексов `ss/<uuid>` и состояние модели после переоткрытия проекта. Для проверки версии сравнивайте все байты PMF до и после обратного переключения.

## Релизный процесс

1. Все доки/код приведены в соответствие.
2. `mvn verify` → BUILD SUCCESS, 0 failures (skipped-тесты — только заведомые `@Ignore`, см. «Сборка»).
3. PR в `main` с описанием изменений.
4. После merge — `git tag vX.Y.Z` + `git push origin vX.Y.Z`.
5. `gh release create vX.Y.Z` (опционально с release notes).
6. Sync публичного зеркала `1C_EDT_MCP_PUBLIC` (snapshot-коммит).

## Bumping версии

Версия живёт в четырёх местах, все должны быть согласованы (иначе
`tycho-packaging-plugin:validate-version` падает):
- `features/ru.fedukhin.edt.mcp.feature/feature.xml` → `version="X.Y.Z.qualifier"`.
- `features/ru.fedukhin.edt.mcp.feature/pom.xml` → `<version>X.Y.Z-SNAPSHOT</version>`.
- `bundles/ru.fedukhin.edt.mcp.core/META-INF/MANIFEST.MF` → `Bundle-Version: X.Y.Z.qualifier`.
- `bundles/ru.fedukhin.edt.mcp.core/pom.xml` → `<version>X.Y.Z-SNAPSHOT</version>`
  (собственная версия бандла, НЕ версия `<parent>` — её не трогать).

Ядро версионируется вместе с релизом намеренно: `McpServerLifecycle.bundleVersion()`
берёт `Bundle-Version` именно этого бандла и отдаёт клиенту в `serverInfo` ответа
`initialize`, а также пишет в маячок инстанции. Пока ядро стояло на 0.1.0, клиент
видел «0.1.0» на релизе 1.22.1.

Bundle-Version остальных bundle'ов — отдельный жизненный цикл, обычно не меняется.

## Известные ограничения

- 11 тестов `@Ignore` (= `Skipped: 11` в выводе `mvn verify`), тремя группами:
  - 6 × `McpServer*IntegrationTest` + `BslAstReaderIntegrationTest` — Jackson LinkageError под tycho-surefire (Jackson 2.20 внутри `core` bundle ↔ EDT runtime classloader) и ограничения headless-xtext;
  - `Stage3cDebugLaunchProbeTest`, `InfobaseRegistryIntegrationTest`, `ClientLauncherIntegrationTest` — требуют живой IDE / 1С runtime, manual smoke only;
  - `ToolContractRatchetTest.everyToolHasReadOnlyFlagDecision` — `IMcpTool.readOnly()`/`destructive()` появляются в T86, там тест и включается.
- Публикуйте объектную схему инструмента с краткими описаниями всех параметров (до 80 символов). Альтернативные способы выбора цели описывайте в `description()` и проверяйте в обработчике. Задайте `readOnly()` или `destructive()` явно с учётом всех режимов. Эталон и бюджет проверяют опубликованный контракт.
- `add_use_as_is_reference` отвергнут как broken (revert `b9811b1`); use-as-is CommonForm ⇒ обязательный `borrow_md_object` flow (full inline-borrow).
- `extend_form_attribute_type` отменён 19.05.2026. Для нового поля заимствованной формы `add_form_field` проверяет сохранение привязки при экспорте EDT. Если экспорт исключает путь, используйте `generateProgrammaticField=true` для создания поля в обработчике ПриСозданииНаСервере (После).

## Несколько инстанций 1C:EDT на одной машине

Плагин рассчитан на параллельную работу нескольких запущенных 1C:EDT.

- **Порт** — не одно значение, а диапазон (`port` … `portRangeEnd`, по умолчанию
  3001–3006). Инстанция при старте занимает первый свободный. Подобранный порт
  **нельзя** записывать обратно в настройки: на ключи `port` и `portRangeEnd` висит
  `IPreferenceChangeListener`, который перезапускает сервер, — получится каскад.
- **`~/.edt-mcp/`** — каталог межпроцессного состояния, общий для всех инстанций
  одного пользователя: `instances/` (маячки), `locks/` (замки), `privacy/`
  (флаги ПДн и журналы обезличивания). Путь переопределяется системным свойством
  `mcp.discovery.dir`; оно проставлено в `tycho-surefire`, иначе тесты писали бы
  в реальный домашний каталог.
- **Замки** — `ru.fedukhin.edt.mcp.core.ipc.InterProcessLock`, поверх
  `FileChannel.tryLock`. Блокируется **только байт 0**, метаданные держателя
  лежат со смещения 1: на Windows блокировка мандатная и залоченный диапазон не
  читается из другого процесса, а текст держателя нужен именно чужому процессу.
  Внутрипроцессный слой — `Semaphore`, а не `ReentrantLock`: последний
  реентрантен и пропустил бы повторный захват в `OverlappingFileLockException`.
- **Ключ замка для операций с базой** — информационная база, а не проект и не
  рабочая область: один проект деплоится в разные базы, разные расширения — в
  одну. Проектная сторона и так эксклюзивна, Eclipse держит OS-lock на
  `.metadata/.lock`.
- **`TypeReference` под OSGi не использовать.** Анонимный подкласс даёт
  `loader constraint violation`: вендоренный в `core` Jackson и Jackson соседнего
  бандла грузятся разными загрузчиками. Читать через `Class` и приводить руками.
