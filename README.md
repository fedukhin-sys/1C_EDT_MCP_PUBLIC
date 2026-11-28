# EDT_MCP

EDT_MCP 1.38.0 подключает MCP-клиент к рабочей области 1C:EDT. Сервер предоставляет 138 инструментов для работы с метаданными, формами, BSL, тестами и информационными базами.

Перед обновлением типовой конфигурации можно проверить заимствованные объекты и перехваты расширения, затем испытать пару CF и CFE на установленной платформе в одноразовой базе. Для тестовых прогонов поддерживается запуск через настроенный профиль EDT. [Каталог инструментов](docs/tools.md) · [История изменений](CHANGELOG.md)

При деплое расширения сервер снимает безопасный режим и защиту от опасных действий. Проверьте `extensionProtections.safeMode` и `extensionProtections.unsafeActionProtection` в результате задания. То же поведение действует для тестового расширения уже при первом деплое.

## Быстрый старт

От установки плагина до первого вызова MCP-инструмента из Claude Code / Claude Desktop / любого MCP-клиента. Сборка из исходников не нужна — плагин ставится из готового update site (для разработки из исходников см. раздел [Сборка из исходников](#сборка-из-исходников)).

### 1. Установить 1C:EDT

**1C:EDT 2026.x** (рекомендуется, основная среда разработки плагина) — [edt.1c.ru](https://edt.1c.ru/).
Ветки 2023.x–2025.x поддерживаются dual-version-кодом, см. [матрицу](#матрица-поддержки-1cedt).
Для редактора управляемых форм нужна JVM с JavaFX, совместимая с установленной версией EDT. Для сборки плагина из исходников нужны JDK 17 и Maven.

#### Матрица поддержки 1C:EDT

Плагин собирается против API EDT 2026.x, но расходящиеся места платформенного API
(`IInfobaseSynchronizationManager.resolveInfobaseChanges`, `.isConnected`, `.updateInfobase`)
вызываются через рефлексию с фолбэком — то есть один и тот же артефакт рассчитан на обе ветки.

| Ветка EDT | `dt.platform.services.core` | Статус |
|---|---|---|
| 2026.1 и 2026.2 | 23 и 24 | Проверены запуск сервера и работа с проектом в отдельных установках EDT |
| 2025.x, 2024.x, 2023.x | 18, 19 | Ожидается работоспособной, **live-smoke не проводился** |

Про ветку ≤2025.1: до v1.18.0 `deploy_project` был на ней неработоспособен —
`isConnected` и `resolveInfobaseChanges` отсутствуют/расходятся по сигнатуре в core 18/19
и давали `NoSuchMethodError` / `ClassCastException`. Обе точки закрыты рефлексией в v1.18.0,
но подтверждения на живой 2023.x пока нет — если вы работаете на этой ветке, рассчитывайте
на неё как на «ожидается, не проверялось».

Инструменты сценариев `.dt`/`.cfe` — `create_infobase_from_dt`, `restore_infobase_from_dt`,
`update_project_from_infobase` и `update_extensions_from_cfe` с обновлением проектов — берут
API синхронизации v2 и требуют 1C:EDT 2026.1 или новее. На более старых ветках они отвечают
понятной ошибкой, остальные инструменты работают как прежде. Диагностика `get_infobase_sync_state`
отвечает и там: значения, которым нужно API v2 (`projectDirty`, `details`), а на core 18/19 без
`isConnected` — ещё и `connected`, `updateState`, `computedUpdateState`, приходят `null` с причиной.

Целевая платформа собирается из локально установленного EDT (см. `targets/default/default.target`).

### 2. Установить плагин из update site

В 1C:EDT: **Help → Install New Software → Add…**, в поле *Location* вставить URL и нажать **Add**:

```
https://fedukhin-sys.github.io/1C_EDT_MCP_PUBLIC/
```

Отметить **EDT MCP** → Next (EDT сам разрешит зависимости) → принять лицензию (Apache 2.0) → Finish → рестарт IDE.

После рестарта в правом нижнем углу появится статус-бар `MCP: stopped`.

Обновление позже — тем же диалогом (**Help → Check for Updates**): EDT подтянет свежую версию из того же URL.

> Альтернатива (офлайн): скачать ZIP из [Releases](https://github.com/fedukhin-sys/1C_EDT_MCP_PUBLIC/releases) и **Add → Archive…**.

### 3. Настроить и запустить

**Window → Preferences → EDT MCP**:
- **Port (range start)** — начало диапазона портов SSE (по умолчанию `3001`);
- **Port range end** — конец диапазона включительно (по умолчанию `3006`). EDT запоминает порт рабочей области в `~/.edt-mcp/port-pins.json`. При перезапуске возвращается на него, если он доступен в настроенном диапазоне. Чтобы закрепить фиксированный порт, задайте конец диапазона равным началу;
- **Auto-start on IDE launch** — автозапуск при старте IDE (по умолчанию выкл);
- **Bearer token** — read-only, нажать **Regenerate token** для генерации первого токена и скопировать значение в безопасное место (например `~/.edt-mcp-token`).

Запустить: **Window → EDT MCP → Start** (или клик по статус-бару). Статус становится `MCP :3001 ●` (зелёный).

### 4. Проверить, что работает

Через `curl` (любой MCP-клиент достаточно, чтобы убедиться что сервер отдаёт SSE-handshake):

```bash
curl -N -H "Authorization: Bearer <token>" http://127.0.0.1:3001/mcp/sse
```

Ожидаем первое событие `event: endpoint` с URL для POST-сообщений. Без токена — `401 Unauthorized`.

Через MCP Inspector:

```bash
npx @modelcontextprotocol/inspector --transport sse \
    --url http://127.0.0.1:3001/mcp/sse \
    --header "Authorization: Bearer <token>"
```

В разделе Tools должно быть **138 инструментов**.

### 5. Подключить из MCP-клиента

#### Claude Code

```bash
claude mcp add --transport sse edt-mcp http://127.0.0.1:3001/mcp/sse --header "Authorization: Bearer <token>"
```

В каталоге, где выполнена команда, проверьте подключение через `claude mcp get edt-mcp`, затем вызовите `list_projects`. [Документация Claude Code](https://code.claude.com/docs/en/mcp#option-2-add-a-remote-sse-server)

#### Claude Desktop

Откройте настройки разработчика Claude Desktop и выберите **Edit Config**. Для локального сервера в EDT потребуется Node.js с `npx`. В `claude_desktop_config.json` добавьте процесс `mcp-remote`, который соединяет stdio клиента с SSE в EDT.

```json
{
  "mcpServers": {
    "edt-mcp": {
      "command": "npx",
      "args": [
        "-y", "mcp-remote@0.17.2", "http://127.0.0.1:3001/mcp/sse",
        "--transport", "sse-only", "--header", "Authorization:${EDT_AUTH_HEADER}"
      ],
      "env": { "EDT_AUTH_HEADER": "Bearer <token>" }
    }
  }
}
```

Укажите порт своей рабочей области и подставьте токен EDT вместо `<token>`. На Windows пробел после `Bearer` должен оставаться в значении переменной окружения. Перезапустите Claude Desktop и проверьте подключение вызовом `list_projects`. [Документация mcp-remote](https://github.com/punkpeye/mcp-remote#custom-headers)

#### Свой MCP-клиент / smoke-тест

Минимальный JS-клиент описан в [скилле `edt-mcp`](.claude/skills/edt-mcp/SKILL.md#smoke-harness). Подключение: SSE на `/mcp/sse` → ловим `event: endpoint` → POST в `/mcp/messages?sessionId=…` с JSON-RPC. Авторизация — `Authorization: Bearer <token>` в каждом запросе.

### Что делать дальше

- Полный каталог инструментов с описанием — [`docs/tools.md`](docs/tools.md).
- Практический справочник по работе из MCP-клиента (рецепты, известные баги, workaround'ы) — [`.claude/skills/edt-mcp/SKILL.md`](.claude/skills/edt-mcp/SKILL.md).
- Паттерны построения отчётов на СКД — [`.claude/skills/edt-skd/SKILL.md`](.claude/skills/edt-skd/SKILL.md).

---

## Статус-бар и управление сервером

- `MCP: stopped` / `MCP: starting` — серый;
- `MCP :<port> ●` — зелёный;
- `MCP: error` — красный, tooltip содержит причину.

Клик по статус-итему открывает страницу Preferences. В меню `Window → EDT MCP` доступны явные команды **Start / Stop / Restart**. Смена порта или конца диапазона в Preferences автоматически перезапускает сервер.

## MCP tools

Полный актуальный список — [`docs/tools.md`](docs/tools.md). Группировка:

| Bundle | Назначение | Кол-во |
|---|---|---|
| `tools.edt` | Workspace и проекты | 13 |
| `tools.bsl` | Модули BSL | 5 |
| `tools.bslsem` | Поиск, навигация по символам BSL и проверка запросов | 7 |
| `tools.infobase` | Информационные базы и развёртывание | 23 |
| `tools.eventlog` | Журнал регистрации | 2 |
| `tools.client` | Запуск клиента 1С | 5 |
| `tools.debug` | Отладка BSL | 14 |
| `tools.quality` | Проверки качества кода | 5 |
| `tools.md` | Редактирование метаданных | 41 |
| `tools.form` | Формы | 11 |
| `tools.tests` | Каркас тестов xUnitFor1C | 4 |
| `tools.testrun` | Запуск тестов xUnit | 4 |
| `tools.privacy` | Обезличивание ПДн (152-ФЗ) | 4 |
| **Итого** | | **138** |

## Несколько инстанций 1C:EDT одновременно

Рабочая область Eclipse — величина процессная: сервер одной инстанции видит
только свои проекты. Поэтому работа с несколькими конфигурациями сразу — это
несколько запущенных 1C:EDT, у каждой свой MCP-сервер на своём порту.

**Порты разводятся сами.** Настройка задаёт диапазон (по умолчанию 3001–3006),
при старте EDT сначала пробует сохранённый порт рабочей области, затем свободные порты диапазона. До 1.23.0 порт был один, и
вторая инстанция молча оставалась без MCP-сервера, упав `BindException`.

**Как найти нужную.** Каждая живая инстанция пишет
`~/.edt-mcp/instances/<pid>.json`:

```json
{ "pid": 13204, "port": 3002, "bindHost": "127.0.0.1",
  "sseUrl": "http://127.0.0.1:3002/mcp/sse",
  "workspacePath": "E:/Projects/Demo", "workspaceName": "Demo",
  "projects": ["Demo"], "version": "1.23.3.202608181110", "startedAt": "2026-08-18T05:42:00Z" }
```

Поле `version` — версия ядра плагина с квалификатором сборки, который проставляет
сборка; сама версия совпадает с номером релиза.

Читать файл нужно **со смещения 1**: нулевой байт занят замком присутствия и у
живой инстанции на Windows недоступен для чтения — `JSON.parse` всего файла упадёт.

Файл существует, пока жив процесс: на нём удерживается блокировка, которую ОС
снимает при крахе, поэтому осиротевшая запись отличается от живой механически —
без эвристик по PID. Клиент читает каталог и по имени проекта выбирает порт.

**Конфигурация клиента.** Объявите слоты один раз, по одному на порт диапазона:

```jsonc
{ "mcpServers": {
    "edt-1": { "type": "sse", "url": "http://127.0.0.1:3001/mcp/sse",
               "headers": { "Authorization": "Bearer <token>" }, "timeout": 1800000 },
    "edt-2": { "type": "sse", "url": "http://127.0.0.1:3002/mcp/sse", "…": "…" }
} }
```

Слот — это порт, а не проект: соответствие плавающее, новый проект не требует
правки конфига. Токен один на всех — он хранится per-user, а не per-workspace.
Неподнятые слоты ничего не стоят: инструменты приходят только от подключённых
серверов. Поле `timeout` обязательно, иначе долгий `deploy_project`
упрётся в пятиминутное idle-окно клиента.

**Как сервер сообщает, кто он.** В ответе `initialize` приходит
`serverInfo.title` вида `EDT_MCP @ Demo`, а первый абзац `instructions` называет
рабочую область и открытые проекты. Проверить после подключения —
`get_workspace_info`: он отдаёт `root`, `projects`, `port` и `pid`.

**Что защищено от гонок.** Монопольные операции берут межпроцессный замок, и
ключ подбирается под ресурс, за который идёт борьба: информационная база —
`deploy_project`, `run_tests`, `run_test_method`; проект и выходной файл —
сборка и импорт внешних объектов; порт сервера отладки — `debug_client`; список
информационных баз — `create_infobase`. Отказ называет держателя (инструмент и
pid, а `deploy_project` — ещё и рабочую область), а не безликий таймаут.
Дополнительно `deploy_project` и прогоны тестов сверяют запрошенную базу с
ассоциацией проекта и отказываются работать с чужой без явного
`allowForeignInfobase: true` — список баз в 1С один на пользователя, и до 1.23.0
одна опечатка уводила расширение в чужую базу без единой ошибки.

## Сборка из исходников

Нужна только разработчикам плагина — для обычной установки достаточно [update site](#2-установить-плагин-из-update-site).

Требуется: **1C:EDT 2026.x** (сборка идёт против его API — см. [матрицу](#матрица-поддержки-1cedt)), **JDK 17**, **Maven 3.9+**, **Git**.

```bash
git clone https://github.com/fedukhin-sys/1C_EDT_MCP_PUBLIC.git
cd 1C_EDT_MCP_PUBLIC
mvn clean verify
```

Tycho тянет target platform из локально установленного 1C:EDT (пул p2 в `C:/Users/<user>/.p2/pool/plugins` на Windows — см. `targets/default/default.target`). Готовый p2-сайт окажется в `repositories/ru.fedukhin.edt.mcp.repository/target/repository/` — его можно поставить через **Help → Install New Software → Add → Local…**.

Подробнее об окружении, тестах и релизном процессе — [`CONTRIBUTING.md`](CONTRIBUTING.md). Как публикуется update site (self-hosted runner + GitHub Pages) — [`docs/p2-publishing.md`](docs/p2-publishing.md).

## Лицензия

Apache License 2.0 — полный текст в [`LICENSE`](LICENSE).
