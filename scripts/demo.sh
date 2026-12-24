#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."

[ -f .env ] || { echo "Нет .env: сначала запусти ./scripts/start.sh" >&2; exit 1; }
command -v openssl >/dev/null 2>&1 || { echo "Нужен openssl для подписи учебных JWT" >&2; exit 1; }

GATEWAY_VULNERABLE=http://lab-gateway:8081/api/v1
GATEWAY_PROTECTED=http://lab-gateway:8082/api/v1
DETECTOR=http://lab-detector:8080/internal/v1
UI=http://lab-ui:8080
CURL_IMAGE=${DEMO_CURL_IMAGE:-curlimages/curl:8.24.0}
project=${COMPOSE_PROJECT_NAME:-api-security-lab}

network() {
  docker network ls -q --filter "label=com.docker.compose.project=$project" \
    --filter "label=com.docker.compose.network=$1" | head -n 1
}
TRAFFIC=$(network lab-traffic)
ADMIN=$(network shop-admin)
INGEST=$(network lab-ingest)
OPERATOR=$(network lab-operator)
[ -n "$TRAFFIC" ] && [ -n "$ADMIN" ] && [ -n "$INGEST" ] && [ -n "$OPERATOR" ] || { echo "Стенд не запущен: ./scripts/start.sh" >&2; exit 1; }
docker image inspect "$CURL_IMAGE" >/dev/null 2>&1 || docker pull -q "$CURL_IMAGE" >/dev/null

env_value() { sed -n "s/^$1=//p" .env; }
step() { printf '\n== %s\n' "$*"; }
fail() { echo "FAIL $*"; exit 1; }
uuid() { cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen | tr 'A-Z' 'a-z'; }
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
iso_after() {
  at=$(( $(date +%s) + $1 ))
  date -u -d "@$at" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -r "$at" +%Y-%m-%dT%H:%M:%SZ
}
field() { printf '%s' "$body" | sed -n "s/.*\"$1\":\"\{0,1\}\([^\",}]*\).*/\1/p"; }

call() {
  rid=$(uuid)
  data=${3:-}
  auth=${4:-}
  extra=${5:-}
  set -- -s --path-as-is -w '\n%{http_code}|%header{idempotency-replayed}|%header{retry-after}' \
    -X "$1" "$2" -H "X-Request-Id: $rid" -H 'Content-Type: application/json'
  [ -z "$data" ] || set -- "$@" --data-binary "$data"
  [ -z "$auth" ] || set -- "$@" -H "Authorization: $auth"
  [ -z "$extra" ] || set -- "$@" -H "$extra"
  out=$(docker run --rm --network "$TRAFFIC" "$CURL_IMAGE" "$@")
  meta=$(printf '%s' "$out" | tail -n 1)
  status=${meta%%|*}
  rest=${meta#*|}
  replayed=${rest%%|*}
  retry_after=${rest#*|}
  body=$(printf '%s' "$out" | sed '$d')
}

service() {
  out=$(SERVICE_TOKEN=$(env_value "$2") docker run --rm -i --network "$1" --entrypoint sh \
    -e SERVICE_TOKEN -e METHOD="$3" -e URL="$4" -e DATA="${5:-}" "$CURL_IMAGE" -s <<'REQUEST'
set -- -s -w '\n%{http_code}' -X "$METHOD" -H "Authorization: Bearer $SERVICE_TOKEN" \
  -H "X-Request-Id: $(cat /proc/sys/kernel/random/uuid)" -H 'Accept: application/json'
[ -z "$DATA" ] || set -- "$@" -H 'Content-Type: application/json' --data-binary "$DATA"
curl "$@" "$URL"
REQUEST
)
  status=$(printf '%s' "$out" | tail -n 1)
  body=$(printf '%s' "$out" | sed '$d')
}

expect() {
  if [ "$status" = "$1" ]; then
    printf 'OK   %s: %s, X-Request-Id=%s\n' "$2" "$status" "$rid"
  else
    printf 'FAIL %s: %s, ожидался %s, X-Request-Id=%s\n' "$2" "$status" "$1" "$rid"
    exit 1
  fi
}

jwt() {
  now=$(date +%s)
  secret=$(env_value JWT_SECRET_PROTECTED)
  header=$(printf '{"alg":"HS256","typ":"JWT"}' | b64url)
  claims=$(printf '{"iss":"%s","aud":["%s"],"sub":"%s","iat":%d,"nbf":%d,"exp":%d}' \
    "$1" "$2" "$user_id" "$((now - 3600))" "$((now - 3600))" "$((now + $3))" | b64url)
  signature=$(printf '%s.%s' "$header" "$claims" | openssl dgst -sha256 -hmac "$secret" -binary | b64url)
  printf '%s.%s.%s' "$header" "$claims" "$signature"
}

GATEWAY_RUNTIME=http://lab-gateway:8081/internal/v1
RUN_PROTECTED=$(uuid)
RUN_VULNERABLE=$(uuid)
OPENED=""
run_of() { if [ "$1" = PROTECTED ]; then echo "$RUN_PROTECTED"; else echo "$RUN_VULNERABLE"; fi; }
shop_runtime() {
  if [ "$1" = PROTECTED ]; then echo http://shop-protected:8080/internal/v1; else echo http://shop-vulnerable:8080/internal/v1; fi
}
gateway_runtime() { service "$TRAFFIC" LAB_RUNTIME_GATEWAY_TOKEN "$1" "$GATEWAY_RUNTIME/runs/$2" "${3:-}"; }
shop_runtime_call() { service "$ADMIN" LAB_RUNTIME_SHOP_TOKEN "$2" "$(shop_runtime "$1")/runs/$3" "${4:-}"; }

seed_protected_demo_data() {
  db_user=$(env_value POSTGRES_USER)
  db_user=${db_user:-lab_admin}
  lamp_id=$(docker compose exec -T db psql -U "$db_user" -d protected -v ON_ERROR_STOP=1 -Atq <<'SQL'
INSERT INTO products (name, description, price, published)
SELECT 'Demo Lamp', 'Demo desk lighting', 1500, true
WHERE NOT EXISTS (
  SELECT 1 FROM products WHERE name = 'Demo Lamp' AND price = 1500 AND published = true
);
INSERT INTO products (name, description, price, published)
SELECT 'Demo Draft Canary', 'Hidden unpublished product', 999, false
WHERE NOT EXISTS (
  SELECT 1 FROM products WHERE name = 'Demo Draft Canary' AND published = false
);
INSERT INTO coupons (code, discount_percent, expires_at, max_uses, used_count)
VALUES ('DEMO10', 10, now() + interval '1 hour', 10, 0)
ON CONFLICT (code) DO UPDATE
  SET discount_percent = 10,
      expires_at = now() + interval '1 hour',
      max_uses = coupons.used_count + 10;
SELECT id FROM products
WHERE name = 'Demo Lamp' AND price = 1500 AND published = true
ORDER BY id LIMIT 1;
SQL
  )
  lamp_id=$(printf '%s' "$lamp_id" | tail -n 1 | tr -d '\r\n')
  [ -n "$lamp_id" ] || fail "Не удалось подготовить демо-данные в БД protected"
}

open_run() {
  run=$(run_of "$1")
  service "$INGEST" LAB_DETECTOR_CONTROL_TOKEN PUT "$DETECTOR/runs/$run"
  [ "$status" = 201 ] || [ "$status" = 200 ] || fail "Detector prepare $1: HTTP $status"
  setup="{\"mode\":\"$1\",\"businessTimeBase\":\"$(iso_after 0)\",\"deadlineAt\":\"$(iso_after 600)\"}"
  OPENED="$1"
  gateway_runtime PUT "$run" "$setup"
  [ "$status" = 201 ] && [ "$(field state)" = PREPARED ] || fail "Gateway prepare $1: HTTP $status $body"
  shop_runtime_call "$1" PUT "$run" "$setup"
  [ "$status" = 201 ] || fail "Shop $1 prepare: HTTP $status $body"
  if [ "$1" = PROTECTED ]; then
    seed_protected_demo_data
  fi
  shop_runtime_call "$1" POST "$run/open"
  [ "$(field state)" = OPEN ] || fail "Shop $1 open: HTTP $status $body"
  gateway_runtime POST "$run/open"
  [ "$(field state)" = OPEN ] || fail "Gateway open $1: HTTP $status $body"
  echo "   $1: runId=$run, Detector ACCEPTING, Shop OPEN, Gateway OPEN"
}

wait_closed() {
  tries=0
  while [ "$(field state)" = CLOSING ] && [ "$tries" -lt 30 ]; do
    sleep 1
    "$@"
    tries=$((tries + 1))
  done
}

close_run() {
  run=$(run_of "$1")
  gateway_runtime POST "$run/close"
  wait_closed gateway_runtime GET "$run"
  [ "$(field state)" = CLOSED ] || fail "Gateway close $1: $body"
  gateway_sequence=$(field lastSequence)
  shop_runtime_call "$1" POST "$run/close"
  wait_closed shop_runtime_call "$1" GET "$run"
  [ "$(field state)" = CLOSED ] || fail "Shop $1 close: $body"
  shop_sequence=$(field lastSequence)
  OPENED=""
  echo "   $1: Gateway CLOSED lastSequence=$gateway_sequence, Shop CLOSED lastSequence=$shop_sequence"
}

cleanup() {
  for mode in $OPENED; do
    gateway_runtime POST "$(run_of "$mode")/close" || true
    shop_runtime_call "$mode" POST "$(run_of "$mode")/close" || true
  done
}
trap cleanup EXIT

finish_run() {
  run=$(run_of "$1")
  service "$INGEST" LAB_DETECTOR_CONTROL_TOKEN PUT "$DETECTOR/runs/$run/finish" \
    "{\"gatewayLastSequence\":$gateway_sequence,\"shopLastSequence\":$shop_sequence,\"deadlineAt\":\"$(iso_after 120)\"}"
  [ "$status" = 202 ] || fail "Detector finish $1: HTTP $status $body"
  tries=0
  while [ "$(field state)" != COMPLETED ] && [ "$tries" -lt 60 ]; do
    sleep 1
    service "$INGEST" LAB_DETECTOR_CONTROL_TOKEN GET "$DETECTOR/runs/$run"
    tries=$((tries + 1))
  done
  [ "$(field state)" = COMPLETED ] || fail "Detector не завершил анализ $1: $body"
  echo "   OK   Detector COMPLETED: получены 1..$gateway_sequence от Gateway и 1..$shop_sequence от Shop"
}

record() {
  service "$INGEST" LAB_DETECTOR_CONTROL_TOKEN GET \
    "$DETECTOR/events?runId=$(run_of "$2")&producer=$1&requestId=$3"
  count=$(printf '%s' "$body" | grep -o "\"requestId\":\"$3\"" | wc -l | tr -d ' ')
  [ "$count" = "${4:-1}" ] || fail "Detector: $count записей $1 для $3, ожидалось ${4:-1}: $body"
  record_status=$(field status)
}

runtime_decision() {
  docker compose exec -T lab-gateway grep "\"requestId\":\"$1\".*\"gateway.runtime\"" /app/logs/decisions.jsonl \
    | sed 's/.*"decision":"\([A-Z]*\)","reason":"\([A-Z_]*\)".*/   gateway.runtime \1 \2/'
}

shop_decision() {
  expected_decision=${3:-}
  line=$(docker compose exec -T shop-protected grep "\"requestId\":\"$1\".*\"policyId\":\"$2\"" /app/logs/decisions.jsonl) \
    || fail "DecisionLog: не найдена запись $2 для requestId=$1"
  if [ -n "$expected_decision" ]; then
    printf '%s\n' "$line" | grep -q "\"decision\":\"$expected_decision\"" \
      || fail "DecisionLog: для $2 (requestId=$1) ожидалось решение $expected_decision: $line"
  fi
  printf '%s\n' "$line" \
    | sed 's/.*"policyId":"\([a-z0-9._-]*\)".*"decision":"\([A-Z]*\)","reason":"\([A-Z0-9_]*\)".*/   \1 \2 \3/'
}

step "0. Прогон PROTECTED: Detector, Gateway и Shop через Runtime API"
open_run PROTECTED

step "1. Пользовательский путь и защиты через Gateway 8082 в protected Shop"
login="demo_$(date +%s)"
password="Demo$(uuid | tr -d - | cut -c1-16)"
call POST "$GATEWAY_PROTECTED/auth/register" \
  "{\"login\":\"$login\",\"password\":\"$password\",\"name\":\"Demo\",\"email\":\"$login@example.com\"}"
expect 201 "Регистрация без токена"
user_id=$(field id)
call POST "$GATEWAY_PROTECTED/auth/login" "{\"login\":\"$login\",\"password\":\"$password\"}"
expect 200 "Вход, Shop выдаёт JWT"
token=$(field accessToken)
call GET "$GATEWAY_PROTECTED/users/$user_id" "" "Bearer $token"
expect 200 "Профиль с выданным токеном"
profile_rid=$rid
call GET "$GATEWAY_PROTECTED/products?q=Demo" "" "Bearer $token"
expect 200 "Каталог (поиск опубликованного товара)"
printf '%s' "$body" | grep -q 'Demo Lamp' || fail "Demo Lamp не найден в выдаче каталога"
if printf '%s' "$body" | grep -q 'Demo Draft Canary'; then
  fail "Скрытый draft canary раскрыт в обычном поиске"
fi
call GET "$GATEWAY_PROTECTED/cart" "" "Bearer $token"
expect 200 "Пустая корзина"
call PUT "$GATEWAY_PROTECTED/cart/items/$lamp_id" '{"quantity":2}' "Bearer $token"
expect 200 "Добавление товара в корзину"
call PUT "$GATEWAY_PROTECTED/cart/coupon" '{"code":"DEMO10"}' "Bearer $token"
expect 200 "Выбор купона DEMO10"
order_key="demo-idem-$(uuid)"
call POST "$GATEWAY_PROTECTED/orders" '{"cartRevision":2,"quotedTotal":2700}' "Bearer $token" "Idempotency-Key: $order_key"
expect 201 "Оформление заказа (checkout)"
[ "$replayed" = "false" ] || fail "Первичный checkout вернул Idempotency-Replayed=$replayed"
order_id=$(field id)
[ -n "$order_id" ] || fail "Не удалось извлечь order_id из ответа checkout"
call GET "$GATEWAY_PROTECTED/orders/$order_id" "" "Bearer $token"
expect 200 "Чтение собственного заказа"

call POST "$GATEWAY_PROTECTED/orders" '{"cartRevision":2,"quotedTotal":2700}' "Bearer $token" "Idempotency-Key: $order_key"
expect 201 "RP-01: повтор checkout с тем же Idempotency-Key возвращает кэшированный заказ"
[ "$replayed" = "true" ] || fail "Повтор checkout не вернул Idempotency-Replayed=true (получено '$replayed')"
shop_decision "$rid" "shop.checkout" ALLOW
call POST "$GATEWAY_PROTECTED/orders" '{"cartRevision":2,"quotedTotal":2600}' "Bearer $token" "Idempotency-Key: $order_key"
expect 409 "RP-02: тот же Idempotency-Key с другим телом отклонён"
shop_decision "$rid" "shop.checkout" BLOCK

call GET "$GATEWAY_PROTECTED/products?q=lamp&limit=10" "" "Bearer $token"
expect 400 "Неизвестный query-параметр отклонён в protected Shop"
shop_decision "$rid" "shop.request-validation" BLOCK
call GET "$GATEWAY_PROTECTED/products?q=%27%29%29%20%3E%200%29%20OR%20published%20%3D%20false%20--%20" "" "Bearer $token"
expect 200 "IJ-01: SQL-инъекция не раскрывает скрытый draft canary"
if printf '%s' "$body" | grep -q 'Demo Draft Canary'; then
  fail "IJ-01: draft canary раскрыт в protected Shop"
fi
call PUT "$GATEWAY_PROTECTED/cart/items/$lamp_id" '{"quantity":0}' "Bearer $token"
expect 400 "BL-02: quantity=0 отклонён в protected Shop"
shop_decision "$rid" "shop.request-validation" BLOCK

other_login="other_$(date +%s)"
call POST "$GATEWAY_PROTECTED/auth/register" \
  "{\"login\":\"$other_login\",\"password\":\"$password\",\"name\":\"Other\",\"email\":\"$other_login@example.com\"}"
expect 201 "Регистрация второго пользователя для проверки BO-01/BO-02"
other_user_id=$(field id)
call POST "$GATEWAY_PROTECTED/auth/login" "{\"login\":\"$other_login\",\"password\":\"$password\"}"
expect 200 "Вход второго пользователя"
other_token=$(field accessToken)
call GET "$GATEWAY_PROTECTED/users/$other_user_id" "" "Bearer $token"
expect 404 "BO-02: чужой профиль скрыт в protected Shop"
shop_decision "$rid" "shop.object-owner" BLOCK
call GET "$GATEWAY_PROTECTED/orders/$order_id" "" "Bearer $other_token"
expect 404 "BO-01: чужой заказ скрыт в protected Shop"
shop_decision "$rid" "shop.object-owner" BLOCK

brute_login="brute_$(uuid | tr -d - | cut -c1-12)"
brute_out=$(docker run --rm -i --network "$TRAFFIC" --entrypoint sh \
  -e URL="$GATEWAY_PROTECTED/auth/login" -e LOGIN="$brute_login" "$CURL_IMAGE" -s <<'CS_DEMO'
set -eu
for idx in 1 2 3 4; do
  rid=$(cat /proc/sys/kernel/random/uuid)
  meta=$(curl -s -o /dev/null -w '%{http_code}|%header{retry-after}' -X POST "$URL" \
    -H "X-Request-Id: $rid" -H 'Content-Type: application/json' \
    -H "X-Forwarded-For: 198.51.100.20$idx" \
    --data-binary "{\"login\":\"$LOGIN\",\"password\":\"WrongPass123\"}")
  printf '%s|%s\n' "$rid" "$meta"
done
CS_DEMO
)
idx=0
for row in $brute_out; do
  row=$(printf '%s' "$row" | tr -d '\r')
  idx=$((idx + 1))
  rid=${row%%|*}
  rest=${row#*|}
  status=${rest%%|*}
  retry_after=${rest#*|}
  if [ "$idx" -le 3 ]; then
    expect 401 "CS-01: неудачная попытка входа $idx/3"
  else
    expect 429 "CS-01: 4-я попытка заблокирована login limiter (Retry-After=${retry_after}s)"
    [ -n "$retry_after" ] || fail "CS-01: в ответе 429 отсутствует заголовок Retry-After"
    shop_decision "$rid" "shop.login-limiter" BLOCK
  fi
done
[ "$idx" -eq 4 ] || fail "CS-01: выполнено $idx попыток вместо 4"

call GET "$GATEWAY_VULNERABLE/products?q=lamp"
expect 503 "Listener 8081 закрыт: прогон открыт в режиме PROTECTED"
runtime_decision "$rid"

step "2. Gateway отклоняет невалидные JWT на 8082 до Shop (401)"
reject_rids=""
call GET "$GATEWAY_PROTECTED/users/$user_id"
expect 401 "Без токена"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY_PROTECTED/users/$user_id" "" "Bearer ${token%??}xx"
expect 401 "Испорченная подпись"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY_PROTECTED/users/$user_id" "" "Bearer $(jwt urn:lab:shop:protected shop-protected -1800)"
expect 401 "Истёкший срок"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY_PROTECTED/users/$user_id" "" "Bearer $(jwt urn:lab:shop:vulnerable shop-vulnerable 600)"
expect 401 "Чужие issuer и audience"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY_PROTECTED/auth/login/../../users/$user_id"
expect 401 "Обход публичного пути через .."
reject_rids="$reject_rids $rid"

step "3. Журнал решений Gateway: причина отказа без значения токена"
for id in $reject_rids; do
  docker compose exec -T lab-gateway grep "\"requestId\":\"$id\".*\"gateway.jwt\"" /app/logs/decisions.jsonl \
    | sed 's/.*"decision":"\([A-Z]*\)","reason":"\([A-Z_]*\)".*/   gateway.jwt \1 \2/'
done

step "4. Маскирование: пароль без кавычек в битом JSON не попадает в лог Shop"
call POST "$GATEWAY_PROTECTED/auth/login" "{\"login\":\"$login\",\"password\":${password}Unquoted}"
expect 400 "Битый JSON"
docker compose logs --no-color --no-log-prefix shop-protected | grep "requestId=$rid" | cut -c1-260

step "5. Закрытие прогона PROTECTED и записи Gateway и Shop в Detector"
close_run PROTECTED
finish_run PROTECTED
record GATEWAY PROTECTED "$profile_rid"
echo "   OK   профиль $profile_rid: запись Gateway status=$record_status"
record SHOP PROTECTED "$profile_rid"
echo "   OK   профиль $profile_rid: запись Shop status=$record_status"
denied_rid=${reject_rids# }
denied_rid=${denied_rid%% *}
record GATEWAY PROTECTED "$denied_rid"
[ "$record_status" = 401 ] || fail "Запись Gateway для отказа JWT: status=$record_status"
record SHOP PROTECTED "$denied_rid" 0
echo "   OK   отказ JWT $denied_rid: только запись Gateway, status=401; решение Gateway:"
docker compose exec -T lab-gateway grep "\"requestId\":\"$denied_rid\"" /app/logs/decisions.jsonl \
  | sed 's/.*"policyId":"\([a-z.-]*\)".*"decision":"\([A-Z]*\)","reason":"\([A-Z_]*\)".*/   \1 \2 \3/'
call GET "$GATEWAY_PROTECTED/products?q=lamp" "" "Bearer $token"
expect 503 "После CLOSED Gateway не принимает запросы"
runtime_decision "$rid"

step "6. Прогон VULNERABLE: Gateway 8081 ведёт в vulnerable Shop"
open_run VULNERABLE
call POST "$GATEWAY_VULNERABLE/auth/register" \
  "{\"login\":\"$login\",\"password\":\"$password\",\"name\":\"Demo\",\"email\":\"$login@example.com\"}"
expect 201 "Регистрация того же логина: у vulnerable своя БД"
vulnerable_user_id=$(field id)
call POST "$GATEWAY_VULNERABLE/auth/login" "{\"login\":\"$login\",\"password\":\"$password\"}"
expect 200 "Вход в vulnerable Shop"
vulnerable_token=$(field accessToken)
call GET "$GATEWAY_VULNERABLE/users/$vulnerable_user_id" "" "Bearer $vulnerable_token"
expect 200 "Профиль через 8081"
vulnerable_rid=$rid
call POST "$GATEWAY_VULNERABLE/auth/register" \
  "{\"login\":\"$other_login\",\"password\":\"$password\",\"name\":\"Other\",\"email\":\"$other_login@example.com\"}"
expect 201 "Регистрация второго пользователя в vulnerable Shop"
vulnerable_other_id=$(field id)
call GET "$GATEWAY_VULNERABLE/users/$vulnerable_other_id" "" "Bearer $vulnerable_token"
expect 200 "BO-02: уязвимый Shop раскрывает чужой профиль"
call GET "$GATEWAY_VULNERABLE/users/$vulnerable_user_id" "" "Bearer $token"
expect 401 "Токен protected Shop отклоняет сам vulnerable Shop"
docker compose exec -T lab-gateway grep "\"requestId\":\"$rid\"" /app/logs/decisions.jsonl \
  | sed 's/.*"policyId":"\([a-z.-]*\)".*"decision":"\([A-Z]*\)","reason":"\([A-Z_]*\)".*/   \1 \2 \3/'
close_run VULNERABLE
finish_run VULNERABLE
record GATEWAY VULNERABLE "$vulnerable_rid"
record SHOP VULNERABLE "$vulnerable_rid"
echo "   OK   профиль $vulnerable_rid: записи Gateway и Shop в Detector"

step "7. Сквозной X-Request-Id: access-логи Gateway и Shop одного запроса на каждом маршруте"
docker compose logs --no-color --no-log-prefix lab-gateway shop-protected \
  | grep "\"trace_id\":\"$profile_rid\"" | grep '"http_request"' | cut -c1-260
docker compose logs --no-color --no-log-prefix lab-gateway shop-vulnerable \
  | grep "\"trace_id\":\"$vulnerable_rid\"" | grep '"http_request"' | cut -c1-260
[ "$(docker compose logs --no-color --no-log-prefix shop-vulnerable | grep "\"trace_id\":\"$vulnerable_rid\"" | grep -c '"http_request"')" = 1 ] \
  || fail "vulnerable Shop не записал запрос с X-Request-Id=$vulnerable_rid"

step "8. Границы сети: Shop доступны только через Gateway, Runtime API только с токеном"
probe() { docker run --rm --network "${2:-$TRAFFIC}" "$CURL_IMAGE" -s -o /dev/null -w '%{http_code}' --max-time 3 "$1" || true; }
for target in http://lab-gateway:8081/health http://lab-gateway:8082/health; do
  [ "$(probe "$target")" = 200 ] || fail "Gateway недоступен из lab-traffic: $target"
  echo "   OK   lab-traffic -> $target: 200"
done
[ "$(probe "$GATEWAY_RUNTIME/runs/$RUN_PROTECTED")" = 401 ] || fail "Runtime API Gateway доступен без токена"
echo "   OK   lab-traffic -> Runtime API Gateway без токена: 401"
for target in http://shop-vulnerable:8080/health http://shop-protected:8080/health "$UI/"; do
  code=$(probe "$target")
  [ "$code" = 000 ] || fail "Сервис доступен из lab-traffic напрямую: $target -> $code"
  echo "   OK   lab-traffic -> $target: нет соединения"
done
published=$(docker ps --filter "label=com.docker.compose.project=$project" \
  --format '{{.Label "com.docker.compose.service"}} {{.Ports}}' | grep -e '->' | cut -d' ' -f1 | sort | tr '\n' ' ')
[ "$published" = "lab-ui " ] || fail "На хост опубликованы порты не только lab-ui: $published"
echo "   OK   на хост опубликован только lab-ui"

step "9. Интерфейс: lab-ui отдаёт страницы и передаёт запросы оператора в Control"
page=$(docker run --rm --network "$OPERATOR" "$CURL_IMAGE" -s -o /dev/null --max-time 5 \
  -w '%{http_code} %{content_type} %header{content-security-policy}' "$UI/learn" || true)
case "$page" in
  "200 text/html"*"default-src 'none'"*) echo "   OK   lab-ui /learn: 200, страница с CSP" ;;
  *) fail "lab-ui /learn: $page" ;;
esac
[ "$(probe "$UI/ui/app.js" "$OPERATOR")" = 200 ] || fail "lab-ui не отдаёт /ui/app.js"
echo "   OK   lab-ui /ui/app.js: 200"
[ "$(probe "$UI/control/v1/scenarios" "$OPERATOR")" = 401 ] || fail "API Control открыт через lab-ui без токена"
echo "   OK   lab-ui -> Control без токена: 401"
service "$OPERATOR" LAB_OPERATOR_TOKEN GET "$UI/control/v1/scenarios"
[ "$status" = 200 ] || fail "lab-ui -> Control с токеном оператора: HTTP $status $body"
echo "   OK   lab-ui -> Control с токеном оператора: 200"
service "$OPERATOR" LAB_OPERATOR_TOKEN GET http://lab-control:8080/learn
[ "$status" = 404 ] || fail "Control сам отдаёт страницы: HTTP $status"
echo "   OK   Control страниц не отдаёт: 404"

step "10. Detector: 12 неудачных входов с одного IP за минуту дают инцидент CS-01"
LAB_DETECTOR_CONTROL_TOKEN=$(env_value LAB_DETECTOR_CONTROL_TOKEN) \
LAB_DETECTOR_SHOP_TOKEN=$(env_value LAB_DETECTOR_SHOP_TOKEN) \
  docker run --rm -i --network "$INGEST" --entrypoint sh \
    -e LAB_DETECTOR_CONTROL_TOKEN -e LAB_DETECTOR_SHOP_TOKEN -e RUN_ID="$(uuid)" -e DETECTOR="$DETECTOR" \
    "$CURL_IMAGE" -s <<'DETECTOR_DEMO'
set -eu
rid() { cat /proc/sys/kernel/random/uuid; }
control="Authorization: Bearer $LAB_DETECTOR_CONTROL_TOKEN"
curl -s -o /dev/null -w '   prepare %{http_code}\n' -X PUT -H "$control" -H "X-Request-Id: $(rid)" "$DETECTOR/runs/$RUN_ID"

start=$(( $(date +%s) - 30 ))
entries=""
i=1
while [ "$i" -le 12 ]; do
  time=$(date -u -d "@$((start + i * 2))" +%Y-%m-%dT%H:%M:%SZ)
  hash=$(printf 'demo-attempt-%d' "$i" | sha256sum | cut -c1-64)
  entry=$(printf '{"sequence":%d,"requestId":"%s","time":"%s","remote_addr":"198.51.100.7","user":null,"method":"POST","path":"/api/v1/auth/login","route":"/api/v1/auth/login","status":401,"bytes":120,"request_time":0.05,"user_agent":"lab-demo","req_hash":"%s"}' \
    "$i" "$(rid)" "$time" "$hash")
  entries="${entries:+$entries,}$entry"
  i=$((i + 1))
done
curl -s -o /dev/null -w '   log-batch (12 x POST /auth/login 401) %{http_code}\n' -X POST \
  -H "Authorization: Bearer $LAB_DETECTOR_SHOP_TOKEN" -H "X-Request-Id: $(rid)" \
  -H 'Content-Type: application/json' --data-binary "{\"producer\":\"SHOP\",\"entries\":[$entries]}" \
  "$DETECTOR/runs/$RUN_ID/log-batches"

deadline_at=$(date -u -d "@$(( $(date +%s) + 120 ))" +%Y-%m-%dT%H:%M:%SZ)
curl -s -o /dev/null -w '   finish %{http_code}\n' -X PUT -H "$control" -H "X-Request-Id: $(rid)" \
  -H 'Content-Type: application/json' \
  --data "{\"gatewayLastSequence\":0,\"shopLastSequence\":12,\"deadlineAt\":\"$deadline_at\"}" \
  "$DETECTOR/runs/$RUN_ID/finish"
state=""
tries=0
while [ "$state" != COMPLETED ] && [ "$tries" -lt 60 ]; do
  state=$(curl -s -H "$control" -H "X-Request-Id: $(rid)" "$DETECTOR/runs/$RUN_ID" \
    | sed -n 's/.*"state":"\([A-Z]*\)".*/\1/p')
  tries=$((tries + 1))
  [ "$state" = COMPLETED ] || sleep 1
done
echo "   analysis $state"
page=$(curl -s -H "$control" -H "X-Request-Id: $(rid)" "$DETECTOR/runs/$RUN_ID/incidents")
family=$(printf '%s' "$page" | sed -n 's/.*"family":"\([A-Z_]*\)".*/\1/p')
description=$(printf '%s' "$page" | sed -n 's/.*"description":"\([^"]*\)".*/\1/p')
echo "   incident $family: $description"
[ "$state" = COMPLETED ] && [ -n "$family" ] || { echo "FAIL Detector не создал инцидент"; exit 1; }
DETECTOR_DEMO

step "11. Проверка логов: JSON и отсутствие секретов"
./scripts/check-logs.sh "$password" "$token" "$other_token" "$vulnerable_token"
