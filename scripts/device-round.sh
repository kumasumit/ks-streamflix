#!/usr/bin/env bash
# One command for a StreamFlix DEV device round on the Google TV and the Pixel (about 10 minutes). Owner, 2026-12-14: "the development process has to be fast".
#   scripts/device-round.sh FOLDER        FOLDER holds the verified DEV build files (ks-streamflix-dev-*-android.apk, *-google-tv.apk, *-server-macos-arm64.dmg)
#   scripts/device-round.sh -r RUN_ID [-n ARTIFACT]   downloads the Release DEV run's artifacts (../scripts/gh-ks.sh; -n: only that artifact, e.g. dev-android) and checks SHA256SUMS first
#                                         (no SHA256SUMS in the files: the apk hashes are recorded in the results folder)
# Env: TV_SERIAL (default 192.168.1.7:5555, "skip" leaves it out), PIXEL_SERIAL (default: found by model/mDNS, "skip" leaves it out),
#      DEVICES=tv (or NO_PIXEL=1, or PIXEL_SERIAL=skip): the TV only, connected by its address; the Pixel is never connected or touched,
#      SERVER=app|source|running (default app: the DEV server app in ~/Applications/aiDevTest, installed from the folder's .dmg; source: ./gradlew :desktop:mac:run),
#      KEEP_SERVER=1 (leave the test server running), SKIP_INSTALL=1 (keep the apps already on the devices), OUT_ROOT (results folder).
# What it does: seeds test data in ~/aiDevTest/sf-round only, starts the seeded DEV server on this Mac, installs the DEV apps in parallel, pairs them by the
# DEV auto-pair file, runs scripts/device-round/device-checks.sh on both devices in parallel (PASS/FAIL/SKIP with a screenshot each), prints a table,
# stops the server and exits 1 on any FAIL. DEV apps stay installed; stay-awake and rotation settings are put back. It never touches /Applications or production.
# Skill: ../ks-suite-private/skills/streamflix-device-round/SKILL.md
set -u
root="$(cd "$(dirname "$0")/.." && pwd)"; suite="$(cd "$root/.." && pwd)"; rd="$root/scripts/device-round"
T0=$(date +%s); stamp="$(date +%Y%m%d-%H%M%S)"; out="${OUT_ROOT:-$root/build/device-round/$stamp}"; mkdir -p "$out"
step() { printf '[%3ds] %s\n' $(( $(date +%s) - T0 )) "$*"; }
die() { echo "device-round: $*" >&2; exit 2; }
export PATH="$PATH:$HOME/.local/bin:${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}/platform-tools"

# ---- 1. the build files ----
src=""; run=""; artifact=""
while [ $# -gt 0 ]; do case "$1" in -r) run="${2:?run id}"; shift 2;; -n) artifact="${2:?artifact name}"; shift 2;; -b) src="${2:?folder}"; shift 2;; -h|--help) sed -n 2,15p "$0"; exit 0;; *) src="$1"; shift;; esac; done
if [ -n "$run" ]; then
  src="$out/build-files"; mkdir -p "$src"; step "downloading run $run"
  "$suite/scripts/gh-ks.sh" ks-streamflix run download "$run" ${artifact:+--name "$artifact"} -D "$src" >"$out/download.log" 2>&1 || die "download failed, see $out/download.log"
  find "$src" -mindepth 2 -type f -exec mv -n {} "$src"/ \; 2>/dev/null
fi
[ -d "$src" ] || die "usage: device-round.sh FOLDER | -r RUN_ID"
src="$(cd "$src" && pwd)"
apk_of() { ls "$src"/*"$1"*.apk 2>/dev/null | head -1; }
PHONE_APK="$(apk_of -android)"; TV_APK="$(apk_of -google-tv)"; DMG="$(ls "$src"/*server-macos*.dmg 2>/dev/null | head -1)"
BUILD="$(basename "${PHONE_APK:-${TV_APK:-x}}" | sed -n 's/.*dev+\([0-9a-f]*\).*/\1/p')"
if [ -f "$src/SHA256SUMS" ]; then
  ( cd "$src" && shasum -a 256 -c SHA256SUMS --ignore-missing 2>&1 | grep -v ': OK$' ) && die "SHA256SUMS does not match: $src" || step "SHA256SUMS ok ($src)"
else
  step "WARNING: no SHA256SUMS in $src, build files not verified here; apk hashes recorded in $out/apk-sha256.txt"
  ( cd "$src" && shasum -a 256 *.apk 2>/dev/null ) > "$out/apk-sha256.txt"
fi
step "build ${BUILD:-unknown}: phone apk $([ -n "$PHONE_APK" ] && echo yes || echo no), tv apk $([ -n "$TV_APK" ] && echo yes || echo no), server dmg $([ -n "$DMG" ] && echo yes || echo no)"

# ---- crawl library (device-screen-crawl skill) ----
for p in "$suite/../ks-suite-private/skills/device-screen-crawl/scripts/crawl-lib.sh" "$HOME/.gemini/config/skills/device-screen-crawl/scripts/crawl-lib.sh" "$HOME/.claude/skills/device-screen-crawl/scripts/crawl-lib.sh"; do
  [ -f "$p" ] && { CRAWL_LIB="$p"; break; }
done
[ -n "${CRAWL_LIB:-}" ] || die "crawl-lib.sh (device-screen-crawl skill) not found"; export CRAWL_LIB

# ---- devices ----
serial_of() { adb devices -l | awk -v m="$1" '$2 == "device" && $0 ~ m && $1 !~ /_adb-tls/ {print $1; exit}'; }
serial_any() { adb devices -l | awk -v m="$1" '$2 == "device" && $0 ~ m {print $1; exit}'; }
TV="${TV_SERIAL:-192.168.1.7:5555}"
case "${DEVICES:-all}" in all|tv) ;; *) die "DEVICES must be all or tv";; esac
if [ "${DEVICES:-all}" = tv ] || [ -n "${NO_PIXEL:-}" ] || [ "${PIXEL_SERIAL:-}" = skip ]; then
  # TV only: connect the TV by its address and never run adb-devices.sh (its mDNS step connects the owner's Pixel)
  step "TV only (DEVICES=tv / NO_PIXEL / PIXEL_SERIAL=skip): the Pixel is left alone"
  PIXEL=""; [ "$TV" = skip ] || adb connect "$TV" >"$out/adb-devices.log" 2>&1
else
  "$suite/scripts/adb-devices.sh" >"$out/adb-devices.log" 2>&1
  PIXEL="${PIXEL_SERIAL:-$(serial_of Pixel)}"; [ -n "$PIXEL" ] || PIXEL="$(serial_any Pixel)"
fi
[ "$TV" = skip ] && TV=""; [ "$PIXEL" = skip ] && PIXEL=""
[ -n "$TV" ] && ! adb -s "$TV" get-state >/dev/null 2>&1 && { step "SKIP tv: $TV not connected"; TV=""; }
[ -n "$PIXEL" ] && ! adb -s "$PIXEL" get-state >/dev/null 2>&1 && { step "SKIP pixel: not connected"; PIXEL=""; }
[ -n "$TV$PIXEL" ] || die "no device connected"
[ -n "$TV" ] && [ -z "$TV_APK" ] && { step "SKIP tv: no google-tv apk in $src"; TV=""; }
[ -n "$PIXEL" ] && [ -z "$PHONE_APK" ] && { step "SKIP pixel: no android apk in $src"; PIXEL=""; }

# ---- 2. test data (aiDevTest only) ----
step "seeding test data in ~/aiDevTest/sf-round"
R="$HOME/aiDevTest/sf-round"; DATA="$R/data"
"$rd/seed-data.sh" 2>&1 | sed 's/^/        /' || die "seeding failed"
LIBS="$(python3 -I -c "import json,sys; print(' '.join(l['name'] for l in json.load(open(sys.argv[1]))['libraries']))" "$R/seed.json")"
WITH_SLOW=""; [ -f "$HOME/aiDevTest/sf-075/TV/Slow Horses/Season 04/Slow.Horses.S04E01.mkv" ] && WITH_SLOW=1
OCR_BIN="$R/.bin/ocr"
[ -x "$OCR_BIN" ] && [ "$OCR_BIN" -nt "$rd/ocr.swift" ] || swiftc -O "$rd/ocr.swift" -o "$OCR_BIN" 2>/dev/null || OCR_BIN=""

# ---- 3. the seeded DEV server ----
APP_DIR="$HOME/Applications/aiDevTest"
APP="$APP_DIR/KS StreamFlix Server DEV.app"; SERVER_PID=""
mac_ip() { ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null; }
IP="${MAC_IP:-$(mac_ip)}"; [ -n "$IP" ] || die "this Mac has no LAN address (set MAC_IP)"
stop_server() {
  [ -n "${KEEP_SERVER:-}" ] && { step "server left running (KEEP_SERVER)"; return; }
  [ -n "$SERVER_PID" ] || return
  pkill -f -- "--data $DATA" 2>/dev/null; sleep 1; pkill -9 -f -- "--data $DATA" 2>/dev/null
  step "server stopped"
}
trap 'stop_server' EXIT
pkill -f -- "--data $DATA" 2>/dev/null && sleep 2       # an earlier round's server of this folder only
case "$DATA" in "$HOME"/aiDevTest/sf-round/data) [ -d "$DATA" ] && rm -rf -- "$DATA";; *) die "bad data folder $DATA";; esac
mkdir -p "$DATA"
mode="${SERVER:-app}"
if [ "$mode" = app ]; then
  if [ -n "$DMG" ]; then
    if [ "$(cat "$R/.server-installed" 2>/dev/null)" != "$BUILD" ] || [ ! -d "$APP" ]; then
      step "installing the DEV server app of build $BUILD into ~/Applications/aiDevTest"
      "$root/scripts/install-mac-dev.sh" server "$DMG" >"$out/server-install.log" 2>&1 && printf '%s' "$BUILD" > "$R/.server-installed" || die "server install failed, see $out/server-install.log"
    fi
  elif [ -d "$APP" ]; then step "WARNING: no server dmg in the folder, using the installed DEV server app (build unknown)"
  else step "no server app: building from source"; mode=source; fi
fi
case "$mode" in
  app) ( "$APP/Contents/MacOS/KS StreamFlix Server DEV" --headless --seed "$R/seed.json" --data "$DATA" --bind "$IP" >"$out/server.log" 2>&1 & echo $! > "$R/server.pid" ); SERVER_PID="$(cat "$R/server.pid")";;
  source) ANDROID_HOME="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' "$root/local.properties" 2>/dev/null)}"; export ANDROID_HOME
          step "starting the server from source at $(git -C "$root" rev-parse --short HEAD) (Gradle; the first start takes a few minutes)"
          ( cd "$root" && ./gradlew -PksVariant=dev :desktop:mac:run --args="--headless --seed $R/seed.json --data $DATA --bind $IP" >"$out/server.log" 2>&1 & echo $! > "$R/server.pid" ); SERVER_PID="$(cat "$R/server.pid")";;
  running) step "using the server already running for $DATA"; SERVER_PID="";;
  *) die "SERVER must be app, source or running";;
esac
wait_s=150; [ "$mode" = source ] && wait_s=900
for _ in $(seq 1 "$wait_s"); do [ -s "$DATA/dev-test-server.json" ] && break; sleep 1; done
[ -s "$DATA/dev-test-server.json" ] || die "the test server did not come up in $wait_s s, see $out/server.log"
LOCAL_PORT="$(grep -o 'http://127.0.0.1:[0-9]*' "$out/server.log" | head -1 | sed 's/.*://')"
# the Series library gets its custom name (checks the rename shows on the clients)
python3 -I - "$R/seed.json" "${LOCAL_PORT:-8753}" <<'P' || step "WARNING: could not rename Series to 'TV Shows' (series-name will FAIL)"
import json, sys, urllib.request
seed = json.load(open(sys.argv[1])); base = f"http://127.0.0.1:{sys.argv[2]}/api/v1"
def call(method, path, body=None, token=None):
    req = urllib.request.Request(base + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + token} if token else {})})
    return json.load(urllib.request.urlopen(req, timeout=20))
token = call("POST", "/login", {"name": seed["owner"]["name"], "password": seed["owner"]["password"]})["token"]
libs = call("GET", "/libraries", token=token)["libraries"]
for l in libs:
    if l["kind"] == "shows": call("PUT", f"/libraries/{l['id']}/name", {"displayName": "TV Shows"}, token)
P
step "server up on $IP (build ${BUILD:-?}, mode $mode)"
export PAIR_FILE="$DATA/dev-test-server.json" LIBS WITH_SLOW OCR_BIN

# ---- 4. + 5. devices in parallel ----
run_device() { # run_device KIND SERIAL APK
  APK="$3" "$rd/device-checks.sh" "$1" "$2" "$out/$1" > "$out/$1.log" 2>&1
}
pids=()
[ -n "$TV" ] && { step "tv $TV: install, pair, checks (parallel)"; run_device tv "$TV" "$TV_APK" & pids+=($!); }
[ -n "$PIXEL" ] && { step "pixel $PIXEL: install, pair, checks (parallel)"; run_device phone "$PIXEL" "$PHONE_APK" & pids+=($!); }
# progress: show the log lines as they come
( tail -q -f -n +1 "$out"/tv.log "$out"/phone.log 2>/dev/null | sed -l 's/^/        /' ) & tailpid=$!
for p in "${pids[@]}"; do wait "$p"; done
sleep 1; kill "$tailpid" 2>/dev/null; pkill -f "tail -q -f -n +1 $out/" 2>/dev/null

# ---- 6. summary ----
step "summary (build ${BUILD:-unknown})"
cat "$out"/tv/results.tsv "$out"/phone/results.tsv 2>/dev/null > "$out/results.tsv"
python3 -I - "$out/results.tsv" <<'P'
import sys
rows = [l.rstrip("\n").split("\t") for l in open(sys.argv[1]) if l.strip()]
print(f"{'':5} {'device':6} {'check':22} detail")
for st, dev, name, detail, shot in (r + [""] * (5 - len(r)) for r in rows):
    print(f"{st:5} {dev:6} {name:22} {detail[:110]}")
c = {s: sum(1 for r in rows if r[0] == s) for s in ("PASS", "FAIL", "SKIP")}
print(f"\nPASS {c['PASS']}  FAIL {c['FAIL']}  SKIP {c['SKIP']}")
sys.exit(1 if c["FAIL"] else 0)
P
rc=$?
[ -z "$TV$PIXEL" ] || true
step "done in $(( $(date +%s) - T0 )) s; screenshots, dumps and logs: $out"
exit $rc
