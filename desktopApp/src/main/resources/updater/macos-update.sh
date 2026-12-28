#!/bin/sh
# Bundled local helper for fully automatic macOS DMG updates. Never downloads or
# runs a remote helper. The app prepares private staging and exits; this script
# verifies the DMG, mounts it read-only, copies the single BitChord.app bundle
# beside the installed one, swaps atomically with a rollback backup, and relaunches.
set -eu
PATH=/usr/bin:/bin:/usr/sbin:/sbin
export PATH
unset APPIMAGE APPDIR OWD ARGV0 LD_LIBRARY_PATH LD_PRELOAD LD_AUDIT \
    BITCHORD_UPDATE_READY_FILE BITCHORD_UPDATE_TOKEN BITCHORD_UPDATE_EXPECTED_VERSION \
    BITCHORD_UPDATE_EXPECTED_LAUNCHER 2>/dev/null || :
umask 077
pid=${1:?parent pid}
current=${2:?current app bundle}
package=${3:?verified disk image}
backup=${4:?backup bundle}
ready=${5:?readiness path}
token=${6:?operation token}
version=${7:?target version}
operation=${8:?operation directory}
expected=${9:?expected SHA-256}
shutdown_polls=${10:-120}
startup_polls=${11:-90}
pause=${12:-1}
skip_launch=${13:-0}

staging=""
mount=""
mounted=0
moved_old=0
installed=0
parent_dir=$(dirname -- "$current")
current_name=$(basename -- "$current")
staging="$parent_dir/.BitChord.update-staging-$token.app"
log_file="$operation/install.log"

log() { printf '%s stage=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" | tee -a "$log_file"; }
progress() { log "$1"; printf '%s\n' "$1" > "$operation/status"; }
finish() {
    log "$1"
    printf '%s\n' "$1" > "$operation/status"
    printf '%s\n' "$1" > "$operation/completed"
    cleanup
    trap - 0
    exit "$2"
}
regular() { [ ! -L "$1" ] && [ -f "$1" ]; }
directory() { [ ! -L "$1" ] && [ -d "$1" ]; }
alive() {
    state=$(/bin/ps -p "$1" -o stat= 2>/dev/null) || return 1
    state=$(printf '%s' "$state" | tr -d '[:space:]')
    [ -n "$state" ] || return 1
    case "$state" in Z*) return 1 ;; esac
    return 0
}
checksum() {
    value=$(/usr/bin/shasum -a 256 "$1" 2>/dev/null) || return 1
    printf '%s' "${value%% *}"
}
detach_image() {
    if [ "$mounted" -eq 1 ] && [ -n "$mount" ]; then
        /usr/bin/hdiutil detach "$mount" -quiet >/dev/null 2>&1 || \
            /usr/bin/hdiutil detach "$mount" -force -quiet >/dev/null 2>&1 || :
        mounted=0
    fi
}
cleanup() {
    detach_image
    if [ "$installed" -eq 0 ] && [ -n "$staging" ] && directory "$staging" &&
        [ "$staging" = "$parent_dir/.BitChord.update-staging-$token.app" ]; then
        /bin/rm -rf "$staging" 2>/dev/null || log 'staging-cleanup-deferred'
    fi
    if regular "$package" && [ "$(dirname -- "$package")" = "$operation/payload" ]; then
        /bin/rm -f "$package" 2>/dev/null || log 'payload-cleanup-deferred'
    fi
}
trap cleanup 0
trap '' HUP
trap 'finish interrupted 1' INT TERM

# All paths are absolute, newline-free, and the operation directory is private.
case "$current:$package:$backup:$ready:$operation:$staging" in *'
'*) exit 1 ;; esac
for path in "$current" "$package" "$backup" "$ready" "$operation" "$staging"; do
    case "$path" in /*) ;; *) exit 1 ;; esac
done
[ "$ready" = "$operation/window-ready" ] || finish 'invalid-readiness-operation' 1
[ "$(cat "$operation/request.token" 2>/dev/null || :)" = "$token" ] || finish 'invalid-operation-token' 1
[ ! -e "$operation/completed" ] && [ ! -L "$operation/completed" ] || exit 1
expected=$(printf '%s' "$expected" | tr 'A-F' 'a-f')
case "$pid:$token:$version" in *[!0-9a-zA-Z.:_-]*|:*) finish 'invalid-operation-identity' 1 ;; esac
[ "$pid" -gt 1 ] && [ "${#token}" -eq 32 ] || finish 'invalid-operation-identity' 1
case "$expected" in *[!0-9a-f]*) finish 'invalid-expected-checksum' 1 ;; esac
[ "${#expected}" -eq 64 ] || finish 'invalid-expected-checksum' 1
[ "$(stat -f '%u' "$operation" 2>/dev/null || :)" = "$(id -u)" ] || finish 'insecure-operation-directory' 1
[ "$backup" = "$current.previous-$token" ] || finish 'invalid-backup-path' 1
[ "$staging" = "$parent_dir/.BitChord.update-staging-$token.app" ] || finish 'invalid-staging-path' 1
case "$package" in "$operation"/*) ;; *) finish 'package-outside-operation' 1 ;; esac
directory "$current" && regular "$current/Contents/Info.plist" && regular "$current/Contents/MacOS/BitChord" ||
    finish 'invalid-current-bundle; no files changed' 1
regular "$package" || finish 'invalid-package-path; no files changed' 1
[ ! -e "$backup" ] && [ ! -L "$backup" ] || finish 'backup-already-exists; no files changed' 1
[ ! -e "$staging" ] && [ ! -L "$staging" ] || finish 'staging-already-exists; no files changed' 1
[ -w "$parent_dir" ] || finish 'installation-not-writable; no files changed' 1
[ ! -e "$ready" ] && [ ! -L "$ready" ] || finish 'stale-readiness-marker; no files changed' 1

log "helper-started pid=$$ parent_pid=$pid current=$current package=$package backup=$backup target=$version"
progress 'waiting-for-app-exit'
printf 'armed\n' > "$operation/armed"
count=0
while alive "$pid"; do
    [ ! -e "$operation/abort" ] || finish 'aborted-before-shutdown; no files changed' 1
    [ "$count" -lt "$shutdown_polls" ] || finish 'old-process-shutdown-timeout; no files changed' 1
    sleep "$pause"
    count=$((count + 1))
done
[ ! -e "$operation/abort" ] || finish 'aborted-before-replacement; no files changed' 1
log 'old-process-exited'

progress 'verifying-package'
actual=$(checksum "$package") || finish 'package-checksum-unavailable; no files changed' 1
[ "$actual" = "$expected" ] || finish 'package-checksum-mismatch; no files changed' 1

# Mount read-only at a private mountpoint, validate the single app inside.
mount="$operation/mount"
mkdir "$mount" || finish 'mountpoint-failed; no files changed' 1
/usr/bin/hdiutil attach -nobrowse -readonly -noautoopen -mountpoint "$mount" "$package" \
    > "$operation/mount.log" 2>&1 || finish 'disk-image-mount-failed; no files changed' 1
mounted=1
set -- "$mount"/*.app
[ "$#" -eq 1 ] && directory "$1" && regular "$1/Contents/Info.plist" && regular "$1/Contents/MacOS/BitChord" &&
    [ -x "$1/Contents/MacOS/BitChord" ] || finish 'disk-image-missing-bit-chord-app; no files changed' 1
source_app=$1
identifier=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$source_app/Contents/Info.plist" 2>/dev/null || :)
[ "$identifier" = "com.music.bitchord.desktop" ] || finish 'disk-image-bundle-identifier-mismatch; no files changed' 1
exe_name=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$source_app/Contents/Info.plist" 2>/dev/null || :)
[ "$exe_name" = "BitChord" ] || finish 'disk-image-executable-mismatch; no files changed' 1
# The public app version lives in BitChord.cfg (-Dbitchord.version=). CFBundleShortVersionString
# comes from the native package version and can include a build counter (for example 1.11.1032),
# so prefer the launcher config and accept the bundle version only as a fallback.
cfg="$source_app/Contents/app/BitChord.cfg"
public_version=""
if regular "$cfg"; then
    public_version=$(sed -n 's/.*-Dbitchord\.version=\([^[:space:]]*\).*/\1/p' "$cfg" 2>/dev/null | head -n 1)
fi
native_version=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$source_app/Contents/Info.plist" 2>/dev/null || :)
if [ -n "$public_version" ]; then
    [ "$public_version" = "$version" ] ||
        finish "disk-image-version-mismatch expected=$version actual=$public_version; no files changed" 1
else
    case "$native_version" in
        "$version"|"$version".*) ;;
        *) finish "disk-image-version-mismatch expected=$version actual=$native_version; no files changed" 1 ;;
    esac
fi
/usr/bin/ditto "$source_app" "$staging" || finish 'staging-copy-failed; no files changed' 1
[ "$(stat -f '%u' "$staging" 2>/dev/null || :)" = "$(id -u)" ] || finish 'insecure-staging-ownership; no files changed' 1
directory "$staging" && regular "$staging/Contents/Info.plist" && [ -x "$staging/Contents/MacOS/BitChord" ] ||
    finish 'staged-bundle-incomplete; no files changed' 1
copied_id=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$staging/Contents/Info.plist" 2>/dev/null || :)
[ "$copied_id" = "com.music.bitchord.desktop" ] || finish 'staged-bundle-invalid; no files changed' 1
detach_image
[ "$mounted" -eq 0 ] || finish 'disk-image-detach-failed; no files changed' 1
/bin/sync
log "staging-verified path=$staging version=$version native_version=$native_version"

progress 'replacing-app-bundle'
mv "$current" "$backup" || finish 'backup-move-failed; no files changed' 1
moved_old=1
if ! mv "$staging" "$current"; then
    if mv "$backup" "$current"; then moved_old=0; fi
    finish 'bundle-replacement-failed; previous bundle restored' 1
fi
installed=1
log "replacement-complete path=$current backup=$backup version=$version"

if [ "$skip_launch" = "1" ]; then
    finish 'success-installed; launch skipped' 0
fi
launcher="$current/Contents/MacOS/BitChord"
progress 'launching-updated-app'
# Relaunch through Launch Services with the readiness handshake in the environment.
# Executing the launcher directly from this shell helper bypasses Launch Services and
# creates a second Dock tile and a bad recent-apps entry; /usr/bin/open preserves the
# app's Launch Services identity. --env flags must precede the bundle path.
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$current" >/dev/null 2>&1 || :
/usr/bin/open -n -W --env "BITCHORD_UPDATE_READY_FILE=$ready" --env "BITCHORD_UPDATE_TOKEN=$token" --env "BITCHORD_UPDATE_EXPECTED_VERSION=$version" --env "BITCHORD_UPDATE_EXPECTED_LAUNCHER=$launcher" "$current" </dev/null >> "$operation/launch.log" 2>&1 &
launched=$!
log "relaunch-requested pid=$launched"
progress 'waiting-for-updated-window'
count=0
dead=0
while [ "$count" -lt "$startup_polls" ]; do
    if regular "$ready" && [ "$(wc -c < "$ready" 2>/dev/null || printf 9999)" -le 1024 ] &&
        grep -Fqx -- "token=$token" "$ready" && grep -Fqx -- "version=$version" "$ready" &&
        grep -Fqx -- "state=gui-ready" "$ready"; then
        new_pid=$(sed -n 's/^pid=//p' "$ready")
        case "$new_pid" in ''|*[!0-9]*) ;; *)
            if alive "$new_pid"; then
                progress 'cleaning-up-previous-version'
                if [ "$backup" = "$current.previous-$token" ] && directory "$backup"; then
                    /bin/rm -rf "$backup" && log 'backup-cleaned-after-gui-confirmed' ||
                        log 'backup-cleanup-deferred; remove failed'
                fi
                finish 'success-gui-confirmed' 0
            fi ;;
        esac
    fi
    if alive "$launched"; then
        dead=0
    else
        dead=$((dead + 1))
        if [ "$dead" -ge 3 ]; then
            /bin/mv "$current" "$operation/failed.app" 2>/dev/null || finish 'relaunch-exited; backup preserved' 1
            if /bin/mv "$backup" "$current"; then
                installed=0; moved_old=0
                /bin/rm -rf "$operation/failed.app" 2>/dev/null || true
                if [ -x "$current/Contents/MacOS/BitChord" ]; then
                    /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$current" >/dev/null 2>&1 || :
                    /usr/bin/open -n "$current" </dev/null >> "$operation/launch.log" 2>&1 &
                    log "previous-version-relaunch-requested pid=$!"
                fi
                finish 'relaunch-exited; previous bundle restored' 1
            fi
            finish 'relaunch-exited; backup preserved' 1
        fi
    fi
    sleep "$pause"
    count=$((count + 1))
done
finish 'gui-confirmation-pending; new version installed; backup retained' 2
