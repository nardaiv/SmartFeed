#!/usr/bin/env bash
# Sign an update file for a manual upload (plan.md §15 R5). Writes <file>.sig: one line of base64,
# the ECDSA P-256 signature (DER) over the file's SHA-256. Releases are signed by release.yml instead.
#   scripts/sign-firmware.sh <firmware.bin|www.html.gz> [private-key-path]
set -euo pipefail
[[ $# -ge 1 ]] || { echo "usage: $0 <file> [key]" >&2; exit 2; }
file=$1
key=${2:-${FW_SIGNING_KEY_FILE:-$HOME/.smartfeed/fw_signing_key.pem}}
[[ -f $file ]] || { echo "error: no such file: $file" >&2; exit 2; }
[[ -f $key ]] || { echo "error: no signing key at $key (scripts/gen-signing-key.sh creates one)" >&2; exit 2; }
openssl dgst -sha256 -sign "$key" "$file" | base64 -w0 >"$file.sig"
echo >>"$file.sig"
# Self-check with the public half, so a wrong key is caught here and not on the feeder.
openssl dgst -sha256 -verify <(openssl ec -in "$key" -pubout 2>/dev/null) \
  -signature <(base64 -d "$file.sig") "$file" >/dev/null
echo "wrote $file.sig"
