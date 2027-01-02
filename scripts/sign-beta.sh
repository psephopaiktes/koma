#!/usr/bin/env bash
# Run in a private working directory with Android Build Tools on PATH.
# Arguments: verified unsigned APK, new output APK, private key store, password file.
set -euo pipefail
[[ $# == 4 && -s $1 && ! -e $2 && -s $3 && -s $4 ]] || {
  echo "Usage: sign-beta.sh unsigned.apk output.apk keystore.p12 password-file" >&2
  exit 2
}
umask 077
expected=0a64b8da5db706e532f61c768cb364489bf887b4e3fae2f8e7ec44a78fb1719f
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
aapt dump badging "$1" > "$tmp/badging"
grep "^package: name='dev.koma.camera.beta' " "$tmp/badging"
apksigner sign --ks "$3" --ks-key-alias koma-beta --ks-pass "file:$4" \
  --v4-signing-enabled false --out "$tmp/verified.apk" "$1"
apksigner verify --print-certs "$tmp/verified.apk" > "$tmp/certs"
grep -Fx "Signer #1 certificate SHA-256 digest: $expected" "$tmp/certs"
mv "$tmp/verified.apk" "$2"
sha256sum "$2"
