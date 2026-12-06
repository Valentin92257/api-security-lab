#!/usr/bin/env sh
# Демонстрация спринта 2 на запущенном стенде: ./scripts/demo.sh
# Сценарий и пояснения к шагам: docs/07-demo.md. Стенд поднимается ./scripts/start.sh.
# Gateway, Shop и Detector не опубликованы на хост, а в образах сервисов нет curl. Поэтому запросы
# выполняет временный контейнер с curl, подключённый к internal-сети стенда (lab-traffic, shop-admin или lab-ingest).
# Служебные токены Runtime API и Detector передаются в него через окружение, не через аргументы команды.
set -eu
cd "$(dirname "$0")/.."

[ -f .env ] || { echo "Нет .env: сначала запусти ./scripts/start.sh" >&2; exit 1; }
command -v openssl >/dev/null 2>&1 || { echo "Нужен openssl для подписи учебных JWT" >&2; exit 1; }

GATEWAY=http://lab-gateway:8082/api/v1
SHOP_RUNTIME=http://shop-protected:8080/internal/v1
DETECTOR=http://lab-detector:8080/internal/v1
CURL_IMAGE=${DEMO_CURL_IMAGE:-curlimages/curl:8.11.1}
project=${COMPOSE_PROJECT_NAME:-api-security-lab}

network() {
  docker network ls -q --filter "label=com.docker.compose.project=$project" \
    --filter "label=com.docker.compose.network=$1" | head -n 1
}
TRAFFIC=$(network lab-traffic)
ADMIN=$(network shop-admin)
INGEST=$(network lab-ingest)
[ -n "$TRAFFIC" ] && [ -n "$ADMIN" ] && [ -n "$INGEST" ] || { echo "Стенд не запущен: ./scripts/start.sh" >&2; exit 1; }
docker image inspect "$CURL_IMAGE" >/dev/null 2>&1 || docker pull -q "$CURL_IMAGE" >/dev/null

env_value() { sed -n "s/^$1=//p" .env; }

step() { printf '\n== %s\n' "$*"; }
uuid() { cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen | tr 'A-Z' 'a-z'; }
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

# call METHOD URL [BODY] [Authorization]; печатает статус, тело кладёт в $body, requestId в $rid
call() {
  rid=$(uuid)
  data=${3:-}
  auth=${4:-}
  set -- -s --path-as-is -w '\n%{http_code}' -X "$1" "$2" -H "X-Request-Id: $rid" -H 'Content-Type: application/json'
  [ -z "$data" ] || set -- "$@" --data-binary "$data"
  [ -z "$auth" ] || set -- "$@" -H "Authorization: $auth"
  out=$(docker run --rm --network "$TRAFFIC" "$CURL_IMAGE" "$@")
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

# jwt ISS AUD EXP_OFFSET: учебный токен, подписанный секретом protected Shop
jwt() {
  now=$(date +%s)
  secret=$(sed -n 's/^JWT_SECRET_PROTECTED=//p' .env)
  header=$(printf '{"alg":"HS256","typ":"JWT"}' | b64url)
  claims=$(printf '{"iss":"%s","aud":["%s"],"sub":"%s","iat":%d,"nbf":%d,"exp":%d}' \
    "$1" "$2" "$user_id" "$((now - 3600))" "$((now - 3600))" "$((now + $3))" | b64url)
  signature=$(printf '%s.%s' "$header" "$claims" | openssl dgst -sha256 -hmac "$secret" -binary | b64url)
  printf '%s.%s.%s' "$header" "$claims" "$signature"
}

SHOP_RUN_ID=$(uuid)
SHOP_RUN_OPEN=0

close_shop_run() {
  [ "$SHOP_RUN_OPEN" -eq 1 ] || return 0
  SHOP_RUN_OPEN=0
  LAB_RUNTIME_SHOP_TOKEN=$(env_value LAB_RUNTIME_SHOP_TOKEN) \
    docker run --rm -i --network "$ADMIN" --entrypoint sh \
      -e LAB_RUNTIME_SHOP_TOKEN -e RUN_ID="$SHOP_RUN_ID" -e SHOP_RUNTIME="$SHOP_RUNTIME" \
      "$CURL_IMAGE" -s >/dev/null <<'SHOP_CLOSE_TRAP' || true
set -eu
curl -s -o /dev/null -X POST \
  -H "Authorization: Bearer $LAB_RUNTIME_SHOP_TOKEN" \
  "$SHOP_RUNTIME/runs/$RUN_ID/close"
SHOP_CLOSE_TRAP
}
trap close_shop_run EXIT

step "0. Открытие прогона в Detector и protected Shop через Runtime API"
LAB_DETECTOR_CONTROL_TOKEN=$(env_value LAB_DETECTOR_CONTROL_TOKEN) \
  docker run --rm -i --network "$INGEST" --entrypoint sh \
    -e LAB_DETECTOR_CONTROL_TOKEN -e RUN_ID="$SHOP_RUN_ID" -e DETECTOR="$DETECTOR" \
    "$CURL_IMAGE" -s <<'DETECTOR_PREPARE'
set -eu
rid=$(cat /proc/sys/kernel/random/uuid)
code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT \
  -H "Authorization: Bearer $LAB_DETECTOR_CONTROL_TOKEN" \
  -H "X-Request-Id: $rid" \
  "$DETECTOR/runs/$RUN_ID")
echo "   detector prepare $code"
[ "$code" = 201 ] || [ "$code" = 200 ] || { echo "FAIL Detector prepare вернул $code"; exit 1; }
DETECTOR_PREPARE

SHOP_RUN_OPEN=1
LAB_RUNTIME_SHOP_TOKEN=$(env_value LAB_RUNTIME_SHOP_TOKEN) \
  docker run --rm -i --network "$ADMIN" --entrypoint sh \
    -e LAB_RUNTIME_SHOP_TOKEN -e RUN_ID="$SHOP_RUN_ID" -e SHOP_RUNTIME="$SHOP_RUNTIME" \
    "$CURL_IMAGE" -s <<'SHOP_OPEN'
set -eu
now=$(date -u +%Y-%m-%dT%H:%M:%SZ)
deadline=$(date -u -d "@$(( $(date +%s) + 600 ))" +%Y-%m-%dT%H:%M:%SZ)
auth="Authorization: Bearer $LAB_RUNTIME_SHOP_TOKEN"
prep=$(curl -s -o /dev/null -w '%{http_code}' -X PUT \
  -H "$auth" -H 'Content-Type: application/json' \
  --data "{\"mode\":\"PROTECTED\",\"businessTimeBase\":\"$now\",\"deadlineAt\":\"$deadline\"}" \
  "$SHOP_RUNTIME/runs/$RUN_ID")
echo "   shop prepare $prep"
[ "$prep" = 201 ] || [ "$prep" = 200 ] || { echo "FAIL Shop prepare вернул $prep"; exit 1; }
open=$(curl -s -o /dev/null -w '%{http_code}' -X POST \
  -H "$auth" "$SHOP_RUNTIME/runs/$RUN_ID/open")
echo "   shop open $open"
[ "$open" = 200 ] || { echo "FAIL Shop open вернул $open"; exit 1; }
SHOP_OPEN

step "1. Пользовательский путь через Gateway (8082) в protected Shop"
login="demo_$(date +%s)"
password="Demo$(uuid | tr -d - | cut -c1-16)"
call POST "$GATEWAY/auth/register" \
  "{\"login\":\"$login\",\"password\":\"$password\",\"name\":\"Demo\",\"email\":\"$login@example.com\"}"
expect 201 "Регистрация без токена"
user_id=$(printf '%s' "$body" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
call POST "$GATEWAY/auth/login" "{\"login\":\"$login\",\"password\":\"$password\"}"
expect 200 "Вход, Shop выдаёт JWT"
token=$(printf '%s' "$body" | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p')
call GET "$GATEWAY/users/$user_id" "" "Bearer $token"
expect 200 "Профиль с выданным токеном"
profile_rid=$rid
call GET "$GATEWAY/products?q=lamp" "" "Bearer $token"
expect 200 "Каталог"

step "2. Gateway отклоняет невалидные JWT до Shop (401)"
reject_rids=""
call GET "$GATEWAY/users/$user_id"
expect 401 "Без токена"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY/users/$user_id" "" "Bearer ${token%??}xx"
expect 401 "Испорченная подпись"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY/users/$user_id" "" "Bearer $(jwt urn:lab:shop:protected shop-protected -1800)"
expect 401 "Истёкший срок"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY/users/$user_id" "" "Bearer $(jwt urn:lab:shop:vulnerable shop-vulnerable 600)"
expect 401 "Чужие issuer и audience"
reject_rids="$reject_rids $rid"
call GET "$GATEWAY/auth/login/../../users/$user_id"
expect 401 "Обход публичного пути через .."
reject_rids="$reject_rids $rid"

step "3. Журнал решений Gateway: причина отказа без значения токена"
for id in $reject_rids; do
  docker compose exec -T lab-gateway grep "\"requestId\":\"$id\".*\"gateway.jwt\"" /app/logs/decisions.jsonl \
    | sed 's/.*"decision":"\([A-Z]*\)","reason":"\([A-Z_]*\)".*/   gateway.jwt \1 \2/'
done

step "4. Сквозной X-Request-Id: access-логи Gateway и Shop одного запроса"
docker compose logs --no-color --no-log-prefix lab-gateway shop-protected \
  | grep "\"trace_id\":\"$profile_rid\"" | grep '"http_request"' | cut -c1-260

step "5. Маскирование: пароль без кавычек в битом JSON не попадает в лог Shop"
call POST "$GATEWAY/auth/login" "{\"login\":\"$login\",\"password\":${password}Unquoted}"
expect 400 "Битый JSON"
docker compose logs --no-color --no-log-prefix shop-protected | grep "requestId=$rid" | cut -c1-260

step "5a. Закрытие прогона Shop и проверка доставки AccessLog в Detector"
LAB_RUNTIME_SHOP_TOKEN=$(env_value LAB_RUNTIME_SHOP_TOKEN) \
  docker run --rm -i --network "$ADMIN" --entrypoint sh \
    -e LAB_RUNTIME_SHOP_TOKEN -e RUN_ID="$SHOP_RUN_ID" -e SHOP_RUNTIME="$SHOP_RUNTIME" \
    "$CURL_IMAGE" -s <<'SHOP_CLOSE'
set -eu
auth="Authorization: Bearer $LAB_RUNTIME_SHOP_TOKEN"
body=$(curl -s -X POST -H "$auth" "$SHOP_RUNTIME/runs/$RUN_ID/close")
state=$(printf '%s' "$body" | sed -n 's/.*"state":"\([A-Z]*\)".*/\1/p')
tries=0
while [ "$state" = CLOSING ] && [ "$tries" -lt 30 ]; do
  sleep 1
  body=$(curl -s -H "$auth" "$SHOP_RUNTIME/runs/$RUN_ID")
  state=$(printf '%s' "$body" | sed -n 's/.*"state":"\([A-Z]*\)".*/\1/p')
  tries=$((tries + 1))
done
last_seq=$(printf '%s' "$body" | sed -n 's/.*"lastSequence":\([0-9]*\).*/\1/p')
echo "   shop close state=$state lastSequence=$last_seq"
[ "$state" = CLOSED ] || { echo "FAIL Shop close вернул $body"; exit 1; }
SHOP_CLOSE
SHOP_RUN_OPEN=0

LAB_DETECTOR_CONTROL_TOKEN=$(env_value LAB_DETECTOR_CONTROL_TOKEN) \
  docker run --rm -i --network "$INGEST" --entrypoint sh \
    -e LAB_DETECTOR_CONTROL_TOKEN -e RUN_ID="$SHOP_RUN_ID" -e PROFILE_RID="$profile_rid" -e DETECTOR="$DETECTOR" \
    "$CURL_IMAGE" -s <<'DETECTOR_VERIFY'
set -eu
rid=$(cat /proc/sys/kernel/random/uuid)
events=$(curl -s \
  -H "Authorization: Bearer $LAB_DETECTOR_CONTROL_TOKEN" \
  -H "X-Request-Id: $rid" \
  "$DETECTOR/events?runId=$RUN_ID&producer=SHOP&requestId=$PROFILE_RID")
printf '%s' "$events" | grep -q "\"requestId\":\"$PROFILE_RID\"" \
  || { echo "FAIL Detector не сохранил AccessLog для $PROFILE_RID: $events"; exit 1; }
echo "   OK   Detector сохранил AccessLog Shop с requestId=$PROFILE_RID"
DETECTOR_VERIFY

step "6. Detector: 12 неудачных входов с одного IP за минуту дают инцидент CS-01"
# Синтетическая пачка для демонстрации CS-01 (доставка из Shop проверена на шаге 5a; доставка из Gateway — отдельная задача).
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

step "7. Проверка логов: JSON и отсутствие секретов"
./scripts/check-logs.sh "$password" "$token"
