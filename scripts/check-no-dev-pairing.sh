#!/usr/bin/env bash
# SF-034 (owner rule, 2026-12-06): a production build has no automatic-pairing code. Looks inside the built production artifacts
# (the release APKs' dex files, the desktop jars) for the DEV-only class names; run after a production build (prepush does).
set -u
cd "$(dirname "$0")/.."
found=0; looked=0
for apk in $(find mobile tv -path '*build/outputs/apk/release/*.apk' 2>/dev/null); do
  looked=$((looked+1))
  for dex in $(unzip -Z1 "$apk" 'classes*.dex'); do
    if unzip -p "$apk" "$dex" | LC_ALL=C grep -aq -e 'DevAutoPair' -e 'DevPairFile'; then echo "FOUND DEV pairing code in $apk ($dex)"; found=1; fi
  done
done
for jar in $(find shared/client shared/desktop-client -path '*build/libs/*.jar' 2>/dev/null); do
  looked=$((looked+1))
  if unzip -l "$jar" | grep -q -e 'DevAutoPair' -e 'DevPairFile'; then echo "FOUND DEV pairing code in $jar"; found=1; fi
done
for dir in shared/client/build/classes shared/desktop-client/build/classes; do
  [ -d "$dir" ] || continue
  looked=$((looked+1))
  if find "$dir" -path '*/test/*' -prune -o \( -name '*DevAutoPair*' -o -name '*DevPairFile*' \) -print | grep -q .; then echo "FOUND DEV pairing classes under $dir"; found=1; fi
done
[ "$looked" -gt 0 ] || { echo "No production artifacts to check: build first"; exit 1; }
[ "$found" -eq 0 ] && echo "No automatic-pairing code in $looked production artifacts"
exit $found
