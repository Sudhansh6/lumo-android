#!/usr/bin/env bash
# Rebuilds the vendored OpenUI runtime and the model prompt. The packages are used as published (no source changes):
# esbuild bundles @openuidev/lang-core with Zod into one IIFE; prompt.cjs runs lang-core's generatePrompt on Lumo's
# component library (assets/genui/openui-host.js) and writes OpenUiPrompt.kt. Record the new sha256 in SECURITY_AUDIT.md.
set -euo pipefail
# lang-core's own telemetry opt-outs, for the Node steps on this machine (the phone's CSP already blocks it).
export DO_NOT_TRACK=1 OPENUI_TELEMETRY_DISABLED=1
here=$(cd "$(dirname "$0")" && pwd); work=${OPENUI_BUILD_DIR:-$HOME/workspace/lumo-openui-build}
mkdir -p "$work" && cd "$work"
[ -f package.json ] || npm init -y >/dev/null
npm i --ignore-scripts --save-exact @openuidev/lang-core@1.2.1 zod@4.6.7 esbuild@0.25.12
printf 'export * from "@openuidev/lang-core";\nexport { z } from "zod/v4";\n' > entry.mjs
npx esbuild entry.mjs --bundle --minify --format=iife --global-name=OpenUILang --platform=browser --target=chrome83 --legal-comments=eof \
  --outfile="$here/../src/main/assets/genui/vendor/openui-lang-core-1.2.1.js"
node "$here/prompt.cjs"
shasum -a 256 "$here/../src/main/assets/genui/vendor/openui-lang-core-1.2.1.js"
