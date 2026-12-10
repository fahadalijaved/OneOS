#!/usr/bin/env bash
# Dumps the effective phone profiles and images (the real Kotlin model, as a normal release build switches them)
# to JSON for scripts/site/gen-site.py. Usage: scripts/site/dump-model.sh [out.json]   (default: scripts/site/model.json)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
out="$(realpath -m "${1:-$here/model.json}")"
cd "$repo/app-android"
rm -f "$out"
ONEOS_SITE_DUMP="$out" ./gradlew --offline :core:model:cleanTest :core:model:test --tests 'com.fahadali.oneos.core.model.SiteDumpTest' -q
test -s "$out" || { echo "dump-model: $out was not written" >&2; exit 1; }
echo "wrote $out"
