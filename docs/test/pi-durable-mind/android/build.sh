#!/usr/bin/env bash
set -euo pipefail
tools="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$tools/../../../.." && pwd)"
root="$tools/.."
export npm_config_cache="${npm_config_cache:-$(mktemp -d)}"
# Both lockfiles pin exact artifacts. No package lifecycle scripts run.
npm ci --prefix "$root" --ignore-scripts --no-audit --no-fund
npm ci --prefix "$tools/bundler" --ignore-scripts --no-audit --no-fund
"$tools/bundler/node_modules/.bin/esbuild" "$tools/portable.mjs" \
    --bundle --platform=browser --target=chrome119 --minify --legal-comments=external \
    --outfile="$repo/app/src/main/assets/mind-device/pi.js"
