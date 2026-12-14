#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
stage=$(mktemp -d "$PWD/build/magisk.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
out="$PWD/build/livevoicemail-privapp-magisk.zip"
xml=system/etc/permissions/privapp-permissions-com.sujal.livevoicemail.xml
files=(module.prop post-fs-data.sh service.sh "$xml")
install -m644 magisk-module/module.prop "$stage/"
install -Dm644 "magisk-module/$xml" "$stage/$xml"
for script in post-fs-data.sh service.sh; do
    sh -n "magisk-module/$script"
    install -m755 "magisk-module/$script" "$stage/"
done
(cd "$stage" && zip -q module.zip "${files[@]}")
unzip -tq "$stage/module.zip"
diff -u <(printf '%s\n' "${files[@]}") <(unzip -Z1 "$stage/module.zip")
for file in "${files[@]}"; do
    unzip -p "$stage/module.zip" "$file" | cmp "magisk-module/$file" -
done
mv "$stage/module.zip" "$out"
