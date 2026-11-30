#!/usr/bin/env sh
# Проверка логов запущенного стенда: ./scripts/check-logs.sh [секрет...]
# 1. Каждая строка stdout Java-сервисов - JSON-событие (logstash).
# 2. В логах сервисов и журналах решений нет значений секретов из .env, JWT, Bearer-токенов
#    и дополнительных значений из аргументов (например, пароля и токена демо-пользователя).
# Найденные значения не печатаются: выводятся только сервис и имя проверки.
set -eu
cd "$(dirname "$0")/.."

[ -f .env ] || { echo "Нет .env: сначала запусти ./scripts/start.sh" >&2; exit 1; }

services="lab-control lab-gateway shop-vulnerable shop-protected lab-detector"
with_decisions="lab-gateway shop-vulnerable shop-protected"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failed=0

for service in $services; do
  docker compose logs --no-color --no-log-prefix "$service" > "$work/$service.log"
  total=$(grep -c . "$work/$service.log" || true)
  plain=$(grep . "$work/$service.log" | grep -cv '^{"@timestamp":.*}$' || true)
  if [ "$total" -eq 0 ]; then
    echo "FAIL $service: нет логов (сервис не запущен?)"
    failed=1
  elif [ "$plain" -ne 0 ]; then
    echo "FAIL $service: $plain из $total строк не JSON, первая:"
    grep . "$work/$service.log" | grep -v '^{"@timestamp":.*}$' | head -n 1 | cut -c1-200
    failed=1
  else
    echo "OK   $service: $total строк, все JSON"
  fi
done

for service in $with_decisions; do
  docker compose exec -T "$service" sh -c 'cat /app/logs/decisions.jsonl 2>/dev/null || true' \
    >> "$work/$service.log"
done
docker compose logs --no-color --no-log-prefix db > "$work/db.log" 2>/dev/null || true

leak() {
  # $1 - имя проверки для вывода, остальное - аргументы grep
  name=$1
  shift
  found=0
  for file in "$work"/*.log; do
    if grep -q "$@" "$file"; then
      echo "FAIL утечка [$name] в $(basename "$file" .log)"
      found=1
    fi
  done
  [ "$found" -eq 0 ] || failed=1
}

checked=0
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in
    \#*|'') continue ;;
  esac
  key=${line%%=*}
  value=${line#*=}
  case "$key" in
    *TOKEN*|*SECRET*|*PASSWORD*)
      if [ ${#value} -ge 8 ]; then
        leak "$key" -F -e "$value"
        checked=$((checked + 1))
      fi
      ;;
  esac
done < .env

index=0
for value in "$@"; do
  index=$((index + 1))
  if [ ${#value} -ge 6 ]; then
    leak "аргумент $index" -F -e "$value"
  fi
done

leak "JWT" -E 'eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}'
leak "Bearer-токен" -E '[Bb]earer [A-Za-z0-9._~+/-]{8,}'

if [ "$failed" -ne 0 ]; then
  echo "Проверка логов не пройдена"
  exit 1
fi
echo "OK   секреты не найдены: $checked значений из .env, $# из аргументов, шаблоны JWT и Bearer"
