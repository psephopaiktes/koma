#!/usr/bin/env bash
# Usage: scripts/prepare-beta.sh ANDROID_RUN_ID app-beta-unsigned.apk signed.apk
# Sign a copy of the exact Android artifact locally. Keep the key outside Git.
set -euo pipefail
[[ $# == 3 && $1 =~ ^[1-9][0-9]*$ && -f $2 && -f $3 ]] || {
  echo 'Usage: scripts/prepare-beta.sh ANDROID_RUN_ID unsigned.apk signed.apk' >&2
  exit 2
}
dest="$(cd "$(dirname "$0")/.." && pwd)/dist/beta"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
digest() { shasum -a 256 < "$1" | awk '{print $1}'; }

git init -q "$work"
cp "$2" "$work/KOMA.apk"
git -C "$work" add -f KOMA.apk
cp "$3" "$work/KOMA.apk"
git -C "$work" diff --binary --no-ext-diff --no-textconv --src-prefix=a/ --dst-prefix=b/ -- KOMA.apk > "$work/signed.patch"
grep -qx 'GIT binary patch' "$work/signed.patch"
git -C "$work" restore KOMA.apk
git -C "$work" apply signed.patch
[[ $(digest "$work/KOMA.apk") == "$(digest "$3")" ]]
printf '%s %s %s\n' "$1" "$(digest "$2")" "$(digest "$3")" > "$work/metadata"
mkdir -p "$dest"
cp "$work/metadata" "$work/signed.patch" "$dest/"
