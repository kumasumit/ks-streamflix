#!/usr/bin/env bash
# Installs a StreamFlix DEV .dmg (client or server) into ~/Applications/aiDevTest, and nowhere else.
# Usage: scripts/install-mac-dev.sh <client|server> <path to the .dmg>
# Safe by construction (KS-Suite specs/dev-loop.md, "Safe file operations"): the only thing it ever removes is
# "$HOME/Applications/aiDevTest/<exact app name>.app", after every part of that path has been checked.
set -euo pipefail

kind="${1:?usage: install-mac-dev.sh <client|server> <dmg>}"
dmg="${2:?usage: install-mac-dev.sh <client|server> <dmg>}"
[[ -f "$dmg" ]] || { echo "not a file: $dmg" >&2; exit 1; }

case "$kind" in
    client) app_name="KS StreamFlix DEV.app";        bundle_id="com.ks.streamflix.client.dev" ;;
    server) app_name="KS StreamFlix Server DEV.app"; bundle_id="com.ks.streamflix.dev" ;;
    *) echo "kind must be client or server, not '$kind'" >&2; exit 1 ;;
esac

home="${HOME:?HOME is not set}"
[[ "$home" == /Users/* && "$home" != *".."* ]] || { echo "unexpected HOME: $home" >&2; exit 1; }
dest="$home/Applications/aiDevTest"
target="$dest/$app_name"
# The expected folder and name, checked before anything is removed.
[[ "$dest" == "$home/Applications/aiDevTest" && "$dest" != "/Applications"* && "$dest" != *".."* ]] || { echo "bad destination: $dest" >&2; exit 1; }
[[ -n "$app_name" && "$app_name" == *.app && "$app_name" != */* && "$app_name" != *".."* ]] || { echo "bad app name: $app_name" >&2; exit 1; }
[[ "$target" == "$dest/$app_name" ]] || { echo "bad target: $target" >&2; exit 1; }
mkdir -p -- "$dest"

# Mount read-only, with no Finder window; read the mount point from hdiutil's plist, never guess it.
plist="$(mktemp -t ksmount)"
mount_point=""
cleanup() {
    if [[ -n "$mount_point" && -d "$mount_point" ]]; then hdiutil detach "$mount_point" -quiet || hdiutil detach -force "$mount_point" -quiet || true; fi
    rm -f -- "${plist:?}"
}
trap cleanup EXIT
hdiutil attach -plist -nobrowse -readonly -noverify "$dmg" > "$plist"
mount_point="$(python3 -I - "$plist" <<'PY'
import plistlib, sys
with open(sys.argv[1], 'rb') as f:
    entities = plistlib.load(f)["system-entities"]
points = [e["mount-point"] for e in entities if "mount-point" in e]
if len(points) != 1:
    sys.exit("expected exactly one mount point, got %r" % points)
print(points[0])
PY
)"
[[ -n "$mount_point" && -d "$mount_point" && "$mount_point" == /Volumes/* ]] || { echo "unexpected mount point: '$mount_point'" >&2; exit 1; }

source_app="$mount_point/$app_name"
[[ -d "$source_app" ]] || { echo "the disk image has no '$app_name' (found: $(ls "$mount_point"))" >&2; exit 1; }
found_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$source_app/Contents/Info.plist")"
[[ "$found_id" == "$bundle_id" ]] || { echo "bundle id is '$found_id', expected '$bundle_id'" >&2; exit 1; }

# Never replace an app that is running.
if pgrep -f "$target/Contents/MacOS" > /dev/null; then echo "$app_name is running from $target: quit it first" >&2; exit 1; fi

# The one removal: the exact folder, only when it sits directly in $dest and is a real directory (not a link).
if [[ -e "$target" || -L "$target" ]]; then
    [[ -d "$target" && ! -L "$target" && "$(dirname -- "$target")" == "$dest" && "$(basename -- "$target")" == "$app_name" ]] \
        || { echo "refusing to remove $target" >&2; exit 1; }
    rm -rf -- "${target:?}"
fi
ditto "$source_app" "$target"
xattr -dr com.apple.quarantine "$target" 2>/dev/null || true
echo "installed $app_name ($found_id) in $dest"
