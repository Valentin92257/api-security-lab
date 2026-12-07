# Сценарий демонстрации

Демонстрация показывает, что уже работает на стенде: путь пользователя через оба маршрута Gateway,
проверку JWT, сквозную корреляцию запросов, журнал решений, маскирование секретов в логах, границы
внутренней сети, доставку AccessLog в Detector и срабатывание правила Detector. Все шаги выполняет
скрипт [`scripts/demo.sh`](../scripts/demo.sh); его же запускает CI (`compose-smoke`), поэтому
сценарий не устаревает незаметно.

## Подготовка

```sh
./scripts/start.sh     # сборка и запуск, около 5 минут при первом запуске
./scripts/demo.sh      # около минуты
```

Нужны Docker с Compose v2 и `openssl`. Gateway, Shop и Detector не опубликованы на хост, а в образах
сервисов нет curl, поэтому запросы выполняет временный контейнер `curlimages/curl`, подключённый
к internal-сети стенда (`lab-traffic` для Gateway и его Runtime API, `shop-admin` для Runtime API Shop, `lab-ingest` для Detector).
Образ задаётся `DEMO_CURL_IMAGE`. Служебные токены Runtime API и Detector передаются в него через
окружение и в вывод не попадают. Каждый запуск создаёт нового пользователя `demo_<время>`, повторный
запуск на том же стенде допустим.

## Шаги

| Шаг | Что показать | Ожидаемый результат |
|---|---|---|
| 0. Прогон PROTECTED | Run в Detector; `prepare` в Gateway и Shop, затем `open` Shop и Gateway через Runtime API | Detector `201`, Gateway и Shop `OPEN` |
| 1. Маршрут PROTECTED | Регистрация и вход без токена, профиль и каталог с выданным JWT через `lab-gateway:8082`; запрос на 8081 | 201, 200, 200, 200; на 8081 - 503 и `gateway.runtime BLOCK ROUTE_NOT_IN_RUN` |
| 2. Проверка JWT в Gateway | На 8082 запросы без токена, с испорченной подписью, с истёкшим сроком, с issuer/audience vulnerable Shop, обход `/auth/login/../../users/{id}` | 401 на каждый, запрос в Shop не уходит |
| 3. Журнал решений | Строки `gateway.jwt` для отказов шага 2 | `BLOCK MISSING_TOKEN`, `INVALID_SIGNATURE`, `TOKEN_EXPIRED`, `INVALID_ISSUER`, `MISSING_TOKEN`; токена в строках нет |
| 4. Маскирование | Вход с паролем без кавычек (битый JSON) | 400; в логе Shop только `HttpMessageNotReadableException`, пароля нет |
| 5. Закрытие PROTECTED | `close` Gateway, затем Shop; `finish` в Detector; записи профиля и отказа JWT; запрос после закрытия | Оба `CLOSED`, Detector `COMPLETED`; профиль есть от Gateway и Shop, отказ JWT - только от Gateway со статусом 401 и решением в журнале; новый запрос - 503 `RUN_NOT_OPEN` |
| 6. Прогон VULNERABLE | Тот же логин через `lab-gateway:8081`: регистрация в отдельной БД vulnerable Shop, вход, профиль; токен protected Shop; закрытие | 201, 200, 200; чужой токен - 401 от самого vulnerable Shop, без `gateway.jwt`; оба `CLOSED`, записи Gateway и Shop в Detector |
| 7. Корреляция | Access-логи Gateway и Shop профиля на каждом маршруте | По две JSON-записи `http_request` с одним `trace_id`, равным X-Request-Id |
| 8. Границы сети | Из `lab-traffic` (сеть Runner): `/health` Gateway, Runtime API без токена, Shop напрямую; опубликованные порты | Gateway 200, Runtime API 401, Shop недоступны; на хост опубликован только `lab-control` |
| 9. Detector | Синтетическая пачка из 12 ответов 401 на login с одного IP за 22 секунды, finish анализа | `analysis COMPLETED`, инцидент `CREDENTIAL_STUFFING` по правилу CS-01 |
| 10. Проверка логов | [`scripts/check-logs.sh`](../scripts/check-logs.sh) с паролем и JWT демо-пользователя в обоих Shop | Все строки пяти Java-сервисов - JSON; секретов из `.env`, пароля, JWT и Bearer-токенов в логах нет |

Скрипт завершается с ошибкой, если хотя бы один статус не совпал, Shop оказался доступен в обход Gateway,
Detector не сохранил запись или не создал инцидент, либо проверка логов нашла утечку. При показе удобно
держать открытым второй терминал:

```sh
docker compose logs -f lab-gateway shop-protected shop-vulnerable
docker compose exec -T lab-gateway tail -f /app/logs/decisions.jsonl
```

## Что говорить на каждом шаге

0. Control готовит прогон так же: Detector, затем `prepare` Gateway и Shop, открывает сначала Shop, потом Gateway.
   Одновременно открыт один прогон, и Gateway пропускает трафик только на listener его режима.
1. Пользователь проходит через Gateway; Shop выдаёт JWT (HS256, 15 минут, свой issuer/audience для каждого
   режима). Публичны только точные пути register и login.
2. На protected-маршруте Gateway проверяет подпись, срок, issuer и audience до чтения тела и не обращается к
   Shop при отказе. Shop повторяет проверку, поэтому защита не зависит от одного компонента.
3. Каждое решение проверки - одна строка JSONL с фиксированным кодом причины. Журнал объясняет отказ
   оператору, но не является входом Detector.
4. Сообщения фреймворков могут содержать фрагменты запроса. Shop пишет для них только тип исключения, а общий
   маскировщик логов скрывает пароли, токены и JWT, если они всё же попали в сообщение.
5. `close` сразу закрывает приём и ждёт уже принятые запросы; `CLOSED` означает, что в обработке ничего не
   осталось и Detector подтвердил все записи. Gateway закрывается раньше Shop, чтобы в Shop не пришёл запрос
   после его закрытия. Отказ Gateway виден в Detector как запись с фактическим статусом, а его причина - в
   журнале решений по тому же `requestId`.
6. Backend выбирается фиксированным listener: 8081 - vulnerable Shop. На этом маршруте Gateway JWT не
   проверяет: токен проверяет сам vulnerable Shop со своим секретом, поэтому токен protected Shop он отклоняет.
7. Runner создаёт X-Request-Id, Gateway и Shop пишут его в `trace_id`; по нему Detector и оператор связывают
   записи разных сервисов.
8. Runner работает в сети `lab-traffic`, где из бизнес-сервисов есть только Gateway. Оба Shop находятся в
   internal-сетях `shop-backend` и `shop-admin` и на хост не опубликованы; Runtime API требует ServiceBearer.
9. Правило CS-01: не менее 10 ответов 401 на login с одного адреса за 60 секунд. Для наглядности отправляется
   синтетическая пачка: обычный трафик демо не содержит атаки.
10. Проверка доказывает требования OBS-1 (структурированные логи) и OBS-2 (маскирование секретов) на реальных
    контейнерах, а не только в unit-тестах.

## Ограничения, которые стоит назвать

- Сценарии запускаются Java API Runner внутри Control; HTTP-запуска из `POST /trials` и отчёта пока нет.
