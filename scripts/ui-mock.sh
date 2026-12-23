#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."

command -v node >/dev/null 2>&1 || { echo "Нужен Node.js 22 или новее: https://nodejs.org" >&2; exit 1; }
node -e 'process.exit(parseInt(process.versions.node) >= 22 ? 0 : 1)' \
  || { echo "Нужен Node.js 22 или новее, сейчас $(node --version)" >&2; exit 1; }

exec node apps/lab-control/src/test/ui/mock/run.mjs "$@"
