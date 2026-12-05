#!/usr/bin/env bash
# Replace the repository and cloud placeholders in one go (plan.md §15 R11).
# Run once from the repo root after creating the GitHub repository (and, if you have one, the server):
#
#   scripts/set-identity.sh <owner/repo> [https://your-cloud-server]
#
# It rewrites:
#   OWNER/REPO                         firmware OTA default, app OTA_REPO, demo transport, docs
#   github.com/OWNER/petfeeder/backend Go module path (go.mod + imports)
#   ghcr.io/OWNER/petfeeder-server     docker compose files, .env.example (owner lower-cased: GHCR needs it)
#   https://cloud.petfeeder.example    firmware + app default server, docs (only if a URL is given)
#
# Only placeholders are touched, so running it twice is harmless. To change a value you already set,
# undo with git first (git checkout -- <files>) and run it again.
set -euo pipefail

usage() { echo "usage: $0 <owner/repo> [https://cloud-url]" >&2; exit 2; }
[[ $# -ge 1 && $# -le 2 ]] || usage
repo=$1
cloud=${2:-}

[[ $repo =~ ^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$ ]] || { echo "error: '$repo' is not owner/repo" >&2; exit 2; }
if [[ -n $cloud ]]; then
  [[ $cloud =~ ^https?://[A-Za-z0-9.-]+(:[0-9]+)?$ ]] || {
    echo "error: cloud URL must look like https://cloud.example.com (no path, no trailing slash)" >&2; exit 2; }
  [[ ${#cloud} -lt 96 ]] || { echo "error: cloud URL too long for the firmware (95 chars max)" >&2; exit 2; }
fi
[[ ${#repo} -lt 64 ]] || { echo "error: owner/repo too long for the firmware (63 chars max)" >&2; exit 2; }
[[ -f plan.md && -d hardware && -d backend ]] || { echo "error: run this from the repository root" >&2; exit 2; }

owner=${repo%%/*}
owner_lc=$(printf '%s' "$owner" | tr '[:upper:]' '[:lower:]')

changed=0
# replace <file> <literal from> <literal to>; literal strings, no regex surprises.
replace() {
  local f=$1 from=$2 to=$3
  [[ -f $f ]] || return 0
  grep -qF -- "$from" "$f" || return 0
  FROM=$from TO=$to perl -pi -e 's/\Q$ENV{FROM}\E/$ENV{TO}/g' "$f"
  echo "  $f"
  changed=$((changed + 1))
}

echo "OWNER/REPO -> $repo"
for f in hardware/include/app_config.h hardware/src/services/storage.h \
         mobile/android-kotlin/app/build.gradle.kts \
         mobile/android-kotlin/app/src/main/java/dev/petfeeder/app/transport/DemoTransport.kt \
         docs/protocol.md; do
  replace "$f" "OWNER/REPO" "$repo"
done

echo "Go module -> github.com/$repo/backend"
while IFS= read -r f; do
  replace "$f" "github.com/OWNER/petfeeder/backend" "github.com/$repo/backend"
done < <(find backend -name '*.go' -o -name go.mod)

echo "Server image -> ghcr.io/$owner_lc/petfeeder-server"
for f in backend/docker-compose.yml backend/docker-compose.tunnel.yml backend/.env.example backend/README.md README.md; do
  replace "$f" "ghcr.io/OWNER/petfeeder-server" "ghcr.io/$owner_lc/petfeeder-server"
done

if [[ -n $cloud ]]; then
  echo "Cloud server -> $cloud"
  for f in hardware/include/app_config.h hardware/src/services/storage.h \
           mobile/android-kotlin/app/build.gradle.kts docs/protocol.md; do
    replace "$f" "https://cloud.petfeeder.example" "$cloud"
  done
else
  echo "Cloud server: skipped (no URL given; the placeholder stays until you deploy)"
fi

echo "$changed file(s) changed."
left=$(grep -rlF -e "OWNER/REPO" -e "github.com/OWNER/" -e "ghcr.io/OWNER/" \
         hardware/include hardware/src backend mobile/android-kotlin/app/src mobile/android-kotlin/app/build.gradle.kts docs 2>/dev/null || true)
[[ -z $left ]] || { echo "Still contains a placeholder (check by hand):"; echo "$left" | sed 's/^/  /'; }
echo "Next: build and test (pio run, go test ./..., ./gradlew assembleDebug), then commit."
