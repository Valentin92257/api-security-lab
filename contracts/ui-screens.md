# Экраны интерфейса и Control API

Для каждого экрана: какие поля нужны и откуда они берутся. Все запросы идут в Control (`/control/v1`) с operator Bearer. Макеты Figma не использованы: список составлен по задачам S3-28..S3-33 и контрактам, при расхождении с макетом правится этот документ.

Примеры ответов: [trial.json](examples/trial.json), [steps-page.json](examples/steps-page.json), [report.json](examples/report.json), [start-trial.json](examples/start-trial.json), [incident.json](examples/incident.json).

## Общие правила

- Авторизация: заголовок `Authorization: Bearer <operator token>`, cookie нет. Токен вводится на экране входа и хранится в памяти вкладки.
- Ошибки: `application/problem+json` с полями `code` и `requestId`; интерфейс показывает `title` и `requestId`.
- Счётчики и доли интерфейс считает из `report` по [правилам](semantics.md), отдельных агрегатов в API нет.
- Повтор опроса: пока `state` не финальный, `GET /trials/{id}` раз в 2 секунды; финальные состояния - COMPLETED, FAILED, CANCELLED, INCONCLUSIVE.

## 1. Вход и каркас

| Поле | Источник |
|---|---|
| Operator token | вводит пользователь |
| Проверка токена | `GET /scenarios`: 200 - токен принят, 401/403 - показать ошибку |
| Доступные семейства атак | `GET /scenarios` |

## 2. История запусков

Источник: `GET /trials?limit&offset`, ответ `{items, total}`, порядок от новых к старым.

| Колонка | Поле Trial |
|---|---|
| Название | `name` (если не задано, показывать `trialId`) |
| Состояние | `state` |
| Создан | `createdAt` |
| Семейства | `families` |
| Seed | `seed` |
| Прогресс | `finishedSteps` / `plannedSteps` |
| Ошибка | `error` |

Действия: открыть (`trialId`), повторить (см. п. 3).

## 3. Форма запуска

`POST /trials` с заголовком `Idempotency-Key` (UUID, новый на каждое нажатие кнопки, тот же при повторной отправке после сетевой ошибки).

| Поле формы | Поле запроса | Примечание |
|---|---|---|
| Название | `name` | 1..100 символов, необязательно |
| Семейства атак | `families` | 1..5 из `GET /scenarios` |
| Seed | `seed` | необязательно; без него Control выбирает сам и возвращает в trial |
| Версия данных | `businessTimeBase` | необязательно; без него Control берёт время создания |

Ответ 202 - испытание создано, 200 - тот же ключ и параметры вернули прежнее, 409 - занят слот или тот же ключ с другими параметрами.

**Повтор проверки.** Кнопка "Повторить" берёт у выбранного trial `families`, `seed`, `businessTimeBase` и `name`, показывает их в форме и отправляет новый запрос с новым `Idempotency-Key`. Одинаковые `families`, `seed` и `businessTimeBase` дают те же тестовые данные и ту же последовательность шагов.

## 4. Ход выполнения и полный журнал

Источник прогресса: `GET /trials/{id}`.

| Элемент | Поле |
|---|---|
| Общее состояние | `state`, `error`, `cleanupSafe` |
| Общий прогресс | `finishedSteps` / `plannedSteps` |
| Прогресс по режимам | `runs[]`: `mode`, `state`, `finishedSteps` / `plannedSteps`; VULNERABLE затем PROTECTED, не начатый режим имеет `state=PENDING` и `runId=null` |
| Отмена | `POST /trials/{id}/cancel`, доступна пока `state` не финальный |

**Журнал.** Источник: `GET /trials/{id}/steps?limit&offset&mode&requestId`, ответ `{items, total}`, порядок по времени начала. `limit` 1..100, `offset` до 100000, `mode` - VULNERABLE или PROTECTED, `requestId` можно повторять (до 100 значений) для выборки шагов одного кейса из `CaseResult.requestIds`.

| Колонка | Поле Step |
|---|---|
| Время | `startedAt` |
| Режим | `mode` |
| Запрос | `method`, `route` (без query) |
| Статус | `status` (null, если ответа не было) |
| Итог | `outcome`: RESPONSE, CONTRACT_VIOLATION, REDIRECT_REJECTED, TIMEOUT, IO_ERROR, INTERRUPTED |
| Длительность | `durationMillis` |
| Связь | `requestId` (общий X-Request-Id с логами Gateway, Shop и Detector), `runId` |

Тела запросов и ответов, заголовки и учётные данные журнал не содержит. Журнал доступен и во время выполнения, и после завершения; для неизвестного trial 404.

## 5. Сравнение режимов

Источник: `GET /trials/{id}/report` (до готовности 409). Для каждого `runs[]` (VULNERABLE и PROTECTED) и каждого `cases[]`:

| Поле экрана | Поле |
|---|---|
| Кейс | `caseId`, `family`, `label` |
| Эпизод | `episodeId` |
| Эффект атаки | `effect` |
| Решение Gateway | `gatewayDecision`: FORWARDED, BLOCKED, UNKNOWN |
| Обнаружение | `detection` |
| Причина | `reason` |
| Запросы кейса | `requestIds` (ссылка на журнал с фильтром `requestId`) |

`gatewayDecision` не зависит от `effect` и `detection`: запрос может быть пропущен Gateway, но не дать эффекта в Shop, или заблокирован до Shop. Сводные числа (атак с эффектом, обнаружено, пропущено, ложных срабатываний) считаются из `cases` и `incidents`.

## 6. Список инцидентов

Источник: `runs[].incidents` из report (`null` - анализ ещё не завершён, `[]` - инцидентов нет).

| Колонка | Поле |
|---|---|
| Режим | `runs[].mode` |
| Семейство | `incident.family` (может отсутствовать) |
| Время | `incident.detectedAt` |
| Вердикт | `verdict`: TRUE_POSITIVE, FALSE_POSITIVE, UNASSESSED |
| Описание | `incident.description` |

## 7. Карточка инцидента

| Блок | Поле |
|---|---|
| Идентификатор | `incident.incidentId` |
| Описание и время | `incident.description`, `incident.detectedAt` |
| Вердикт и обоснование | `verdict`, `reason` |
| Связанные эпизоды | `matchedEpisodeIds` -> `cases[]` с тем же `episodeId` |
| Запросы | `incident.requestIds` -> `GET /trials/{id}/steps?requestId=...` |

Отдельного эндпоинта карточки нет: данные берутся из report и журнала.

## 8. Экспорт JSON

Файл формируется в браузере из уже загруженных ответов: `GET /trials/{id}` и `GET /trials/{id}/report`; полный журнал при необходимости выгружается страницами по 100 через `GET /trials/{id}/steps`. Секретов в этих ответах нет (токены, JWT и тела запросов не выдаются).

## Открытые вопросы

- Размещение интерфейса: Control опубликован на loopback и не отдаёт CORS-заголовков. Интерфейс должен раздаваться с того же origin (прокси) либо в Control нужно добавить CORS для origin интерфейса.
- `gatewayDecision` и `runs[]` в Trial описаны в контракте как необязательные; заполняют их Control и Detector в рамках S3-13 и S3-14.
- `name` и `businessTimeBase` принимаются контрактом, сохранение и повторное использование `businessTimeBase` в Control реализуется отдельным изменением.
