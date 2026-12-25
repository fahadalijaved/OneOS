#!/system/bin/sh
# OneiOS root script: every change the OneOS app makes as root for the iOS 27
# (OneiOS) system is one of the verbs below, and nothing else (docs/oneios.md).
#
# Like oneos_root.sh, the app never runs this file from its own storage. Its
# launcher (OneiosRoot.kt, a fixed text) runs only $STAGE/bin/oneios_root.sh,
# root's and writable by root only, and only with the SHA-256 pinned in the
# app's BuildConfig; status, begin and remove may first install it there.
# Arguments are fixed words, decimal numbers, lowercase hex and plain relative
# paths only.
#
#   status [ikernel-metal]      read only: what is staged, Gunyah readiness, the session, whether
#                               a switch would start (oneios_switch.sh --check, quick: by the
#                               files' ids, nothing hashed; the switch hashes)
#   begin <runtime|image>       start staging one of them into <kind>.new
#   receive <runtime|image> <path> <bytes> <sha256> <mode>
#                               stdin: exactly <bytes> bytes of <path>
#                               (mode 0644 or 0755)
#   script <name> <bytes> <sha256>
#                               stdin: boot_status.sh, OneOSBootStatus.dex,
#                               oneos_boot_icon.png (or oneios_switch.sh /
#                               oneios_return.sh for backward compatibility;
#                               normal setups install them from runtime/scripts/)
#   finish runtime <files> <version> <sessionAbi> <xnuhost> <imageFormats> <placeholder>
#                <kernelBuildId|none> <kernelSha256|none> <kernelXnu|none>
#   finish image <files> <format> <version> <build>
#                               <files> received files (the manifest included)
#                               become $STAGE/<kind>; the facts the app read
#                               from the checked manifest go to <kind>.conf
#                               (runtime.conf also records the runtime's own
#                               kernel, when its runtime.json has one)
#   kbinput <name> <bytes> <sha256> [kb-<BUILD>]
#                               stdin: exactly <bytes> of one kernel-build input
#                               ($STAGE/kb/<name>, or $STAGE/kb-<BUILD>/<name>
#                               for the inputs of another Apple build than
#                               24A446: kb-24B156 for iOS 27.2.1). <name> is
#                               one of the fixed allowlist (the app's
#                               kb/kb.json): profile.toml,
#                               reviewed/pairs/stubs/lead/user.json, the
#                               matcher's files
#                               (match/fixtures/fileset-<id>-symbols.json), or
#                               kernelcache.macho (Apple's
#                               decoded kernelcache: the optional import of a
#                               file a PC wrote; the kernel update fetches it
#                               itself, kbcache). Writable only by this verb
#                               and kbcache.
#   kbcache <bytes> <sha256> [kb-<BUILD>]
#                               Apple's kernelcache that the phone's
#                               oneios-tool fetched from Apple and decoded
#                               ($STAGE/make-kernel/kernelcache.macho, the
#                               tool's fetch and im4p) becomes the cached
#                               kb/kernelcache.macho (or kb-<BUILD>/'s), when
#                               it has <bytes> and
#                               <sha256> (the pin of the app's kb/kb.json;
#                               another one is deleted and refused). The
#                               downloaded IM4P ($STAGE/make-kernel/inputs) is
#                               removed. Never committed, released or shipped:
#                               each phone fetches its own from Apple.
#   kbclean                     the kernel update's work folder goes
#                               ($STAGE/make-kernel: the download's parts, the
#                               decode, a build not activated); kb/, kb-*/ and
#                               their cached kernelcaches stay
#   finish kernel <kc-sha256> <build-id> [kb-<BUILD> <xnu path>]
#                               activate the kernel the phone's oneios-tool built
#                               ($STAGE/make-kernel/out: kernel.kc with its
#                               hashes and records, the audit passed): checks
#                               first (the collection is from this runtime's xnu
#                               and the staged kernelcache: kernel/xnu.macho and
#                               kb/, or for an image set of another build
#                               <xnu path> of the runtime, e.g.
#                               kernel/24B156/xnu.macho, and kb-<BUILD>/, which
#                               must be the staged set's build), then the old set
#                               aside to $STAGE/kernel.prev, the new files in,
#                               image.sha256, image.ids, manifest.json and
#                               image.conf rewritten, a receipt in logs/. The
#                               old set stays as the fallback (restore kernel).
#                               An iOS 16.5 (20F66) set then gets the runtime's
#                               A56 GPU addon (a56_gpu_place: bin/oneios-tool
#                               image a56-gpu-place, kernel.kc.gpuaddon and
#                               owner-trust.json in, the lists rewritten; its
#                               line @@RESULT a56-gpu placed|none|skipped ...).
#                               Refuses during a session.
#   restore kernel              the fallback back: $STAGE/kernel.prev becomes
#                               the image's set again (owner-trust.json and the
#                               GPU addon as it kept them), with its own receipt.
#                               Refuses with no fallback or during a session.
#   repair-ikernel
#     Restore supported cache files with the verified runtime tool, then verify; never start a session.
#   update-ikernel
#     Download, migrate and verify native iOS 27.3. Switching is a separate user action.
#     With no native iOS yet, it first makes the 24B156 one from the staged image.
#   remove-old-ios
#     Delete the iOS copy the 27.3 update replaced, once 27.3 is installed and whole (or unused .v54-* leftovers when
#     no native iKernel root is installed). Works on any selected engine while iOS is stopped.
#   prepare-macos [ipsw_path_or_url]
#     Prepare the separate experimental macOS root ($STAGE/ikernel-macos-root) using the verified runtime tool
#     (oneios-tool phone ikernel prepare-macos --local "$STAGE"). Never touches $STAGE/ikernel-root or $STAGE/image/.
#     Refuses during an open session.
#   gunyah-prepare
#     Assemble the Gunyah guest over the installed iOS image, with the staged runtime's verified kit. Ends a setup that
#     still runs without its app.
#   gunyah-reset
#     Delete the Gunyah guest, its iOS data and what a failed setup left. The installed iOS image stays.
#   ikernel-storage show|auto|<GiB>
#     Read iKernel storage or change the shared capacity while iOS is stopped.
#   storage show
#     Read only: what iOS uses on the phone, one line per id (KiB), and the free space.
#   storage clean <downloads|kernel-backup|ikernel|hosted-data|remove-macos>...
#     Delete unfinished downloads and old caches, the replaced kernel backup, unused engine data (ikernel only when
#     Hosted XNU/Gunyah is selected; hosted-data only when iKernel/Gunyah is selected), or the experimental macOS root
#     and scratch (remove-macos, never touching iOS ikernel-root). Never deletes what is in use.
#   switch <versionCode> <ack> [hosted|takeover] [xnu|ikernel|ikernel-metal|gunyah]
#                               the preflight, then the session, detached, in
#                               init's mount namespace (ack 1 = the
#                               experimental tick; takeover = the Android
#                               takeover's toggle, passed to the switch as
#                               ONEIOS_SESSION_MODE=takeover; ikernel = native
#                               iKernel engine, forces takeover and exports
#                               ONEIOS_ENGINE=ikernel; ikernel-metal also
#                               requires the automatic profile and hardware
#                               graphics confirmation; gunyah = the Gunyah
#                               runtime of OneiOS (by Cris), hosted, exports
#                               ONEIOS_ENGINE=gunyah; hosted/xnu or omitted:
#                               xnuhost.conf decides)
#   return                      Back to One UI: runs oneios_return.sh, detached,
#                               in init's mount namespace. With no open session
#                               that script does nothing
#   remove                      delete the stage (never during a session)
#   check <id>                  one hardware check (docs/oneios.md, "Hardware
#                               checks"): a phone tool of the staged runtime's
#                               bin/, run beside One UI with a time limit; a
#                               tool that has not finished is ended and what it
#                               changed is put back. Never during a session
#   uncheck <id>                the put-back step of <id> alone, for a check
#                               whose root command the app had to end
#   checkfile <id>              the picture a camera check wrote, in base64
#   switchlog <offset>          read only: follow switch.log at a byte offset
#                               for at most 5 minutes and 1 MiB
#   logs                        read only: the session logs in the stage (this
#                               session's or the last one's xnuhost.log, the
#                               five earlier ones, the switch's, the return's
#                               and the helpers'), each with its size, the time
#                               of its last line and its last lines
#   logfile <id> <end> <bytes>  read only: up to <bytes> bytes (1 MiB at most)
#                               of one of them, whole lines, ending at byte
#                               <end> (0 = the end of the file)
#   tool <work|read>            OneiOS's Rust tools of the staged runtime
#                               (bin/oneios-tool serve) for one flow of the
#                               app, on the app's pipe: one request a line
#                               in, progress and results out, until the app
#                               closes the pipe. work: the Make iOS image
#                               steps, never during a session; read: also
#                               during one (the tool refuses its heavy
#                               requests then)
#   untool                      the backstop: ends every process of the
#                               staged bin/oneios-tool serve (SIGTERM, 2 s,
#                               SIGKILL)
#   conf <load|show|check|set|unset|write|write-force|restore|engine>
#                               xnuhost's switches: the separate mutable
#                               $STAGE/config/xnuhost.conf (outside image/ and
#                               manifest.json, overriding image defaults)
#                               through the staged bin/oneios-tool (switches
#                               --json, conf show|check|set|unset|write|restore)
#                               on root's copy in $STAGE/conf; changes land
#                               atomically in $STAGE/config/xnuhost.conf without
#                               touching image/, manifest.json, image.sha256,
#                               image.ids or kernel.prev/.
#                               stdin: set's NAME=VALUE lines, unset's names,
#                               engine's word (xnu or ikernel), write's and
#                               check's text (64 KiB at most).
#                               load, show and check only read; the others
#                               never during a session. A tool without conf:
#                               the plain file, no checks
#   corefp-place <apk...|dir>   the FairPlay kit onto the staged image set,
#                               from the installed Apple Music package's APKs
#                               (base.apk plus any Play Store split APKs under
#                               /data/app/~~.../, owned by system 1000 or root 0)
#                               or a fetched folder of the stage
#                               (`corefetch`, removed once placed or `none`):
#                               the staged runtime's oneios-tool writes
#                               overlay/userland/corefp/... and a
#                               manifest.json into root's scratch folder,
#                               root checks every line (`@@COREFP file:`) and
#                               moves the files into image/, rewriting
#                               image.sha256, image.ids and manifest.json
#                               atomically. Never during a session. The
#                               installed package and the set's build are read
#                               only; a package with no libCoreFP.so is `none`.
#   patches                     read only: what the staged set and its runtime
#                               carry of the FairPlay, Apple ID shim and SAPD
#                               pieces (`image patches --stage STAGE`), one
#                               `@@RESULT patch <id> <state> <detail>` line per
#                               item and `@@RESULT patches <applied> <missing>
#                               <unknown>`. Writes nothing.
#   addon-merge [replace]         the staged runtime's add-on into the image set
#                               (`image addon-merge --stage STAGE --out DIR [--replace]`):
#                               kernel.kc.gpuaddon, overlay/userland/
#                               owner-trust.json and the set's manifest.json,
#                               checked and moved in as corefp-place does.
#                               `replace` takes the runtime's members over the
#                               sidecar's stale ones (a runtime update).
#   sapd-place <kitdir>         the SAPD kit of <kitdir> into the image set
#                               (`image sapd-place --stage STAGE --out DIR
#                               --kit KITDIR`): the same three files.
#   sapd-kit <dir> [replace]    the SAPD kit into a folder of the stage
#                               (`sapd kit-fetch --out DIR`): root checks every
#                               `@@KIT file:` line and what the tool wrote.
#                               `replace` atomically swaps a verified new kit
#                               over an existing folder (e.g. to refresh a kit
#                               missing `oneios-anisetted`), keeping the old
#                               kit intact on any error.
#                               All four refuse during a session, and a refusal
#                               leaves the staged set exactly as it was.
#   corefetch <dir>             the Apple Music packages into a folder of the
#                               stage (`corefp fetch --out DIR`): root checks
#                               every `@@APKFET file:` line against what the
#                               tool wrote. Never during a session; a refusal
#                               leaves no half-fetched folder behind.
#
# Writes: only under $STAGE (/data/local/tmp/oneios), which is root's, mode
# 0700, and separate from OneOS's Android stage. Nothing of One UI's data, no
# property, no SELinux change. switch starts oneios_switch.sh; what that does
# is written at its top. The one exception is check's put-back step: the
# panel's backlight level and the light sensor's enable file, written back to
# the values read before the tool ran.
umask 077
T="${ONEIOS_TEST_ROOT:-}"
if [ -n "$T" ]; then
    [ "$(id -u)" != 0 ] || { echo "@@REFUSED ONEIOS_TEST_ROOT is for tests, never as root"; exit 3; }
fi
STAGE="$T/data/local/tmp/oneios"
OWNER=0
[ -z "$T" ] || OWNER=$(id -u)
EXIT_REFUSED=2
EXIT_USAGE=3
EXIT_FAILED=4
# One file of a runtime package or an image set: 16 GiB at most.
RECEIVE_MAX=17179869184
SCRIPT_MAX=1048576

say() { echo "$*"; }
refuse() { echo "@@REFUSED $*"; exit $EXIT_REFUSED; }
usage() { echo "@@REFUSED usage: $*"; exit $EXIT_USAGE; }
die() { echo "@@FAILED $*"; exit $EXIT_FAILED; }
is_dec() { case "$1" in ''|*[!0-9]*) return 1 ;; esac; [ ${#1} -le 18 ]; }
is_hex64() { case "$1" in *[!0-9a-f]*) return 1 ;; esac; [ ${#1} -eq 64 ]; }
# A relative path of plain segments: no leading slash or dot, no "..", no "//".
is_path() {
    case "$1" in
        ''|/*|*/|.*|*/.*|*..*|*//*|*[!A-Za-z0-9._+/-]*) return 1 ;;
    esac
    [ ${#1} -le 200 ]
}
is_word() { case "$1" in ''|.*|*[!A-Za-z0-9._-]*) return 1 ;; esac; [ ${#1} -le 40 ]; }
# A kernel build id (`oneios-tool kernel build-record`): xnu-<xnu>-<profile>-<12 hex>, plain and short.
is_bid() { case "$1" in xnu-*[!A-Za-z0-9._-]*) return 1 ;; esac; [ ${#1} -ge 5 ] && [ ${#1} -le 90 ]; }
sha() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
mine() {
    [ ! -L "$1" ] && [ -e "$1" ] || return 1
    case "$(stat -c '%u %A' "$1" 2>/dev/null)" in
        "$OWNER "?????w*|"$OWNER "????????w*) return 1 ;;
        "$OWNER "*) return 0 ;;
    esac
    return 1
}
own() { # <path> <mode>
    { [ -n "$T" ] || chown 0:0 "$1"; } && chmod "$2" "$1"
}
boot_id() { cat "$T/proc/sys/kernel/random/boot_id" 2>/dev/null; }
conf() { sed -n "s/^$2=//p" "$1" 2>/dev/null | tail -n 1; }
# Last <key>= value across the given xnuhost.conf files (comments and blanks ignored).
conf_val_from() { # <key> <file...>
    _cv_key=$1
    shift
    awk -v want="$_cv_key" '
        {
            t = $0
            sub(/\r$/, "", t)
            sub(/^[ \t]+/, "", t)
            if (t == "" || substr(t, 1, 1) == "#") next
            eq = index(t, "=")
            if (eq <= 1) next
            k = substr(t, 1, eq - 1)
            sub(/[ \t]+$/, "", k)
            if (k != want) next
            v = substr(t, eq + 1)
            sub(/^[ \t]+/, "", v)
            sub(/[ \t]+$/, "", v)
            val = v
        }
        END { if (val != "") print val }
    ' "$@" 2>/dev/null
}
# Last engine= value across the given xnuhost.conf files (comments and blanks ignored).
conf_engine_from() { conf_val_from engine "$@"; }
# True when <dir> is a root-owned directory (not a symlink) holding a macOS SystemVersion.plist.
macos_dir_ready() { # <dir>
    [ -d "$1" ] && [ ! -L "$1" ] && mine "$1" || return 1
    [ ! -L "$1/System" ] && [ ! -L "$1/System/Library" ] && [ ! -L "$1/System/Library/CoreServices" ] || return 1
    _svp="$1/System/Library/CoreServices/SystemVersion.plist"
    [ -f "$_svp" ] && [ ! -L "$_svp" ] && mine "$_svp" || return 1
    grep -Fq "<string>macOS</string>" "$_svp" 2>/dev/null
}
macos_root_ready() { macos_dir_ready "$STAGE/ikernel-macos-root"; }
# Active guest OS from staged config/xnuhost.conf: "macos" when ikernel-os=macos or ikernel-root=
# points to a root-owned macOS root; otherwise "ios" (default).
guest_os_read() {
    _cf="$STAGE/config/xnuhost.conf"
    [ -f "$_cf" ] && [ ! -L "$_cf" ] && mine "$_cf" || { echo ios; return 0; }
    _os=$(conf_val_from ikernel-os "$_cf")
    if [ "$_os" = macos ]; then
        echo macos
        return 0
    fi
    _root=$(conf_val_from ikernel-root "$_cf")
    if [ -n "$_root" ]; then
        if macos_dir_ready "$_root"; then
            echo macos
            return 0
        fi
        if [ -n "$T" ]; then
            case "$_root" in
                "$T"/*) ;;
                /*) macos_dir_ready "$T$_root" && { echo macos; return 0; } ;;
            esac
        fi
    fi
    echo ios
}
macos_active_root_ready() {
    macos_root_ready && return 0
    _cf="$STAGE/config/xnuhost.conf"
    [ -f "$_cf" ] && [ ! -L "$_cf" ] && mine "$_cf" || return 1
    _root=$(conf_val_from ikernel-root "$_cf")
    [ -n "$_root" ] || return 1
    macos_dir_ready "$_root" && return 0
    if [ -n "$T" ]; then
        case "$_root" in
            "$T"/*) ;;
            /*) macos_dir_ready "$T$_root" && return 0 ;;
        esac
    fi
    return 1
}
# Effective runtime engine from image defaults and mutable config/xnuhost.conf (last wins; default xnu).
conf_engine_read() {
    set --
    for cf in "$STAGE/image/xnuhost.conf" "$STAGE/image/overlay/userland/xnuhost.conf" "$STAGE/config/xnuhost.conf"; do
        [ -f "$cf" ] && [ ! -L "$cf" ] && mine "$cf" && set -- "$@" "$cf"
    done
    ce=
    [ $# -eq 0 ] || ce=$(conf_engine_from "$@")
    case "$ce" in
        ikernel) echo ikernel ;;
        "")
            # No engine= anywhere: oneios_switch.sh picks iKernel on every phone whose staged runtime has
            # bin/ikernel, except the A56's iOS 16.5 image (OneiOS #529, owner decision 2026-12-25).
            if [ "$(conf "$STAGE/image.conf" build 2>/dev/null)" != "$A56_GPU_BUILD" ] && runtime_bin_present bin/ikernel; then
                echo ikernel
            else
                echo xnu
            fi ;;
        *) echo xnu ;;
    esac
}
image_engine_is_ikernel() {
    set --
    for cf in "$STAGE/image/xnuhost.conf" "$STAGE/image/overlay/userland/xnuhost.conf"; do
        [ -f "$cf" ] && [ ! -L "$cf" ] && mine "$cf" && set -- "$@" "$cf"
    done
    [ $# -gt 0 ] || return 1
    [ "$(conf_engine_from "$@")" = ikernel ]
}
# Fast check (no hashing): a staged runtime executable exists, is plain, root-owned, executable, and listed in runtime.sha256.
runtime_bin_present() { # <relpath>
    [ -d "$STAGE/runtime" ] && mine "$STAGE/runtime" && [ -f "$STAGE/runtime.sha256" ] && mine "$STAGE/runtime.sha256" || return 1
    rb="$STAGE/runtime/$1"
    [ -f "$rb" ] && [ ! -L "$rb" ] && [ -x "$rb" ] && mine "$rb" || return 1
    awk -v p="$1" '$2 == p { f = 1 } END { exit !f }' "$STAGE/runtime.sha256" 2>/dev/null
}
# Only choose Gunyah automatically when both the runtime and the separately
# staged guest are present. Metadata only. The runtime rechecks at switch time.
gunyah_ready() {
    [ -e "$T/dev/gunyah" ] || return 1
    for gh_bin in scripts/oneios_gunyah.sh bin/oneios-gunyah lib/gunyah/crosvm; do
        runtime_bin_present "$gh_bin" && [ -s "$STAGE/runtime/$gh_bin" ] || return 1
    done
    gh_stage="$T/data/local/tmp/oneos-ios"
    for gh_file in "$STAGE/runtime/lib/gunyah/edk2-gunyah.fd" "$gh_stage/droidvm-disk.img" \
        "$gh_stage/os.img" "$gh_stage/systemos.img" "$gh_stage/app.img" "$gh_stage/data.seed"; do
        [ -f "$gh_file" ] && [ -s "$gh_file" ] && [ ! -L "$gh_file" ] || return 1
    done
    # The launcher creates the writable data volume on first boot.
    [ ! -L "$gh_stage/data.img" ] || return 1
    [ ! -e "$gh_stage/data.img" ] || { [ -f "$gh_stage/data.img" ] && [ -s "$gh_stage/data.img" ]; }
}
# Readiness here only controls whether the app offers setup. The prepare verb
# verifies the kit manifests against the staged runtime before invoking Rust.
# The staged session script's own phone probe (--check-device): firmware, reset or refused, or nothing when the phone may
# try. It only reads, and starts no VM. A runtime from before the probe answers another status, which says nothing.
gunyah_blocked() {
    [ -e "$T/dev/gunyah" ] && runtime_bin_present scripts/oneios_gunyah.sh || return 0
    gh_why=$(ONEIOS_RUNTIME="$STAGE/runtime" ONEIOS_GUNYAH_STAGE="$T/data/local/tmp/oneos-ios" \
        ONEIOS_GUNYAH_CONF="$STAGE/config/xnuhost.conf" sh "$STAGE/runtime/scripts/oneios_gunyah.sh" --check-device 2>&1 </dev/null)
    case $? in 3) echo firmware ;; 4) echo reset ;; 5) echo refused ;; esac
}
gunyah_kit_present() {
    [ -e "$T/dev/gunyah" ] && runtime_bin_present bin/oneios-tool || return 1
    for gh_bin in scripts/oneios_gunyah.sh bin/oneios-gunyah lib/gunyah/crosvm; do
        runtime_bin_present "$gh_bin" && [ -s "$STAGE/runtime/$gh_bin" ] || return 1
    done
    for gh_manifest in lib/gunyah/loaders/manifest.json lib/gunyah/kernel-seed/manifest.json; do
        [ -f "$STAGE/runtime/$gh_manifest" ] && [ -s "$STAGE/runtime/$gh_manifest" ] &&
            mine "$STAGE/runtime/$gh_manifest" || return 1
    done
    awk '
        $2 == "lib/gunyah/loaders/manifest.json" { loaders = 1 }
        $2 == "lib/gunyah/kernel-seed/manifest.json" { seed = 1 }
        END { exit !(loaders && seed) }
    ' "$STAGE/runtime.sha256" 2>/dev/null
}
# Verify both native executables before enabling iKernel or starting a session.
ikernel_bins_ok() {
    for ik_bin in bin/ikernel bin/ikernel-gpuhost; do
        runtime_bin_present "$ik_bin" || refuse "this runtime has no $ik_bin: get a runtime built with iKernel"
        ik_want=$(awk -v p="$ik_bin" '$2 == p { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
        is_hex64 "$ik_want" && [ "$(sha "$STAGE/runtime/$ik_bin")" = "$ik_want" ] ||
            refuse "$ik_bin is not the file that was staged: stage the runtime again"
    done
}
find_bb() {
    BB=""
    for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
        [ -x "$T$c" ] && { BB=$T$c; break; }
    done
}
# A session of this boot that has not returned, or an xnuhost still alive in
# the namespace the switch recorded.
session_open() {
    s="$STAGE/control"
    if [ "$(cat "$s/boot" 2>/dev/null)" = "$(boot_id)" ]; then
        case "$(cat "$s/state" 2>/dev/null)" in starting|running|returning) return 0 ;; esac
    fi
    p=$(cat "$s/xnuhost.pid" 2>/dev/null)
    n=$(cat "$s/mntns" 2>/dev/null)
    [ -n "$p" ] && [ -n "$n" ] && [ "$(readlink "$T/proc/$p/ns/mnt" 2>/dev/null)" = "$n" ]
}
stage_ok() {
    [ -d "$STAGE" ] && mine "$STAGE" || refuse "$STAGE is missing or not root's"
}
kind_ok() { case "$1" in runtime|image) ;; *) usage "kind '$1' is not runtime or image" ;; esac; }
manifest_name() { case "$1" in runtime) echo runtime.json ;; image) echo manifest.json ;; esac; }

# Runs a preflight command, streaming each `CHECKING: ...` line as `@@STEP ...`
# to the caller right away while returning the full output on stdout for
# PREFLIGHT REFUSED / PREFLIGHT OK parsing. Zero temp files (safe for read-only status).
run_preflight() {
    "$@" 2>&1 | while IFS= read -r _pl; do
        case "$_pl" in
            "CHECKING: "*) printf '@@STEP %s\n' "${_pl#CHECKING: }" >&3 ;;
        esac
        printf '%s\n' "$_pl"
    done
}

# update-v54 --check identifies the active root, not whether this runtime
# includes the complete OneiOS.app needed by the migration. This fast probe
# only routes the prerequisite. update-v54 still validates hashes and content.
native_companion_present() {
    guest=lib/guest/ikernel/24B156/Applications/OneiOS.app
    for part in OneiOS Info.plist AppIcon60x60-2x.png AppIcon60x60-3x.png; do
        file="$STAGE/runtime/$guest/$part"
        [ -f "$file" ] && [ -s "$file" ] && mine "$file" || return 1
    done
    awk -v p="$guest/" '
        $2 == p "OneiOS" { code=1 }
        $2 == p "Info.plist" { plist=1 }
        $2 == p "AppIcon60x60-2x.png" { x2=1 }
        $2 == p "AppIcon60x60-3x.png" { x3=1 }
        END { exit !(code && plist && x2 && x3) }
    ' "$STAGE/runtime.sha256" 2>/dev/null
}

# Extracts the staged runtime's host-info summary (read-only) from preflight output
# or, for older runtimes whose oneios_switch.sh did not print it, from bin/xnuhost --host-info.
host_info_probe() { # <preflight-out>
    hi=$(printf '%s\n' "$1" | sed -n -e 's/^Host profile: \(host-info: .*\)/\1/p' -e 's/^\(host-info: .*\)/\1/p' | head -n 1 | tr -d '\r' | cut -c1-400)
    if [ -z "$hi" ]; then
        xh="$STAGE/runtime/bin/xnuhost"
        if runtime_bin_present bin/xnuhost && { [ -z "$T" ] || [ "$(head -c 2 "$xh" 2>/dev/null)" = '#!' ]; }; then
            set -- "$xh" --host-info
            for cf in "$STAGE/image/xnuhost.conf" "$STAGE/image/overlay/userland/xnuhost.conf" "$STAGE/config/xnuhost.conf"; do
                [ -f "$cf" ] && [ ! -L "$cf" ] && mine "$cf" && set -- "$@" --config "$cf"
            done
            hi=$("$@" 2>&1 </dev/null | sed -n 's/^\(host-info: .*\)/\1/p' | head -n 1 | tr -d '\r' | cut -c1-400)
        fi
    fi
    [ -z "$hi" ] || say "@@RESULT host-info $hi"
}

do_status() {
    [ $# -eq 0 ] || { [ $# -eq 1 ] && [ "$1" = ikernel-metal ]; } || usage "status [ikernel-metal]"
    if [ "${1:-}" = ikernel-metal ]; then
        export ONEIOS_REQUIRE_METAL=1 ONEIOS_ENGINE=ikernel ONEIOS_SESSION_MODE=takeover
    fi
    if [ ! -d "$STAGE" ]; then
        say "@@RESULT stage none"
        say "@@OK status"
        return
    fi
    say "@@RESULT stage present"
    rc="$STAGE/runtime.conf"
    if [ -f "$rc" ] && mine "$rc" && [ -d "$STAGE/runtime" ]; then
        say "@@RESULT runtime $(conf "$rc" version) $(conf "$rc" session_abi) $(conf "$rc" xnuhost) $(conf "$rc" image_formats) $(conf "$rc" placeholder)"
    else
        say "@@RESULT runtime none"
    fi
    ic="$STAGE/image.conf"
    if [ -f "$ic" ] && mine "$ic" && [ -d "$STAGE/image" ]; then
        b=$(conf "$ic" build)
        say "@@RESULT image $(conf "$ic" format) $(conf "$ic" version) ${b:-unknown} $(conf "$ic" bytes)"
    else
        say "@@RESULT image none"
    fi
    # The kernels: the runtime's own (its runtime.json, recorded at finish),
    # and the image set's kernel.kc (recorded at its activation, with the
    # fallback when one is kept). "none": staged before kernel tracking, or
    # the runtime carries no kernel.
    krb=$(conf "$rc" kernel_build_id 2>/dev/null)
    case "$krb" in ''|none|-*) krb="none"; kxn="none" ;; *) kxn=$(conf "$rc" kernel_xnu) ;; esac
    say "@@RESULT kernel runtime $krb $kxn"
    # Additional kernels bundled in the staged runtime ($STAGE/runtime/kernel/<BUILD>/xnu.macho + build record):
    # reported from disk so kernel updates work even if the app's SharedPreferences cache is missing or stale (#525).
    for d in "$STAGE"/runtime/kernel/*; do
        [ -d "$d" ] && mine "$d" && [ -f "$d/xnu.macho" ] && [ ! -L "$d/xnu.macho" ] \
            && [ -f "$d/xnu.macho.build.json" ] && [ ! -L "$d/xnu.macho.build.json" ] || continue
        rtk_b=${d##*/}
        case "$rtk_b" in ''|*[!0-9A-Z]*) continue ;; esac
        rtk_id=$(sed -n 's/.*"build_id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$d/xnu.macho.build.json" 2>/dev/null | head -n 1)
        case "$rtk_id" in ''|*[!A-Za-z0-9._-]*) continue ;; esac
        say "@@RESULT rtkernel $rtk_b kernel/$rtk_b/xnu.macho $rtk_id"
    done
    kbb=$(conf "$ic" kernel_build_id 2>/dev/null)
    case "$kbb" in ''|-*) kbb="unknown" ;; esac
    if [ -f "$STAGE/image/kernel.kc" ] && mine "$STAGE/image/kernel.kc"; then
        kcs=$(awk '$2 == "kernel.kc" { print $1 }' "$STAGE/image.sha256" 2>/dev/null | head -n 1)
        case "$kcs" in ????????????????????????????????????????????????????????????????) ;; *) kcs="unknown" ;; esac
        prev=0
        [ -f "$STAGE/kernel.prev/kernel.kc" ] && prev=1
        say "@@RESULT kernel image $kbb $kcs $prev"
    else
        say "@@RESULT kernel image none"
    fi
    # The kernel-build inputs ($STAGE/kb): Apple's kernelcache by its recorded
    # SHA-256 (written by kbcache or kbinput, the file itself is 78 MB), and how many
    # of the 13 inputs are staged. Presence is integrity here: every file is
    # root's, and only this script's kbinput and kbcache (size and SHA-256 checked) write.
    if [ -d "$STAGE/kb" ] && mine "$STAGE/kb" && [ -f "$STAGE/kb/kernelcache.macho" ] && [ ! -L "$STAGE/kb/kernelcache.macho" ]; then
        kcs=$(cat "$STAGE/kb/kernelcache.sha256" 2>/dev/null)
        case "$kcs" in ????????????????????????????????????????????????????????????????) ;; *) kcs="none" ;; esac
    else
        kcs="none"
    fi
    kbn=0
    if [ -d "$STAGE/kb" ] && mine "$STAGE/kb" ]; then
        for kf in kernelcache.macho profile.toml reviewed.json pairs.json stubs.json lead.json user.json; do
            [ -f "$STAGE/kb/$kf" ] && [ ! -L "$STAGE/kb/$kf" ] && kbn=$((kbn + 1))
        done
        for kf in match/fixtures/fileset-23F84-symbols.json match/fixtures/fileset-24A446-symbols.json match/fixtures/fileset-26C5035r-symbols.json; do
            [ -f "$STAGE/kb/$kf" ] && [ ! -L "$STAGE/kb/$kf" ] && kbn=$((kbn + 1))
        done
    fi
    say "@@RESULT kb $kcs $kbn"
    # The inputs of another Apple build ($STAGE/kb-<BUILD>, e.g. kb-24B156 for
    # iOS 27.2.1), one line each: the build, the kernelcache's SHA-256 (or
    # none) and how many input files are there (the kernelcache counted).
    for d in "$STAGE"/kb-*; do
        [ -d "$d" ] && mine "$d" || continue
        kbd_ok "${d##*/}" >/dev/null || continue
        if [ -f "$d/kernelcache.macho" ] && [ ! -L "$d/kernelcache.macho" ]; then
            kcs=$(cat "$d/kernelcache.sha256" 2>/dev/null)
            case "$kcs" in ????????????????????????????????????????????????????????????????) ;; *) kcs="none" ;; esac
        else
            kcs="none"
        fi
        kbn=$(find "$d" -type f ! -name kernelcache.sha256 2>/dev/null | wc -l | tr -d ' ')
        is_dec "$kbn" || kbn=0
        say "@@RESULT kbset ${d##*/kb-} $kcs $kbn"
    done
    # The prelink pairing tables bundled in the staged runtime ($STAGE/runtime/lib/kb/<BUILD>/kb.json):
    # one line per build with its pinned decoded kernelcache SHA-256.
    for d in "$STAGE"/runtime/lib/kb/*; do
        [ -d "$d" ] && mine "$d" && [ -f "$d/kb.json" ] && [ ! -L "$d/kb.json" ] || continue
        rtb=${d##*/}
        case "$rtb" in ''|*[!0-9A-Z]*) continue ;; esac
        rts=$(sed -n 's/.*"kernelcache_sha256"[[:space:]]*:[[:space:]]*"\([0-9a-f]*\)".*/\1/p' "$d/kb.json" 2>/dev/null | head -n 1)
        is_hex64 "$rts" || continue
        say "@@RESULT rtkb $rtb $rts"
    done
    # Runtime engine selection and iKernel availability in the staged runtime (read-only).
    ik_has=0
    ik_gpu=0
    runtime_bin_present bin/ikernel && ik_has=1
    runtime_bin_present bin/ikernel-gpuhost && ik_gpu=1
    ik_engine=$(conf_engine_read)
    [ "${1:-}" != ikernel-metal ] || ik_engine=ikernel
    say "@@RESULT engine $ik_engine $ik_has $ik_gpu"
    if macos_root_ready; then say "@@RESULT macos-root ready"; else say "@@RESULT macos-root missing"; fi
    ik_guest=$(guest_os_read)
    say "@@RESULT guest-os $ik_guest"
    if gunyah_ready; then say "@@RESULT gunyah 1"; else say "@@RESULT gunyah 0"; fi
    if [ -e "$T/dev/gunyah" ]; then say "@@RESULT gunyah-device 1"; else say "@@RESULT gunyah-device 0"; fi
    gh_block=$(gunyah_blocked)
    [ -z "$gh_block" ] || say "@@RESULT gunyah-blocked $gh_block"
    if gunyah_kit_present; then say "@@RESULT gunyah-prepare 1"; else say "@@RESULT gunyah-prepare 0"; fi
    if gunyah_leftovers; then say "@@RESULT gunyah-files 1"; fi
    st=$(cat "$STAGE/control/state" 2>/dev/null)
    if session_open; then say "@@RESULT session open ${st:-running}"; else say "@@RESULT session none ${st:-never}"; fi
    if ! session_open && mine "$STAGE/ikernel-root" && [ -f "$STAGE/ikernel-root/.system-volume" ] &&
        mine "$STAGE/runtime/bin" && (tool_check) >/dev/null 2>&1; then
        # Report the installed native iKernel build on every engine so the app can show version mismatches
        # and offer deleting replaced iOS copies even while Hosted XNU or Gunyah is selected.
        if native=$("$TOOL_BIN" phone ikernel update-v54 --local "$STAGE" --check </dev/null 2>/dev/null); then
            case "$native" in
                "iKernel: installed 24B156")
                    say "@@RESULT native 24B156"
                    native_companion_present || say "@@RESULT native-companion missing" ;;
                "iKernel: installed 24C69")
                    say "@@RESULT native 24C69"
                    # Any replaced copy or leftover upgrade transfers kept beside the active 27.3 root.
                    [ -z "$(old_ios_paths)" ] || say "@@RESULT native-old 1" ;;
            esac
        elif [ "$ik_engine:$ik_has:$ik_gpu" = ikernel:1:1 ] &&
            ! "$TOOL_BIN" phone ikernel update-v54 --help </dev/null >/dev/null 2>&1; then
            say "@@RESULT native runtime"
        fi
    elif ! session_open && [ ! -e "$STAGE/ikernel-root" ]; then
        [ -z "$(old_ios_paths)" ] || say "@@RESULT native-old 1"
        if [ "$ik_engine:$ik_has:$ik_gpu" = ikernel:1:1 ] &&
            mine "$STAGE/image" && mine "$STAGE/image.conf" && [ "$(conf "$STAGE/image.conf" build)" = 24B156 ] &&
            mine "$STAGE/runtime/bin" && (tool_check) >/dev/null 2>&1; then
            # A 24B156 image with no native root yet: update-ikernel prepares 24B156 first, then updates to 27.3.
            if "$TOOL_BIN" phone ikernel update-v54 --help </dev/null >/dev/null 2>&1; then
                say "@@RESULT native unprepared"
                native_companion_present || say "@@RESULT native-companion missing"
            else
                say "@@RESULT native runtime"
            fi
        fi
    fi
    o=$(head -n 1 "$STAGE/return.outcome" 2>/dev/null | cut -c1-200)
    case "$o" in inplace\ *|failsafe\ *|reboot\ *) say "@@RESULT outcome $o" ;; *) say "@@RESULT outcome none" ;; esac
    # Would a switch start now? The session script's own preflight, read only, by the files' ids (ONEIOS_CHECK_QUICK:
    # nothing hashed, an answer in a moment); the switch verb's preflight hashes every file as before.
    if [ "$ik_engine" = ikernel ] && { [ "$ik_has" = 0 ] || [ "$ik_gpu" = 0 ]; }; then
        host_info_probe ""
        say "@@RESULT ready 0 iKernel needs a runtime with bin/ikernel and bin/ikernel-gpuhost"
    elif [ "$ik_engine" = ikernel ] && [ "$ik_guest" = macos ] && ! macos_active_root_ready; then
        host_info_probe ""
        say "@@RESULT ready 0 macOS root is not prepared yet: prepare macOS root or select iOS"
    elif [ -f "$STAGE/oneios_switch.sh" ] && mine "$STAGE/oneios_switch.sh"; then
        if [ "$ik_engine" = ikernel ] && [ "$ik_guest" = macos ]; then
            export ONEIOS_ENGINE=ikernel ONEIOS_SESSION_MODE=takeover ONEIOS_GUEST_OS=macos
        fi
        if [ -n "$T" ]; then
            exec 3>&1
            out=$(run_preflight env ONEIOS_CHECK_QUICK=1 ONEIOS_TEST_ROOT="$T" sh "$STAGE/oneios_switch.sh" --check)
            exec 3>&-
        else
            find_bb
            if [ -n "$BB" ]; then
                exec 3>&1
                out=$(run_preflight env ONEIOS_CHECK_QUICK=1 ONEIOS_APP=1 ONEIOS_ACK_EXPERIMENTAL=1 "$BB" nsenter -t 1 -m -- /system/bin/sh "$STAGE/oneios_switch.sh" --check </dev/null)
                exec 3>&-
            else
                out="PREFLIGHT REFUSED: no busybox at the root manager's paths"
            fi
        fi
        host_info_probe "$out"
        why=$(printf '%s\n' "$out" | sed -n 's/^PREFLIGHT REFUSED: //p' | head -n 1 | cut -c1-400)
        if [ -n "$why" ]; then say "@@RESULT ready 0 $why"
        elif [ "${1:-}" = ikernel-metal ] && ! confirms_auto_metal; then
            say "@@RESULT ready 0 Automatic profiles require hardware Metal. Update the OneiOS runtime and check that host-device is auto."
        elif printf '%s\n' "$out" | grep -q -e '^PREFLIGHT OK$' -e '^TEST ROOT: stage checks passed'; then say "@@RESULT ready 1"
        else say "@@RESULT ready 0 the preflight gave no answer: $(printf '%s\n' "$out" | tail -n 1 | cut -c1-200)"
        fi
    else
        host_info_probe ""
        say "@@RESULT ready 0 OneiOS is not set up on this phone yet"
    fi
    say "@@OK status"
}

do_begin() {
    [ $# -eq 1 ] || usage "begin <runtime|image>"
    kind_ok "$1"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    n="$STAGE/$1.new"
    [ ! -L "$n" ] || refuse "$n is a link"
    rm -rf "$n" "$STAGE/$1.new.sha256" "$STAGE/$1.new.ids" || die "could not clear $n"
    mkdir "$n" && own "$n" 0700 || die "could not make $n"
    true > "$STAGE/$1.new.sha256" && true > "$STAGE/$1.new.ids" && own "$STAGE/$1.new.sha256" 0600 && own "$STAGE/$1.new.ids" 0600 ||
        die "could not start the list"
    say "@@OK begin $1"
}

# Reads exactly <bytes> bytes of stdin into <file>.part, checks size and
# SHA-256, and only then gives it its name.
#
# The copy is dd in 1 MiB blocks where dd can count in bytes: toybox's head -c
# copies 4 KiB at a time, two system calls for every 4 KiB of a 10 GiB file.
# toybox's dd counts the bytes it read (iflag=count_bytes); GNU's and
# busybox's also need fullblock, or a short read from the pipe counts as a
# whole block, and toybox's refuses that word. Which one this dd is is found
# by copying two bytes of three; a dd that does neither leaves head -c, as
# before. The size is checked after the copy in any case. The SHA-256 is of
# the file as it is on the disk, read again after the last byte.
copy_bytes() { # <bytes>: stdin to stdout, exactly that many
    if [ "$(printf abc | dd bs=1M iflag=count_bytes,fullblock count=2 2>/dev/null)" = ab ]; then
        dd bs=1M iflag=count_bytes,fullblock count="$1" 2>/dev/null
    elif [ "$(printf abc | dd bs=1M iflag=count_bytes count=2 2>/dev/null)" = ab ]; then
        dd bs=1M iflag=count_bytes count="$1" 2>/dev/null
    else
        head -c "$1"
    fi
}
take() { # <file> <bytes> <sha256> <mode>
    f=$1
    rm -f "$f.part"
    copy_bytes "$2" > "$f.part" || { rm -f "$f.part"; die "could not write ${f##*/}"; }
    got=$(stat -c %s "$f.part" 2>/dev/null)
    [ "$got" = "$2" ] || { rm -f "$f.part"; refuse "${f##*/}: $got of $2 bytes arrived"; }
    [ "$(sha "$f.part")" = "$3" ] || { rm -f "$f.part"; refuse "${f##*/} did not arrive intact (SHA-256 differs)"; }
    own "$f.part" "$4" && mv -f "$f.part" "$f" || { rm -f "$f.part"; die "could not place ${f##*/}"; }
}

do_receive() {
    [ $# -eq 5 ] || usage "receive <runtime|image> <path> <bytes> <sha256> <mode>"
    kind=$1 path=$2 bytes=$3 sum=$4 mode=$5
    kind_ok "$kind"
    is_path "$path" || usage "receive: path '$path'"
    is_dec "$bytes" || usage "receive: size '$bytes'"
    is_hex64 "$sum" || usage "receive: SHA-256"
    case "$mode" in 0644|0755) ;; *) usage "receive: mode '$mode'" ;; esac
    # Not the shell's own comparison: Android's sh (mksh) counts in 32 bits,
    # and a limit of 16 GiB read as 0 there, so every file was "too large".
    awk -v b="$bytes" -v m="$RECEIVE_MAX" 'BEGIN { exit !(b + 0 <= m + 0) }' || refuse "$path is too large"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    n="$STAGE/$kind.new"
    [ -d "$n" ] && mine "$n" || refuse "no $kind is being staged: begin first"
    awk -v p="$path" '$2 == p { f = 1 } END { exit !f }' "$STAGE/$kind.new.sha256" && refuse "$path was already received"
    # Room for the file and a little more.
    if [ -z "$T" ]; then
        set -- $(stat -f -c '%a %S' "$STAGE" 2>/dev/null)
        [ $# -eq 2 ] && [ "$(awk -v a="$1" -v s="$2" -v b="$bytes" 'BEGIN { print (a * s >= b + 268435456) ? 1 : 0 }')" = 1 ] ||
            refuse "not enough free space on /data for $path"
    fi
    # Its folders, each root's own, never through a link.
    d=$n
    rest=$path
    while [ "$rest" != "${rest#*/}" ]; do
        d="$d/${rest%%/*}"
        rest=${rest#*/}
        [ ! -L "$d" ] || refuse "$d is a link"
        [ -d "$d" ] || { mkdir "$d" && own "$d" 0700; } || die "could not make $d"
    done
    take "$n/$path" "$bytes" "$sum" "$mode"
    echo "$sum  $path" >> "$STAGE/$kind.new.sha256" &&
        echo "$(stat -c '%d:%i:%s:%Y' "$n/$path") $path" >> "$STAGE/$kind.new.ids" || die "could not record $path"
    say "@@OK receive $kind $path"
}

do_script() {
    [ $# -eq 3 ] || usage "script <name> <bytes> <sha256>"
    case "$1" in
        oneios_switch.sh|oneios_return.sh) to="$STAGE/$1"; mode=0700 ;;
        # OneOS's boot screen, which the switch shows until iOS draws (docs/oneios.md, "Boot screen"): in bin/,
        # which the session's namespace has read-only, like the two scripts.
        # (0644, the modes the Android guests' stage gives them: app_process loads the dex as it does there.)
        boot_status.sh|OneOSBootStatus.dex|oneos_boot_icon.png) to="$STAGE/bin/$1"; mode=0644 ;;
        *) usage "script: '$1'" ;;
    esac
    is_dec "$2" && [ "$2" -ge 1 ] && [ "$2" -le $SCRIPT_MAX ] || usage "script: size '$2'"
    is_hex64 "$3" || usage "script: SHA-256"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    [ -d "${to%/*}" ] && mine "${to%/*}" || refuse "${to%/*} is missing or not root's"
    [ ! -L "$to" ] || refuse "$to is a link"
    take "$to" "$2" "$3" "$mode"
    say "@@OK script $1"
}

# Installs oneios_switch.sh and oneios_return.sh from the staged runtime's
# scripts/ into $STAGE/ (mode 0700, owned by root), only when listed in
# runtime.sha256 and verified against their recorded SHA-256. Refuses a
# missing, symlinked or tampered runtime script.
sync_runtime_scripts() {
    [ -d "$STAGE/runtime" ] && mine "$STAGE/runtime" && [ -f "$STAGE/runtime.sha256" ] && mine "$STAGE/runtime.sha256" || return 0
    [ ! -L "$STAGE/runtime/scripts" ] || refuse "runtime/scripts is a link"
    s_changed=0
    for s_f in oneios_switch.sh oneios_return.sh; do
        s_want=$(awk -v p="scripts/$s_f" '$2 == p { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
        [ -n "$s_want" ] || continue
        is_hex64 "$s_want" || refuse "runtime.sha256 has an invalid hash for scripts/$s_f"
        s_src="$STAGE/runtime/scripts/$s_f"
        [ -f "$s_src" ] && [ ! -L "$s_src" ] && mine "$s_src" || refuse "runtime/scripts/$s_f is missing or not root's: stage the runtime again"
        [ "$(sha "$s_src")" = "$s_want" ] || refuse "runtime/scripts/$s_f does not match its SHA-256: stage the runtime again"
        s_dst="$STAGE/$s_f"
        [ ! -L "$s_dst" ] || refuse "$s_dst is a link"
        if [ -f "$s_dst" ] && mine "$s_dst" && [ -x "$s_dst" ] && [ "$(sha "$s_dst")" = "$s_want" ]; then
            continue
        fi
        rm -f "$s_dst.part"
        cp "$s_src" "$s_dst.part" && own "$s_dst.part" 0700 && mv -f "$s_dst.part" "$s_dst" || {
            rm -f "$s_dst.part"
            die "could not install $s_f from the runtime"
        }
        s_changed=1
    done
    [ "$s_changed" = 0 ] || [ -n "$T" ] || sync
}

do_finish() {
    [ $# -ge 1 ] || usage "finish <runtime|image|kernel> ..."
    kind=$1
    if [ "$kind" = kernel ]; then
        shift
        do_finish_kernel "$@"
        return
    fi
    kind_ok "$kind"
    if [ "$kind" = runtime ]; then
        [ $# -eq 10 ] || usage "finish runtime <files> <version> <sessionAbi> <xnuhost> <imageFormats> <placeholder> <kernelBuildId|-> <kernelSha256|-> <kernelXnu|->"
        files=$2 version=$3 abi=$4 xnuhost=$5 formats=$6 placeholder=$7 krb=$8 ksha=$9 kxnu=${10}
        case "$placeholder" in 0|1) ;; *) usage "finish: placeholder '$placeholder'" ;; esac
        is_dec "$abi" || usage "finish: session ABI '$abi'"
        is_path "$xnuhost" || usage "finish: xnuhost '$xnuhost'"
        case "$formats" in ''|*[!0-9,]*|,*|*,|*,,*) usage "finish: image formats '$formats'" ;; esac
        case "$krb" in none) ;; xnu-*) is_bid "$krb" || usage "finish: kernel build id" ;; *) usage "finish: kernel build id" ;; esac
        case "$ksha" in none) ;; *) is_hex64 "$ksha" || usage "finish: kernel SHA-256" ;; esac
        case "$kxnu" in none) ;; *) is_word "$kxnu" || usage "finish: kernel xnu" ;; esac
        { [ "$krb" = none ] && [ "$ksha" = none ] && [ "$kxnu" = none ]; } ||
            { [ "$krb" != none ] && [ "$ksha" != none ] && [ "$kxnu" != none ]; } ||
            usage "finish: the kernel facts come together or not at all"
    else
        [ $# -eq 5 ] || usage "finish image <files> <format> <version> <build>"
        files=$2 format=$3 version=$4 build=$5
        is_dec "$format" || usage "finish: format '$format'"
        is_word "$build" || usage "finish: build '$build'"
    fi
    is_dec "$files" && [ "$files" -ge 2 ] || usage "finish: file count '$files'"
    is_word "$version" || usage "finish: version '$version'"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    n="$STAGE/$kind.new"
    sums="$STAGE/$kind.new.sha256"
    [ -d "$n" ] && mine "$n" && [ -f "$sums" ] && mine "$sums" || refuse "no $kind is being staged: begin first"
    got=$(awk 'END { print NR }' "$sums")
    [ "$got" = "$files" ] || refuse "$got of $files files were received"
    man=$(manifest_name "$kind")
    awk -v p="$man" '$2 == p { f = 1 } END { exit !f }' "$sums" || refuse "$man was not received"
    onDisk=$(cd "$n" && find . ! -type d | awk 'END { print NR }')
    [ "$onDisk" = "$files" ] || refuse "$kind.new holds $onDisk files, $files were received"
    if [ "$kind" = runtime ]; then
        awk -v p="$xnuhost" '$2 == p { f = 1 } END { exit !f }' "$sums" || refuse "the runtime has no $xnuhost"
        [ -x "$n/$xnuhost" ] || refuse "$xnuhost is not executable (mode 0755 in runtime.json)"
    fi
    c="$STAGE/$kind.conf.new"
    {
        echo "version=$version"
        if [ "$kind" = runtime ]; then
            echo "format=1"
            echo "session_abi=$abi"
            echo "xnuhost=$xnuhost"
            echo "image_formats=$formats"
            echo "placeholder=$placeholder"
            echo "kernel_build_id=$krb"
            echo "kernel_sha256=$ksha"
            echo "kernel_xnu=$kxnu"
        else
            echo "format=$format"
            echo "build=$build"
            echo "bytes=$(cd "$n" && find . -type f -exec stat -c %s {} + | awk '{ s += $1 } END { printf "%.0f", s }')"
        fi
        echo "staged=$(date +%s)"
    } > "$c" && own "$c" 0600 || die "could not write $kind.conf"
    # What was received is on the disk before it counts as staged: a switch may
    # end in a restart. Once, here, not after every file.
    [ -n "$T" ] || sync
    # The old one aside, the new one in, then the old one gone. The guest's
    # data ($STAGE/data) is not touched: a new runtime or image keeps it.
    old="$STAGE/$kind.old-$$"
    rm -f "$STAGE/$kind.conf"
    if [ -e "$STAGE/$kind" ] || [ -L "$STAGE/$kind" ]; then
        mv "$STAGE/$kind" "$old" || die "could not move the old $kind aside"
    fi
    mv "$n" "$STAGE/$kind" && mv -f "$sums" "$STAGE/$kind.sha256" && mv -f "$STAGE/$kind.new.ids" "$STAGE/$kind.ids" &&
        mv -f "$c" "$STAGE/$kind.conf" || die "could not put the new $kind in place"
    rm -rf "$old"
    if [ "$kind" = runtime ]; then
        sync_runtime_scripts
    fi
    say "@@OK finish $kind $version"
}

# --- Kernel updates ---------------------------------------------------------
# A new kernel without rebuilding the image set: the phone's oneios-tool pairs
# the staged runtime's xnu.macho with Apple's kernelcache (fetched from Apple by
# the phone itself, kbcache) and the reviewed records the app carries, and its
# `prelink build` writes kernel.kc with its hashes and records only after the
# audit and the stub check passed. These verbs stage those inputs and activate
# that output, atomically: checks first, the old set aside, the new files in,
# the lists, the manifest and the configs rewritten, a receipt where the
# session logs live. The old set stays in $STAGE/kernel.prev as the fallback
# (restore kernel). Any intermediate state fails the switch's preflight
# (check_list: every file hashed or matched against the lists), so a
# half-updated set never boots: it refuses instead.
KB_MAX=536870912
# The inputs' folder: kb/ (24A446, and the Galaxy A56's 20F66, whose kernel.kc
# has the 24A446 kexts) unless [kb-<BUILD>] names another Apple build's
# (kb-24B156 for iOS 27.2.1). Fails when the word is not one.
kbd_ok() { # [kb-<BUILD>]
    case "$1" in
        '') echo "$STAGE/kb" ;;
        kb-*)
            b=${1#kb-}
            case "$b" in ''|*[!0-9A-Z]*) return 1 ;; esac
            [ ${#b} -ge 3 ] && [ ${#b} -le 20 ] || return 1
            echo "$STAGE/$1" ;;
        *) return 1 ;;
    esac
}
kb_name() { # <name> [kb-<BUILD>]: the input's path, or nothing when it is not a kernel-build input
    d=$(kbd_ok "$2") || return 0
    case "$1" in
        kernelcache.macho) echo "$d/$1" ;;
    esac
    return 0
}

do_kbinput() {
    [ $# -eq 3 ] || [ $# -eq 4 ] || usage "kbinput <name> <bytes> <sha256> [kb-<BUILD>]"
    [ $# -eq 3 ] || [ -n "$4" ] || usage "kbinput: the folder is kb-<BUILD>"
    kbd=$(kbd_ok "${4:-}") || usage "kbinput: '$4' is not kb-<BUILD>"
    to=$(kb_name "$1" "${4:-}")
    [ -n "$to" ] || usage "kbinput: '$1' is not a kernel-build input"
    is_dec "$2" && [ "$2" -ge 1 ] || usage "kbinput: size '$2'"
    awk -v b="$2" -v m="$KB_MAX" 'BEGIN { exit !(b + 0 <= m + 0) }' || refuse "$1 is too large"
    is_hex64 "$3" || usage "kbinput: SHA-256"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    [ ! -L "$kbd" ] || refuse "$kbd is a link"
    d="${to%/*}"
    [ ! -L "$d" ] || refuse "$d is a link"
    { [ -d "$d" ] || mkdir -p "$d"; } && own "$d" 0700 || die "could not make $d"
    [ ! -L "$to" ] || refuse "$to is a link"
    take "$to" "$2" "$3" 0600
    if [ "$1" = kernelcache.macho ]; then
        echo "$3" > "$kbd/kernelcache.sha256" && own "$kbd/kernelcache.sha256" 0600 || die "could not record the kernelcache"
    fi
    say "@@OK kbinput $1"
}

# Apple's kernelcache as the kernel update fetched it (the tool's fetch of the
# profile's kernelcache member from Apple, then its im4p): into kb/ (or the
# kb-<BUILD>/ named) only when it is the pinned one; root hashes the file
# itself, whatever the tool said.
do_kbcache() {
    [ $# -eq 2 ] || [ $# -eq 3 ] || usage "kbcache <bytes> <sha256> [kb-<BUILD>]"
    [ $# -eq 2 ] || [ -n "$3" ] || usage "kbcache: the folder is kb-<BUILD>"
    d=$(kbd_ok "${3:-}") || usage "kbcache: '$3' is not kb-<BUILD>"
    is_dec "$1" && [ "$1" -ge 1 ] || usage "kbcache: size '$1'"
    awk -v b="$1" -v m="$KB_MAX" 'BEGIN { exit !(b + 0 <= m + 0) }' || refuse "kernelcache.macho is too large"
    is_hex64 "$2" || usage "kbcache: SHA-256"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    w="$STAGE/make-kernel"
    from="$w/kernelcache.macho"
    [ -d "$w" ] && mine "$w" && [ -f "$from" ] && mine "$from" ||
        refuse "no kernelcache was fetched in $w: run the kernel update"
    got=$(stat -c %s "$from" 2>/dev/null)
    if [ "$got" != "$1" ]; then
        rm -f "$from"
        refuse "the fetched kernelcache has ${got:-no} bytes, not $1: it is not the one the profile pins, nothing was kept"
    fi
    if [ "$(sha "$from")" != "$2" ]; then
        rm -f "$from"
        refuse "the fetched kernelcache is not the one the profile pins (its SHA-256 differs): nothing was kept"
    fi
    [ ! -L "$d" ] || refuse "$d is a link"
    { [ -d "$d" ] || mkdir -p "$d"; } && own "$d" 0700 || die "could not make $d"
    [ ! -L "$d/kernelcache.macho" ] || refuse "$d/kernelcache.macho is a link"
    own "$from" 0600 && mv -f "$from" "$d/kernelcache.macho" || die "could not keep the kernelcache"
    echo "$2" > "$d/kernelcache.sha256" && own "$d/kernelcache.sha256" 0600 || die "could not record the kernelcache"
    # The IM4P and the fetch's record: the decoded file is all a later build needs.
    rm -rf "$w/inputs" || die "could not remove $w/inputs"
    say "@@OK kbcache $1"
}

# The kernel update's work folder, after a cancel or a download that cannot be
# resumed. The cached kernelcaches in kb/ and kb-*/ are not part of it.
do_kbclean() {
    [ $# -eq 0 ] || usage "kbclean"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    w="$STAGE/make-kernel"
    [ -e "$w" ] || [ -L "$w" ] || { say "@@OK kbclean nothing"; return; }
    # (a link is removed itself, never followed)
    rm -rf "$w" || die "could not remove $w"
    say "@@OK kbclean"
}

# kernel.kc's manifest entry (its size and SHA-256) rewritten from stdin to
# stdout; only those two lines change. Exit 1 when the entry is not as
# expected, so nothing is activated from a manifest of another shape.
manifest_rekernel() { # <size> <sha256>
    awk -v s="$1" -v h="$2" '
        /"path": *"kernel\.kc",/ { kc = 1 }
        kc == 1 && /"size": *[0-9]+,/ { sub(/"size": *[0-9]+,/, "\"size\": " s ","); kc = 2 }
        kc == 2 && /"sha256": *"[0-9a-f]+",/ { sub(/"sha256": *"[0-9a-f]+",/, "\"sha256\": \"" h "\","); kc = 3 }
        { print }
        END { exit(kc == 3 ? 0 : 1) }
    '
}

# One "<sha>  <path>" line of a sha256sum list rewritten from stdin to stdout,
# keeping the two spaces serve's sums parses (no field splitting: the path is
# compared whole, so dots and slashes are literal). Exit 1 when the path is
# not in there exactly once.
list_resha() { # <path> <sha256>
    awk -v p="$1" -v h="$2" '
        {
            head = substr($0, 1, 64); mid = substr($0, 65, 2); tail = substr($0, 67)
            if (head ~ /^[0-9a-f]{64}$/ && mid == "  " && tail == p) { print h "  " p; n++ }
            else print
        }
        END { exit(n == 1 ? 0 : 1) }
    '
}

file_id() { stat -c '%d:%i:%s:%Y' "$1" 2>/dev/null; }

# What the activation switches, backed up first: the two kernel files, the
# manifest, the two lists and the image's config.

kc_check_prebuilt() { # <dir>: the collection there is complete and named by <kc-sha256>
    out=$1
    [ -d "$out" ] && mine "$out" || return 1
    for f in kernel.kc kernel.kc.hashes kernel.kc.build.json kernel.kc.prelink.json kernel.kc.binds.json; do
        [ -f "$out/$f" ] && [ ! -L "$out/$f" ] && mine "$out/$f" || return 1
    done
    return 0
}

# The inputs a kernel is checked against: the runtime's kernel/xnu.macho and
# kb/ (24A446), unless finish kernel names another build's kb-<BUILD>/ and
# the runtime's xnu path for it. restore kernel's receipt uses the defaults.
KB_XNU=kernel/xnu.macho
KB_DIR=
kc_check_inputs() { # <dir>: the collection is from this runtime's xnu and the staged kernelcache
    out=$1
    xnu=$(awk -v p="$KB_XNU" '$2 == p { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$xnu" ] || { echo "the staged runtime has no $KB_XNU: stage a runtime with a kernel first"; return 1; }
    grep -Fq "\"sha256\": \"$xnu\"" "$out/kernel.kc.build.json" ||
        { echo "the built kernel.kc is not from this runtime's ${KB_XNU#kernel/}: run the kernel build again"; return 1; }
    kd=$(kbd_ok "$KB_DIR") || { echo "'$KB_DIR' is not kb-<BUILD>"; return 1; }
    [ -f "$kd/kernelcache.macho" ] && [ ! -L "$kd/kernelcache.macho" ] ||
        { echo "the Apple kernelcache is not staged: run the kernel update first"; return 1; }
    grep -Fq "\"sha256\": \"$(sha "$kd/kernelcache.macho")\"" "$out/kernel.kc.build.json" ||
        { echo "the built kernel.kc is not from the staged kernelcache: run the kernel build again"; return 1; }
    return 0
}

kc_backup() { # <dest>: the live set aside (the manifest, lists and config with the kernel files)
    dest=$1
    rm -rf "$dest" || return 1
    mkdir "$dest" && own "$dest" 0700 || return 1
    for f in kernel.kc kernel.kc.hashes manifest.json; do
        cp -p "$STAGE/image/$f" "$dest/$f" && own "$dest/$f" 0600 || return 1
    done
    for f in image.sha256 image.ids image.conf; do
        cp -p "$STAGE/$f" "$dest/$f" && own "$dest/$f" 0600 || return 1
    done
    # The A56's GPU addon and owner-trust.json (a56_gpu_place may replace both): kept, or recorded as absent, so
    # a restore leaves the set its lists name (gpu.kept: "kept <path>" or "none <path>").
    printf '' > "$dest/gpu.kept" && own "$dest/gpu.kept" 0600 || return 1
    for g_p in "$GPU_TRUST" "$GPU_ADDON"; do
        if [ -f "$STAGE/image/$g_p" ] && [ ! -L "$STAGE/image/$g_p" ]; then
            cp -p "$STAGE/image/$g_p" "$dest/${g_p##*/}" && own "$dest/${g_p##*/}" 0600 || return 1
            echo "kept $g_p" >> "$dest/gpu.kept" || return 1
        else
            echo "none $g_p" >> "$dest/gpu.kept" || return 1
        fi
    done
    return 0
}

kc_receipt() { # <kind: update|restore> <from-sha> <from-bid> <to-sha> <to-bid>: where the session logs live
    epoch=$(date +%s)
    name="update-$epoch"
    n=1
    while [ -e "$STAGE/logs/$name.log" ]; do
        n=$((n + 1))
        name="update-$epoch-$n"
    done
    {
        echo "oneios kernel $1 $epoch"
        echo "date: $(date '+%F %T')"
        echo "from: kernel.kc $2 (build $3)"
        echo "to: kernel.kc $4 (build $5)"
        echo "xnu: $(awk -v p="$KB_XNU" '$2 == p { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1) (the staged runtime's $KB_XNU)"
        echo "kernelcache: $(sha "$(kbd_ok "$KB_DIR")/kernelcache.macho" 2>/dev/null) (the staged Apple kernelcache${KB_DIR:+, $KB_DIR})"
        echo "audit: passed (kernel.kc.binds.json present, $(sha "$STAGE/kernel-build/$5/kernel.kc.binds.json" 2>/dev/null))"
        echo "records: $STAGE/kernel-build/$5/ (kernel.kc.build.json, kernel.kc.prelink.json, kernel.kc.binds.json)"
    } > "$STAGE/logs/$name.log" && own "$STAGE/logs/$name.log" 0600 || return 1
    echo "$name"
    return 0
}

kc_activate() { # <dir> <kc-sha256> <build-id>: <dir>'s kernel.kc + hashes become the image's (the backup is already aside)
    src=$1 kc=$2 bid=$3
    [ -d "$STAGE/image" ] && mine "$STAGE/image" || { echo "no iOS image set is staged"; return 1; }
    newbytes=$(stat -c %s "$src/kernel.kc" 2>/dev/null)
    is_dec "$newbytes" || { echo "could not read the built kernel.kc"; return 1; }
    # All rewrites land in a scratch folder first, checked before anything
    # moves: nothing half-written ever sits in the image or beside its lists
    # (a stray file there fails the switch's preflight). Every intermediate
    # state after the moves then fails that preflight instead of booting
    # half-updated.
    tmp="$src/tmp"
    rm -rf "$tmp" && mkdir "$tmp" && own "$tmp" 0700 || { echo "could not make $tmp"; return 1; }
    manifest_rekernel "$newbytes" "$kc" < "$STAGE/image/manifest.json" > "$tmp/manifest.json" ||
        { echo "manifest.json has no kernel.kc entry as expected: stage the image set again"; return 1; }
    grep -Fq "\"sha256\": \"$kc\"" "$tmp/manifest.json" ||
        { echo "the rewritten manifest.json does not name $kc"; return 1; }
    mfsha=$(sha "$tmp/manifest.json")
    list_resha kernel.kc "$kc" < "$STAGE/image.sha256" > "$tmp/image.sha256" ||
        { echo "image.sha256 names kernel.kc no or twice: stage the image set again"; return 1; }
    hsha=$(sha "$src/kernel.kc.hashes")
    list_resha kernel.kc.hashes "$hsha" < "$tmp/image.sha256" > "$tmp/image.sha256.2" &&
        mv -f "$tmp/image.sha256.2" "$tmp/image.sha256" ||
        { echo "image.sha256 names kernel.kc.hashes no or twice: stage the image set again"; return 1; }
    list_resha manifest.json "$mfsha" < "$tmp/image.sha256" > "$tmp/image.sha256.2" &&
        mv -f "$tmp/image.sha256.2" "$tmp/image.sha256" ||
        { echo "image.sha256 names manifest.json no or twice: stage the image set again"; return 1; }
    mv -f "$src/kernel.kc" "$STAGE/image/kernel.kc" && mv -f "$src/kernel.kc.hashes" "$STAGE/image/kernel.kc.hashes" ||
        { echo "could not put the new kernel.kc in place"; return 1; }
    own "$STAGE/image/kernel.kc" 0644 && own "$STAGE/image/kernel.kc.hashes" 0644 || return 1
    mv -f "$tmp/manifest.json" "$STAGE/image/manifest.json" &&
        mv -f "$tmp/image.sha256" "$STAGE/image.sha256" || { echo "could not put the new lists in place"; return 1; }
    kid=$(file_id "$STAGE/image/kernel.kc")
    hid=$(file_id "$STAGE/image/kernel.kc.hashes")
    mid=$(file_id "$STAGE/image/manifest.json")
    case "$kid$hid$mid" in ''|*'
'*) { echo "could not read the new files back"; return 1; } ;; esac
    awk -v kid="$kid" -v hid="$hid" -v mid="$mid" '
        $2 == "kernel.kc" { print kid " kernel.kc"; n++; next }
        $2 == "kernel.kc.hashes" { print hid " kernel.kc.hashes"; n++; next }
        $2 == "manifest.json" { print mid " manifest.json"; n++; next }
        { print }
        END { exit(n == 3 ? 0 : 1) }
    ' "$STAGE/image.ids" > "$tmp/image.ids" || { echo "could not rewrite image.ids"; return 1; }
    mv -f "$tmp/image.ids" "$STAGE/image.ids" || return 1
    [ -n "$T" ] || sync
    return 0
}

# --- The Galaxy A56's GPU addon (docs/oneios.md, "Kernel updates") ---------
# An iOS 16.5 (20F66) set gets the staged runtime's A56 gpuaddon (the Metal and
# OpenGL ES plug-ins) as image/kernel.kc.gpuaddon, with its CDHashes in
# overlay/userland/owner-trust.json, in the same finish kernel, after the
# kernel is activated: the runtime's oneios-tool (`image a56-gpu-place`, the
# file root hashed when the runtime was staged) writes the three files into a
# scratch folder, root checks them and moves them in, and rewrites
# image.sha256 and image.ids. Any other build (iOS 27, 24A446) never runs the
# tool. A runtime without the command, or with nothing for this set, leaves the
# set as it is ("none"); a tool that fails or writes something else leaves it
# too ("skipped"): the kernel stays activated and the session is the 2D one.
A56_GPU_BUILD=20F66
GPU_TRUST=overlay/userland/owner-trust.json
GPU_ADDON=kernel.kc.gpuaddon
# xnuhost's limit for the sidecar (docs/booter.md).
GPU_ADDON_MAX=67108864

# A sha256sum list (<list>) with the changes of <changes> made, to stdout: a
# "<sha256> <path>" line replaces <path>'s line (or is added at the end when
# the list has none), "- <path>" removes it. The two spaces are kept, and the
# path is compared whole (as list_resha).
sums_set() { # <list> <changes>
    awk -v c="$2" '
        BEGIN { while ((getline l < c) > 0) { split(l, w, " "); want[w[2]] = w[1]; order[++n] = w[2] } }
        {
            head = substr($0, 1, 64); mid = substr($0, 65, 2); tail = substr($0, 67)
            if (head ~ /^[0-9a-f]+$/ && length(head) == 64 && mid == "  " && (tail in want)) {
                if (!(tail in done) && want[tail] != "-") print want[tail] "  " tail
                done[tail] = 1
                next
            }
            print
        }
        END { for (i = 1; i <= n; i++) if (!(order[i] in done) && want[order[i]] != "-") print want[order[i]] "  " order[i] }
    ' "$1"
}

# The same for an ids list ("<dev:inode:size:mtime> <path>").
ids_set() { # <list> <changes>
    awk -v c="$2" '
        BEGIN { while ((getline l < c) > 0) { split(l, w, " "); want[w[2]] = w[1]; order[++n] = w[2] } }
        NF == 2 && ($2 in want) {
            if (!($2 in done) && want[$2] != "-") print want[$2] " " $2
            done[$2] = 1
            next
        }
        { print }
        END { for (i = 1; i <= n; i++) if (!(order[i] in done) && want[order[i]] != "-") print want[order[i]] " " order[i] }
    ' "$1"
}

# How often <path> is in a list (its second field).
list_count() { awk -v p="$2" '$2 == p { n++ } END { print n + 0 }' "$1" 2>/dev/null; }

gpu_say() { # <placed|none|skipped> <words>: the finish's line (the app shows it), and the receipt's
    GPU_LINE="$1: $2"
    say "@@RESULT a56-gpu $1 $2"
}

# After kc_activate and image.conf: never refuses the finish. Dies only when a
# move into the image fails (the kernel is activated then; Restore puts the set
# back). Its variables are g_*: the finish's own (out, kc, bid, name) stay.
a56_gpu_place() {
    GPU_LINE=""
    [ "$(conf "$STAGE/image.conf" build)" = "$A56_GPU_BUILD" ] || return 0
    if [ ! -f "$TOOL_BIN" ] || [ -L "$TOOL_BIN" ] || [ ! -x "$TOOL_BIN" ]; then
        gpu_say none "this runtime has no bin/oneios-tool: the session stays 2D"
        return 0
    fi
    g_want=$(awk '$2 == "bin/oneios-tool" { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$g_want" ] && [ "$(sha "$TOOL_BIN")" = "$g_want" ] ||
        { gpu_say skipped "bin/oneios-tool is not the file that was staged: stage the runtime again"; return 0; }
    [ -f "$STAGE/image/$GPU_TRUST" ] && [ ! -L "$STAGE/image/$GPU_TRUST" ] &&
        [ "$(list_count "$STAGE/image.sha256" "$GPU_TRUST")" = 1 ] && [ "$(list_count "$STAGE/image.ids" "$GPU_TRUST")" = 1 ] ||
        { gpu_say skipped "the image set has no listed $GPU_TRUST: the addon's code would not be trusted"; return 0; }
    # The tool's --out (empty, root's, 0700), its TMPDIR, and root's own work (its output, the lists).
    g_w="$out/a56gpu"
    g_x="$out/a56gpu.root"
    rm -rf "$g_w" "$g_w.tmp" "$g_x" && mkdir "$g_w" "$g_w.tmp" "$g_x" &&
        own "$g_w" 0700 && own "$g_w.tmp" 0700 && own "$g_x" 0700 ||
        { gpu_say skipped "could not make $g_w"; return 0; }
    TMPDIR="$g_w.tmp" nice -n 10 "$TOOL_BIN" image a56-gpu-place --stage "$STAGE" --out "$g_w" \
        </dev/null >"$g_x/out" 2>"$g_x/err"
    g_rc=$?
    g_last=$(tail -n 1 "$g_x/out" 2>/dev/null)
    g_err=$(grep -v '^ *$' "$g_x/err" 2>/dev/null | tail -n 1 | cut -c1-200)
    case "$g_last" in
        "@@A56GPU none: "*)
            if [ $g_rc = 0 ]; then
                gpu_say none "${g_last#@@A56GPU none: }"
            else
                gpu_say skipped "oneios-tool image a56-gpu-place said none with status $g_rc"
            fi
            return 0 ;;
        "@@A56GPU error: "*)
            gpu_say skipped "${g_last#@@A56GPU error: }"
            return 0 ;;
        "@@A56GPU placed: "*) ;;
        *)
            # An older runtime's tool: `image` with a command it does not know prints its usage (which does not
            # name a56-gpu-place) and exits 1, with nothing on stdout.
            if [ $g_rc = 1 ] && ! grep -q '^@@A56GPU' "$g_x/out" && ! grep -q 'a56-gpu-place' "$g_x/err"; then
                gpu_say none "this runtime's oneios-tool has no image a56-gpu-place (an older runtime): the session stays 2D"
            else
                gpu_say skipped "oneios-tool image a56-gpu-place ended with status $g_rc${g_err:+: $g_err}"
            fi
            return 0 ;;
    esac
    [ $g_rc = 0 ] || { gpu_say skipped "oneios-tool image a56-gpu-place said placed but ended with status $g_rc"; return 0; }
    # kernel.kc.gpuaddon SHA BYTES; owner-trust.json SHA; manifest.json SHA
    read -r g_n1 g_asha g_abytes g_n2 g_tsha g_n3 g_msha g_more <<EOF
${g_last#@@A56GPU placed: }
EOF
    g_abytes=${g_abytes%;}
    g_tsha=${g_tsha%;}
    [ "$g_n1" = kernel.kc.gpuaddon ] && [ "$g_n2" = owner-trust.json ] && [ "$g_n3" = manifest.json ] && [ -z "$g_more" ] &&
        is_hex64 "$g_asha" && is_dec "$g_abytes" && is_hex64 "$g_tsha" && is_hex64 "$g_msha" ||
        { gpu_say skipped "oneios-tool's placed line is not as expected: $(echo "$g_last" | cut -c1-200)"; return 0; }
    # Exactly the three files, as the line says; the manifest is this finish's (it names the new kernel.kc).
    [ "$(cd "$g_w" && find . | LC_ALL=C sort | tr '\n' ' ')" = ". ./kernel.kc.gpuaddon ./manifest.json ./owner-trust.json " ] ||
        { gpu_say skipped "oneios-tool left other files than kernel.kc.gpuaddon, owner-trust.json and manifest.json"; return 0; }
    for g_f in kernel.kc.gpuaddon owner-trust.json manifest.json; do
        [ -f "$g_w/$g_f" ] && [ ! -L "$g_w/$g_f" ] || { gpu_say skipped "$g_f is not a plain file"; return 0; }
    done
    [ "$(stat -c %s "$g_w/kernel.kc.gpuaddon" 2>/dev/null)" = "$g_abytes" ] && [ "$g_abytes" -le $GPU_ADDON_MAX ] &&
        [ "$(head -c 8 "$g_w/kernel.kc.gpuaddon")" = NGPUADD2 ] &&
        [ "$(sha "$g_w/kernel.kc.gpuaddon")" = "$g_asha" ] ||
        { gpu_say skipped "the gpuaddon the tool wrote is not the one it named (NGPUADD2, $g_abytes bytes, 64 MiB at most)"; return 0; }
    [ "$(sha "$g_w/owner-trust.json")" = "$g_tsha" ] && [ "$(sha "$g_w/manifest.json")" = "$g_msha" ] ||
        { gpu_say skipped "owner-trust.json or manifest.json is not the one the tool named"; return 0; }
    grep -Fq "\"sha256\": \"$kc\"" "$g_w/manifest.json" && grep -Fq "\"sha256\": \"$g_tsha\"" "$g_w/manifest.json" ||
        { gpu_say skipped "the tool's manifest.json does not name the new kernel.kc and owner-trust.json"; return 0; }
    # The new image.sha256 first, checked, before anything moves.
    {
        echo "$g_asha $GPU_ADDON"
        echo "$g_tsha $GPU_TRUST"
        echo "$g_msha manifest.json"
    } > "$g_x/sums.changes" && sums_set "$STAGE/image.sha256" "$g_x/sums.changes" > "$g_x/image.sha256" ||
        { gpu_say skipped "could not rewrite image.sha256"; return 0; }
    for g_l in "$g_asha  $GPU_ADDON" "$g_tsha  $GPU_TRUST" "$g_msha  manifest.json"; do
        [ "$(grep -Fxc -- "$g_l" "$g_x/image.sha256")" = 1 ] || { gpu_say skipped "the rewritten image.sha256 lacks '$g_l'"; return 0; }
    done
    # The moves: every state between them fails the switch's preflight (a file its list does not name, or
    # whose id or sum differs) rather than booting half-placed.
    g_fail="the kernel is activated, but the GPU addon is half in place: Restore the kept kernel set, or Update the kernel again"
    mv -f "$g_w/kernel.kc.gpuaddon" "$STAGE/image/$GPU_ADDON" && own "$STAGE/image/$GPU_ADDON" 0644 &&
        mv -f "$g_w/owner-trust.json" "$STAGE/image/$GPU_TRUST" && own "$STAGE/image/$GPU_TRUST" 0644 &&
        mv -f "$g_w/manifest.json" "$STAGE/image/manifest.json" && own "$STAGE/image/manifest.json" 0644 &&
        mv -f "$g_x/image.sha256" "$STAGE/image.sha256" || die "could not move the GPU addon in: $g_fail"
    g_aid=$(file_id "$STAGE/image/$GPU_ADDON")
    g_tid=$(file_id "$STAGE/image/$GPU_TRUST")
    g_mid=$(file_id "$STAGE/image/manifest.json")
    [ -n "$g_aid" ] && [ -n "$g_tid" ] && [ -n "$g_mid" ] || die "could not read the GPU addon's files back: $g_fail"
    {
        echo "$g_aid $GPU_ADDON"
        echo "$g_tid $GPU_TRUST"
        echo "$g_mid manifest.json"
    } > "$g_x/ids.changes" && ids_set "$STAGE/image.ids" "$g_x/ids.changes" > "$g_x/image.ids" &&
        mv -f "$g_x/image.ids" "$STAGE/image.ids" || die "could not rewrite image.ids: $g_fail"
    [ -n "$T" ] || sync
    rm -rf "$g_w" "$g_w.tmp" "$g_x"
    gpu_say placed "kernel.kc.gpuaddon $g_asha ($g_abytes bytes), owner-trust.json $g_tsha"
}

# --- The FairPlay kit onto an existing image set (docs/corefp.md) ------------
# The installed Apple Music package's APKs carry Apple's ARM64 libCoreFP.so set. The staged
# runtime's oneios-tool (`image corefp-place`) writes it under overlay/userland/corefp/ and a
# manifest.json into root's scratch folder; root checks every file line, moves the files into
# image/, and rewrites image.sha256, image.ids and manifest.json. Never during a session.
CP_MAX=1073741824
# A relative, plain path under overlay/userland/ (no "..", no leading dot, no odd bytes).
is_corefp_path() {
    case "$1" in
        ''|/*|*/|.*|*/.*|*..*|*//*|*[!A-Za-z0-9._+/-]*) return 1 ;;
    esac
    [ ${#1} -le 200 ]
}

# An installed Android package APK (/data/app/~~.../com.apple.android.music-.../*.apk):
# regular file, not a link, not group/world-writable, owned by system (1000) or root (0)
# (or $OWNER in ONEIOS_TEST_ROOT tests).
installed_apk_ok() {
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    case "$1" in
        *..*|*[!A-Za-z0-9._/~=-]*) return 1 ;;
        /*.apk) ;;
        *) return 1 ;;
    esac
    case "$(stat -c '%u %A' "$1" 2>/dev/null)" in
        *" "?????w*|*" "????????w*) return 1 ;;
        "0 "*|"1000 "*|"$OWNER "*) return 0 ;;
    esac
    return 1
}

do_corefp_place() {
    [ $# -ge 1 ] && [ $# -le 64 ] || usage "corefp-place <apk...|dir>"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    [ -f "$STAGE/runtime.conf" ] && mine "$STAGE/runtime.conf" && [ -d "$STAGE/runtime" ] ||
        refuse "no OneiOS runtime is staged: oneios-tool comes with it"
    [ -f "$TOOL_BIN" ] && [ ! -L "$TOOL_BIN" ] && [ -x "$TOOL_BIN" ] ||
        refuse "this runtime has no bin/oneios-tool: get a newer runtime"
    c_want=$(awk '$2 == "bin/oneios-tool" { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$c_want" ] && [ "$(sha "$TOOL_BIN")" = "$c_want" ] ||
        refuse "bin/oneios-tool is not the file that was staged: stage the runtime again"
    [ -f "$STAGE/image/manifest.json" ] && mine "$STAGE/image/manifest.json" &&
        [ -f "$STAGE/image.sha256" ] && mine "$STAGE/image.sha256" && [ -f "$STAGE/image.ids" ] && mine "$STAGE/image.ids" ||
        refuse "no image set is staged: make or import one first"
    c_from_kit=0
    c_kit_dir=""
    if [ $# -eq 1 ] && [ -d "$1" ]; then
        c_kit_dir=$1
        kit_ok "$c_kit_dir" || refuse "the FairPlay kit: $c_kit_dir is not a fetched folder of this stage"
        c_from_kit=1
        set --
        for c_f in $(find "$c_kit_dir" -type f \( -name '*.apk' -o -name '*.xapk' \) 2>/dev/null | LC_ALL=C sort); do
            [ ! -L "$c_f" ] || refuse "the FairPlay kit: $c_f is a link"
            is_path "${c_f#$STAGE/}" || refuse "the FairPlay kit: odd path in $c_kit_dir: $c_f"
            set -- "$@" --apk "$c_f"
        done
        [ $# -ge 2 ] || refuse "the FairPlay kit: $c_kit_dir holds no APK or XAPK file"
    else
        c_n=$#
        while [ "$c_n" -gt 0 ]; do
            c_apk=$1
            shift
            installed_apk_ok "$c_apk" || refuse "no installed Apple Music package at $c_apk"
            set -- "$@" --apk "$c_apk"
            c_n=$((c_n - 1))
        done
    fi
    # Root's own scratch folder: --out (empty, 0700), its TMPDIR, and the tool's output and error.
    X="$STAGE/cp"
    W="$X/out"
    [ ! -L "$X" ] || refuse "$X is a link"
    rm -rf "$X" "$W.tmp" && mkdir "$X" "$W" "$W.tmp" && own "$X" 0700 && own "$W" 0700 && own "$W.tmp" 0700 ||
        die "could not make $X"
    TMPDIR="$W.tmp" nice -n 10 "$TOOL_BIN" image corefp-place --stage "$STAGE" --out "$W" "$@" \
        </dev/null >"$X/tool.out" 2>"$X/tool.err"
    c_rc=$?
    # Every line of the run that is a file or the placed one, before the case reads its last line.
    c_placed=$(grep -F '@@COREFP placed: ' "$X/tool.out" 2>/dev/null | tail -n 1)
    c_last=$(tail -n 1 "$X/tool.out" 2>/dev/null)
    case "$c_placed" in "@@COREFP placed: "*) c_last=$c_placed ;; esac
    c_err=$(grep -v '^ *$' "$X/tool.err" 2>/dev/null | tail -n 1 | cut -c1-300)
    case "$c_last" in
        "@@COREFP none: "*)
            [ $c_rc = 0 ] || refuse "the FairPlay kit: oneios-tool meant to place it and ended with status $c_rc"
            rm -rf "$X"
            [ "$c_from_kit" = 1 ] && rm -rf "$c_kit_dir"
            say "@@RESULT corefp none ${c_last#@@COREFP none: }"
            say "@@OK corefp-place"
            return 0 ;;
        "@@COREFP error: "*)
            refuse "the FairPlay kit: ${c_last#@@COREFP error: }" ;;
        "@@COREFP placed: "*)
            [ $c_rc = 0 ] || refuse "the FairPlay kit: oneios-tool said placed and ended with status $c_rc${c_err:+: $c_err}" ;;
        *)
            refuse "the FairPlay kit needs a newer runtime (its oneios-tool has no image corefp-place)${c_err:+: $c_err}" ;;
    esac
    # The last line: "<n> files; manifest.json <sha> <bytes>; CoreFP <sha>".
    read -r c_n1 c_n2 c_m1 c_msha c_mbytes c_core c_corefp c_more <<EOF
${c_last#@@COREFP placed: }
EOF
    c_msha=${c_msha%;}
    c_mbytes=${c_mbytes%;}
    [ "$c_n2" = files\; ] && [ "$c_m1" = manifest.json ] && [ "$c_core" = CoreFP ] && [ -z "$c_more" ] &&
        is_dec "$c_n1" && is_hex64 "$c_msha" && is_dec "$c_mbytes" && is_hex64 "$c_corefp" ||
        { refuse "the FairPlay kit: oneios-tool's placed line is not as expected: $(echo "$c_last" | cut -c1-200)"; }
    # Every file line: PATH SHA256 BYTES, a plain overlay/userland/ path, the file as it says.
    c_changes="$X/sums.changes"
    true > "$c_changes"
    c_files=0
    while read -r c_path c_sha c_bytes; do
        [ -n "$c_path" ] && [ -n "$c_sha" ] && [ -n "$c_bytes" ] || continue
        c_rel=${c_path#overlay/userland/corefp/}
        [ "$c_rel" != "$c_path" ] && is_corefp_path "$c_rel" || refuse "the FairPlay kit: an odd path from the tool: $c_path"
        is_hex64 "$c_sha" && is_dec "$c_bytes" && [ "$c_bytes" -le $CP_MAX ] || refuse "the FairPlay kit: $c_path has an odd SHA-256 or size"
        [ -f "$W/$c_path" ] && [ ! -L "$W/$c_path" ] || refuse "the FairPlay kit: the tool named $c_path but wrote no such file"
        [ "$(stat -c %s "$W/$c_path" 2>/dev/null)" = "$c_bytes" ] && [ "$(sha "$W/$c_path")" = "$c_sha" ] ||
            refuse "the FairPlay kit: $c_path is not the file the tool named"
        grep -Fq "\"path\": \"$c_path\"" "$W/manifest.json" || refuse "the FairPlay kit: the tool's manifest.json lacks $c_path"
        echo "$c_sha  $c_path" >> "$c_changes"
        c_files=$((c_files + 1))
    done <<EOF2
$(sed -n 's/^@@COREFP file: //p' "$X/tool.out")
EOF2
    [ "$c_files" -ge 1 ] && [ "$c_files" = "$c_n1" ] || refuse "the FairPlay kit: the tool named $c_files files, its placed line $c_n1"
    [ -f "$W/manifest.json" ] && [ ! -L "$W/manifest.json" ] || refuse "the FairPlay kit: the tool wrote no manifest.json"
    [ "$(stat -c %s "$W/manifest.json" 2>/dev/null)" = "$c_mbytes" ] && [ "$(sha "$W/manifest.json")" = "$c_msha" ] ||
        refuse "the FairPlay kit: manifest.json is not the file the tool named"
    # The tool's manifest is this set's, moved on: it names the same kernel and every new file.
    c_kc=$(awk '$2 == "kernel.kc" { print $1 }' "$STAGE/image.sha256" 2>/dev/null | head -n 1)
    [ -z "$c_kc" ] || grep -Fq "\"sha256\": \"$c_kc\"" "$W/manifest.json" ||
        refuse "the FairPlay kit: the tool's manifest.json does not name this set's kernel.kc"
    # Nothing else: exactly the named files and the manifest.
    c_extra=$(cd "$W" && find . ! -type d | sed 's|^\./||' |
        awk -v s="$c_changes" 'BEGIN { while ((getline l < s) > 0) { split(l, w, " "); listed[w[2]] = 1 } listed["manifest.json"] = 1 }
             !($0 in listed)')
    [ -z "$c_extra" ] || refuse "the FairPlay kit: the tool left other files: $(echo $c_extra | cut -c1-200)"
    # The new image.sha256 first, checked, before anything moves: the files' lines and the new
    # manifest.json's (the set's own manifest is replaced whole).
    { cat "$c_changes"; echo "$c_msha  manifest.json"; } > "$X/all.changes"
    sums_set "$STAGE/image.sha256" "$X/all.changes" > "$X/image.sha256" || die "could not rewrite image.sha256"
    while read -r c_sum c_path; do
        [ -n "$c_path" ] || continue
        [ "$(grep -Fxc -- "$c_sum  $c_path" "$X/image.sha256")" = 1 ] ||
            die "the rewritten image.sha256 lacks '$c_path $c_sum'"
    done < "$X/all.changes"
    # The moves: every folder first, then each file, then the manifest and the two lists. Every state
    # between them fails the switch's preflight (a file its list does not name, or whose sum differs).
    c_fail="the FairPlay kit is half in place: run it again, or import the image set again"
    while read -r c_sum c_path; do
        c_dir=$(dirname "$STAGE/image/$c_path")
        [ ! -L "$c_dir" ] || die "$c_dir is a link: $c_fail"
        [ -d "$c_dir" ] || { mkdir -p "$c_dir" && own "$c_dir" 0700; } || die "could not make $c_dir: $c_fail"
        mv -f "$W/$c_path" "$STAGE/image/$c_path" && own "$STAGE/image/$c_path" 0644 ||
            die "could not move $c_path in: $c_fail"
    done < "$c_changes"
    mv -f "$W/manifest.json" "$STAGE/image/manifest.json" && own "$STAGE/image/manifest.json" 0644 ||
        die "could not move manifest.json in: $c_fail"
    # The ids lines: the moved files' and the manifest's device/inode/size/mtime.
    {
        while read -r c_sum c_path; do
            echo "$(file_id "$STAGE/image/$c_path") $c_path"
        done < "$c_changes"
        echo "$(file_id "$STAGE/image/manifest.json") manifest.json"
    } > "$X/ids.changes" && ids_set "$STAGE/image.ids" "$X/ids.changes" > "$X/image.ids" &&
        mv -f "$X/image.ids" "$STAGE/image.ids" || die "could not rewrite image.ids: $c_fail"
    mv -f "$X/image.sha256" "$STAGE/image.sha256" || die "could not move image.sha256 in: $c_fail"
    chmod 0600 "$STAGE/image.sha256" "$STAGE/image.ids"
    [ -n "$T" ] || sync
    rm -rf "$X"
    [ "$c_from_kit" = 1 ] && rm -rf "$c_kit_dir"
    say "@@RESULT corefp placed $c_files files under overlay/userland/corefp (CoreFP $c_corefp)"
    say "@@OK corefp-place"
}

# --- The FairPlay, Apple ID shim and SAPD pieces of a staged set (docs/oneios.md, "Patches") ---
# What the staged image set and its runtime carry for FairPlay, the Apple ID shim and SAPD, and the three
# verbs that put the missing pieces in. All of it goes through the staged runtime's bin/oneios-tool:
#
#   patches              read only: `image patches --stage STAGE` prints one
#                        `@@PATCH <id> <applied|missing|unknown> <detail>` line per item, in the fixed
#                        order of PATCH_IDS, and last `@@PATCHES done: N items, A applied, M missing,
#                        U unknown`. Root checks every word and answers `@@RESULT patch <id> <state>
#                        <detail>` for each and `@@RESULT patches <applied> <missing> <unknown>`. It
#                        writes nothing, not even a scratch folder.
#   addon-merge          `image addon-merge --stage STAGE --out DIR`: the runtime's add-on as
#                        image/kernel.kc.gpuaddon, overlay/userland/owner-trust.json and the set's
#                        manifest.json.
#   sapd-place <kitdir>  `image sapd-place --stage STAGE --out DIR --kit KITDIR`: the same three names,
#                        from the kit `sapd-kit` fetched.
#   sapd-kit <dir> [replace]
#                        `sapd kit-fetch --out DIR`: the kit's files into a folder of the stage; root
#                        checks every `@@KIT file: PATH SHA256 BYTES` line against what the tool wrote.
#                        With `replace`, root stages into a sibling temp folder and atomically swaps.
#
# The two placing verbs are do_corefp_place's: the tool writes into root's scratch folder (empty, 0700),
# root checks every word of the placed line (`@@ADDON`/`@@SAPD placed: kernel.kc.gpuaddon SHA BYTES;
# owner-trust.json SHA; manifest.json SHA`), every file the tool wrote (its size, its SHA-256, nothing
# else), rewrites image.sha256 and image.ids, and moves the three files into image/. A tool with nothing
# for this set (`none`, with an empty folder), one that fails, an older runtime's tool, a stray file or
# a wrong sum is refused and leaves the set exactly as it was. Never during a session.
PATCH_IDS="kernel kernel-fairplay kernel-service-addon kernel-sapd-inject kernel-appleid-compat addon shim-appleid shim-activation shim-location shim-fairplay sapd-service sapd-mescal sapd-assets corefp-kit conf boot"
# One file of the SAPD kit: 1 GiB at most.
KIT_MAX=1073741824

# The staged runtime's bin/oneios-tool: the file root hashed when the runtime was staged.
tool_check() {
    [ -f "$STAGE/runtime.conf" ] && mine "$STAGE/runtime.conf" && [ -d "$STAGE/runtime" ] ||
        refuse "no OneiOS runtime is staged: oneios-tool comes with it"
    [ -f "$TOOL_BIN" ] && [ ! -L "$TOOL_BIN" ] && [ -x "$TOOL_BIN" ] ||
        refuse "this runtime has no bin/oneios-tool: get a newer runtime"
    tc_want=$(awk '$2 == "bin/oneios-tool" { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$tc_want" ] && [ "$(sha "$TOOL_BIN")" = "$tc_want" ] ||
        refuse "bin/oneios-tool is not the file that was staged: stage the runtime again"
}

# The staged image set with its two lists.
image_check() {
    [ -f "$STAGE/image/manifest.json" ] && mine "$STAGE/image/manifest.json" &&
        [ -f "$STAGE/image.sha256" ] && mine "$STAGE/image.sha256" && [ -f "$STAGE/image.ids" ] && mine "$STAGE/image.ids" ||
        refuse "no image set is staged: make or import one first"
}

# One line of the tool's own words for the app: no control characters, no leading or trailing space,
# 200 characters at most.
clean_text() {
    printf '%s' "$1" | tr -d '\001-\037\177' | cut -c1-200 | sed 's/^ *//; s/ *$//'
}

do_patches() {
    [ $# -eq 0 ] || usage "patches"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    tool_check
    image_check
    # Read only: nothing is written, not even a scratch folder (the tool's answer is held in a variable).
    p_out=$("$TOOL_BIN" image patches --stage "$STAGE" </dev/null 2>&1)
    p_rc=$?
    # The tool's own last line (its standard error, if any, is merged in and may follow it).
    p_last=$(printf '%s\n' "$p_out" | grep -F '@@PATCHES ' 2>/dev/null | tail -n 1)
    case "$p_last" in
        "@@PATCHES error: "*) refuse "the patch list: ${p_last#@@PATCHES error: }" ;;
        "@@PATCHES done: "*) ;;
        *)
            # An older runtime's tool: `image` with a command it does not know prints its usage and exits 1.
            if [ $p_rc = 1 ] && ! printf '%s\n' "$p_out" | grep -q '^@@PATCH'; then
                refuse "the patch list needs a newer runtime (its oneios-tool has no image patches)"
            fi
            refuse "the patch list: oneios-tool image patches ended with status $p_rc without an answer" ;;
    esac
    [ $p_rc = 0 ] || refuse "the patch list: oneios-tool said done and ended with status $p_rc"
    p_i=0 p_a=0 p_m=0 p_u=0
    while read -r p_id p_state p_detail; do
        [ -n "$p_id" ] || continue
        p_i=$((p_i + 1))
        [ "$p_id" = "$(printf '%s' "$PATCH_IDS" | cut -d' ' -f$p_i)" ] ||
            refuse "the patch list: oneios-tool named '$p_id' as item $p_i, which is not in this OneOS's order"
        case "$p_state" in
            applied) p_a=$((p_a + 1)) ;;
            missing) p_m=$((p_m + 1)) ;;
            unknown) p_u=$((p_u + 1)) ;;
            *) refuse "the patch list: '$p_id' is not applied, missing or unknown" ;;
        esac
        p_detail=$(clean_text "$p_detail")
        say "@@RESULT patch $p_id $p_state${p_detail:+ $p_detail}"
    done <<EOF
$(printf '%s\n' "$p_out" | sed -n 's/^@@PATCH //p')
EOF
    p_all=$(printf '%s' "$PATCH_IDS" | wc -w | tr -d ' ')
    [ "$p_i" = "$p_all" ] || refuse "the patch list: oneios-tool named $p_i items, this OneOS knows $p_all"
    read -r p_dn p_dw1 p_da p_dw2 p_dm p_dw3 p_du p_dw4 p_more <<EOF
${p_last#@@PATCHES done: }
EOF
    p_dw1=${p_dw1%,} p_dw2=${p_dw2%,} p_dw3=${p_dw3%,}
    [ "$p_dw1" = items ] && [ "$p_dw2" = applied ] && [ "$p_dw3" = missing ] && [ "$p_dw4" = unknown ] && [ -z "$p_more" ] &&
        is_dec "$p_dn" && is_dec "$p_da" && is_dec "$p_dm" && is_dec "$p_du" ||
        refuse "the patch list: oneios-tool's done line is not as expected: $(echo "$p_last" | cut -c1-200)"
    [ "$p_dn" = "$p_i" ] && [ "$p_da" = "$p_a" ] && [ "$p_dm" = "$p_m" ] && [ "$p_du" = "$p_u" ] ||
        refuse "the patch list: oneios-tool's counts ($p_dn $p_da $p_dm $p_du) are not the lines it printed ($p_i $p_a $p_m $p_u)"
    say "@@RESULT patches $p_a $p_m $p_u"
    say "@@OK patches"
}

# Root's scratch folder of a placing verb goes before every refusal and at its end.
trio_clean() { rm -rf "$X" "$W.tmp"; }

# <verb> <tag> <word> <kit dir or -> <what a refusal calls it> [replace flag]: the tool's three files into the image set.
trio_place() {
    tp_verb=$1 tp_tag=$2 tp_word=$3 tp_kit=$4 tp_what=$5 tp_replace=${6:-0}
    case "$tp_replace" in 0 | replace) ;; *) die "trio_place: '$tp_replace' is not 0 or replace" ;; esac
    X="$STAGE/$tp_word"
    W="$X/out"
    [ ! -L "$X" ] || refuse "$X is a link"
    rm -rf "$X" "$W.tmp" && mkdir "$X" "$W" "$W.tmp" && own "$X" 0700 && own "$W" 0700 && own "$W.tmp" 0700 ||
        die "could not make $X"
    [ -z "$(ls -A "$W")" ] || die "$W is not empty"
    if [ "$tp_kit" = - ]; then
        tp_cmd="image addon-merge"
        if [ "$tp_replace" = replace ]; then
            TMPDIR="$W.tmp" nice -n 10 "$TOOL_BIN" image addon-merge --replace --stage "$STAGE" --out "$W" \
                </dev/null >"$X/tool.out" 2>"$X/tool.err"
        else
            TMPDIR="$W.tmp" nice -n 10 "$TOOL_BIN" image addon-merge --stage "$STAGE" --out "$W" \
                </dev/null >"$X/tool.out" 2>"$X/tool.err"
        fi
    else
        tp_cmd="image sapd-place"
        TMPDIR="$W.tmp" nice -n 10 "$TOOL_BIN" image sapd-place --stage "$STAGE" --out "$W" --kit "$tp_kit" \
            </dev/null >"$X/tool.out" 2>"$X/tool.err"
    fi
    tp_rc=$?
    tp_placed=$(grep -F "$tp_tag placed: " "$X/tool.out" 2>/dev/null | tail -n 1)
    tp_last=$(tail -n 1 "$X/tool.out" 2>/dev/null)
    case "$tp_placed" in "$tp_tag placed: "*) tp_last=$tp_placed ;; esac
    tp_err=$(grep -v '^ *$' "$X/tool.err" 2>/dev/null | tail -n 1 | cut -c1-200)
    case "$tp_last" in
        "$tp_tag none: "*)
            [ $tp_rc = 0 ] || { trio_clean; refuse "$tp_what: oneios-tool meant to place nothing and ended with status $tp_rc"; }
            [ -z "$(ls -A "$W")" ] || { trio_clean; refuse "$tp_what: oneios-tool said none and wrote files anyway"; }
            trio_clean
            say "@@RESULT $tp_word none $(clean_text "${tp_last#$tp_tag none: }")"
            say "@@OK $tp_verb"
            return 0 ;;
        "$tp_tag error: "*)
            trio_clean
            refuse "$tp_what: ${tp_last#$tp_tag error: }" ;;
        "$tp_tag placed: "*) ;;
        *)
            if [ $tp_rc = 1 ] && ! grep -q "^$tp_tag" "$X/tool.out" && ! grep -q "$tp_cmd" "$X/tool.err"; then
                trio_clean
                refuse "$tp_what needs a newer runtime (its oneios-tool has no $tp_cmd)"
            fi
            trio_clean
            refuse "$tp_what: oneios-tool $tp_cmd ended with status $tp_rc${tp_err:+: $tp_err}" ;;
    esac
    [ $tp_rc = 0 ] || { trio_clean; refuse "$tp_what: oneios-tool said placed and ended with status $tp_rc${tp_err:+: $tp_err}"; }
    # kernel.kc.gpuaddon SHA BYTES; owner-trust.json SHA; manifest.json SHA
    read -r tp_n1 tp_asha tp_abytes tp_n2 tp_tsha tp_n3 tp_msha tp_more <<EOF
${tp_last#$tp_tag placed: }
EOF
    tp_abytes=${tp_abytes%;} tp_tsha=${tp_tsha%;} tp_msha=${tp_msha%;}
    [ "$tp_n1" = "$GPU_ADDON" ] && [ "$tp_n2" = owner-trust.json ] && [ "$tp_n3" = manifest.json ] && [ -z "$tp_more" ] &&
        is_hex64 "$tp_asha" && is_dec "$tp_abytes" && is_hex64 "$tp_tsha" && is_hex64 "$tp_msha" ||
        { trio_clean; refuse "$tp_what: oneios-tool's placed line is not as expected: $(echo "$tp_last" | cut -c1-200)"; }
    # Exactly the three files, as the line says.
    [ "$(cd "$W" && find . | LC_ALL=C sort | tr '\n' ' ')" = ". ./$GPU_ADDON ./manifest.json ./owner-trust.json " ] ||
        { trio_clean; refuse "$tp_what: oneios-tool left other files than $GPU_ADDON, owner-trust.json and manifest.json"; }
    for tp_f in "$GPU_ADDON" owner-trust.json manifest.json; do
        [ -f "$W/$tp_f" ] && [ ! -L "$W/$tp_f" ] || { trio_clean; refuse "$tp_what: $tp_f is not a plain file"; }
    done
    [ "$(stat -c %s "$W/$GPU_ADDON" 2>/dev/null)" = "$tp_abytes" ] && [ "$tp_abytes" -le $GPU_ADDON_MAX ] &&
        [ "$(sha "$W/$GPU_ADDON")" = "$tp_asha" ] ||
        { trio_clean; refuse "$tp_what: the add-on the tool wrote is not the one it named ($tp_abytes bytes, 64 MiB at most)"; }
    [ "$(sha "$W/owner-trust.json")" = "$tp_tsha" ] && [ "$(sha "$W/manifest.json")" = "$tp_msha" ] ||
        { trio_clean; refuse "$tp_what: owner-trust.json or manifest.json is not the file the tool named"; }
    # The tool's manifest is this set's, moved on: it names the new owner-trust.json and the set's kernel.kc.
    grep -Fq "\"sha256\": \"$tp_tsha\"" "$W/manifest.json" ||
        { trio_clean; refuse "$tp_what: the tool's manifest.json does not name the new owner-trust.json"; }
    tp_kc=$(awk '$2 == "kernel.kc" { print $1 }' "$STAGE/image.sha256" 2>/dev/null | head -n 1)
    [ -z "$tp_kc" ] || grep -Fq "\"sha256\": \"$tp_kc\"" "$W/manifest.json" ||
        { trio_clean; refuse "$tp_what: the tool's manifest.json does not name this set's kernel.kc"; }
    # Nothing of the set's own is a link, and the folder of owner-trust.json is there.
    for tp_t in "$STAGE/image/$GPU_ADDON" "$STAGE/image/$GPU_TRUST" "$STAGE/image/manifest.json"; do
        [ ! -L "$tp_t" ] || { trio_clean; refuse "$tp_what: $tp_t is a link"; }
    done
    tp_dir=$(dirname "$STAGE/image/$GPU_TRUST")
    [ ! -L "$tp_dir" ] || { trio_clean; refuse "$tp_what: $tp_dir is a link"; }
    [ -d "$tp_dir" ] || { mkdir -p "$tp_dir" && own "$tp_dir" 0700; } || die "could not make $tp_dir"
    # The new image.sha256 first, checked, before anything moves.
    {
        echo "$tp_asha $GPU_ADDON"
        echo "$tp_tsha $GPU_TRUST"
        echo "$tp_msha manifest.json"
    } > "$X/sums.changes" && sums_set "$STAGE/image.sha256" "$X/sums.changes" > "$X/image.sha256" ||
        die "could not rewrite image.sha256"
    for tp_l in "$tp_asha  $GPU_ADDON" "$tp_tsha  $GPU_TRUST" "$tp_msha  manifest.json"; do
        [ "$(grep -Fxc -- "$tp_l" "$X/image.sha256")" = 1 ] || die "the rewritten image.sha256 lacks '$tp_l'"
    done
    # The moves: every state between them fails the switch's preflight (a file its list does not name, or
    # whose id or sum differs) rather than booting half-placed.
    tp_fail="$tp_what is half in place: run it again, or import the image set again"
    mv -f "$W/$GPU_ADDON" "$STAGE/image/$GPU_ADDON" && own "$STAGE/image/$GPU_ADDON" 0644 &&
        mv -f "$W/owner-trust.json" "$STAGE/image/$GPU_TRUST" && own "$STAGE/image/$GPU_TRUST" 0644 &&
        mv -f "$W/manifest.json" "$STAGE/image/manifest.json" && own "$STAGE/image/manifest.json" 0644 &&
        mv -f "$X/image.sha256" "$STAGE/image.sha256" || die "could not move the files in: $tp_fail"
    tp_aid=$(file_id "$STAGE/image/$GPU_ADDON")
    tp_tid=$(file_id "$STAGE/image/$GPU_TRUST")
    tp_mid=$(file_id "$STAGE/image/manifest.json")
    [ -n "$tp_aid" ] && [ -n "$tp_tid" ] && [ -n "$tp_mid" ] || die "could not read the new files back: $tp_fail"
    {
        echo "$tp_aid $GPU_ADDON"
        echo "$tp_tid $GPU_TRUST"
        echo "$tp_mid manifest.json"
    } > "$X/ids.changes" && ids_set "$STAGE/image.ids" "$X/ids.changes" > "$X/image.ids" &&
        mv -f "$X/image.ids" "$STAGE/image.ids" || die "could not rewrite image.ids: $tp_fail"
    own "$STAGE/image.sha256" 0600 && own "$STAGE/image.ids" 0600 || die "could not set the lists' mode: $tp_fail"
    [ -n "$T" ] || sync
    trio_clean
    say "@@RESULT $tp_word placed $GPU_ADDON $tp_asha ($tp_abytes bytes), owner-trust.json $tp_tsha"
    say "@@OK $tp_verb"
}

do_addon_merge() {
    case $# in
        0) tp_replace=0 ;;
        1) [ "$1" = replace ] || usage "addon-merge [replace]"; tp_replace=$1 ;;
        *) usage "addon-merge [replace]" ;;
    esac
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    tool_check
    image_check
    trio_place addon-merge @@ADDON addon - "the runtime add-on" "$tp_replace"
}

# A kit folder of this stage: a plain path under $STAGE, root's, not a link, with files in it.
kit_ok() { # <dir>
    case "$1" in "$STAGE"/*) ;; *) return 1 ;; esac
    is_path "${1#$STAGE/}" || return 1
    [ -d "$1" ] && [ ! -L "$1" ] && mine "$1" || return 1
    [ -n "$(ls -A "$1")" ] || return 1
}

do_sapd_place() {
    [ $# -eq 1 ] || usage "sapd-place <kitdir>"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    tool_check
    image_check
    kit_ok "$1" || refuse "the SAPD placement: $1 is not a kit folder of this stage: fetch the kit first"
    trio_place sapd-place @@SAPD sapd "$1" "the SAPD placement"
}

do_sapd_kit() {
    case $# in
        1) k_replace=0 ;;
        2) [ "$2" = replace ] || usage "sapd-kit <dir> [replace]"; k_replace=1 ;;
        *) usage "sapd-kit <dir> [replace]" ;;
    esac
    k_dir=$1
    case "$k_dir" in "$STAGE"/*) ;; *) usage "sapd-kit: '$k_dir' is not a folder of the stage" ;; esac
    is_path "${k_dir#$STAGE/}" || usage "sapd-kit: '$k_dir' is not a plain path"
    [ "$k_dir" != "$STAGE/sapdkit" ] || usage "sapd-kit: '$k_dir' is root's own work folder"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    tool_check
    [ ! -L "$k_dir" ] || refuse "the SAPD kit: $k_dir is a link"
    k_had=0
    if [ -e "$k_dir" ]; then
        [ -d "$k_dir" ] && mine "$k_dir" || refuse "the SAPD kit: $k_dir is not root's folder"
        if [ -n "$(ls -A "$k_dir")" ]; then
            [ "$k_replace" = 1 ] || refuse "the SAPD kit: $k_dir is not empty"
            k_had=1
        fi
    elif [ "$k_replace" = 0 ]; then
        mkdir -p "$k_dir" && own "$k_dir" 0700 || die "could not make $k_dir"
    fi
    # Root's own folder for the tool's output and its TMPDIR; when replacing a live kit, stage into $X/new first.
    X="$STAGE/sapdkit"
    rm -rf "$X" && mkdir "$X" "$X/tmp" && own "$X" 0700 && own "$X/tmp" 0700 || die "could not make $X"
    if [ "$k_had" = 1 ]; then
        k_work="$X/new"
        mkdir "$k_work" && own "$k_work" 0700 || die "could not make $k_work"
        kit_clean() { rm -rf "$X"; }
    else
        k_work="$k_dir"
        if [ ! -e "$k_work" ]; then mkdir -p "$k_work" && own "$k_work" 0700 || die "could not make $k_work"; fi
        kit_clean() { rm -rf "$X" "$k_dir"; }
    fi
    TMPDIR="$X/tmp" nice -n 10 "$TOOL_BIN" sapd kit-fetch --out "$k_work" </dev/null >"$X/tool.out" 2>"$X/tool.err"
    k_rc=$?
    k_placed=$(grep -F '@@KIT placed: ' "$X/tool.out" 2>/dev/null | tail -n 1)
    k_last=$(tail -n 1 "$X/tool.out" 2>/dev/null)
    case "$k_placed" in "@@KIT placed: "*) k_last=$k_placed ;; esac
    k_err=$(grep -v '^ *$' "$X/tool.err" 2>/dev/null | tail -n 1 | cut -c1-200)
    case "$k_last" in
        "@@KIT none: "*)
            [ $k_rc = 0 ] || { kit_clean; refuse "the SAPD kit: oneios-tool meant to fetch nothing and ended with status $k_rc"; }
            [ -z "$(ls -A "$k_work")" ] || { kit_clean; refuse "the SAPD kit: oneios-tool said none and wrote files anyway"; }
            kit_clean
            say "@@RESULT kit none $(clean_text "${k_last#@@KIT none: }")"
            say "@@OK sapd-kit"
            return 0 ;;
        "@@KIT error: "*)
            kit_clean
            refuse "the SAPD kit: ${k_last#@@KIT error: }" ;;
        "@@KIT placed: "*) ;;
        *)
            if [ $k_rc = 1 ] && ! grep -q '^@@KIT' "$X/tool.out" && ! grep -q 'kit-fetch' "$X/tool.err"; then
                kit_clean
                refuse "the SAPD kit needs a newer runtime (its oneios-tool has no sapd kit-fetch)"
            fi
            kit_clean
            refuse "the SAPD kit: oneios-tool sapd kit-fetch ended with status $k_rc${k_err:+: $k_err}" ;;
    esac
    [ $k_rc = 0 ] || { kit_clean; refuse "the SAPD kit: oneios-tool said placed and ended with status $k_rc${k_err:+: $k_err}"; }
    # Every file line: PATH SHA256 BYTES, a plain relative path, the file as it says.
    k_list="$X/files.list"
    true > "$k_list"
    k_n=0
    [ -z "$(find "$k_work" -type l 2>/dev/null | head -n 1)" ] || { kit_clean; refuse "the SAPD kit: the tool left a link in the kit"; }
    while read -r k_path k_sha k_bytes; do
        [ -n "$k_path" ] && [ -n "$k_sha" ] && [ -n "$k_bytes" ] || continue
        is_path "$k_path" || { kit_clean; refuse "the SAPD kit: an odd path from the tool: $k_path"; }
        is_hex64 "$k_sha" && is_dec "$k_bytes" && [ "$k_bytes" -le $KIT_MAX ] ||
            { kit_clean; refuse "the SAPD kit: $k_path has an odd SHA-256 or size"; }
        [ -f "$k_work/$k_path" ] && [ ! -L "$k_work/$k_path" ] ||
            { kit_clean; refuse "the SAPD kit: the tool named $k_path but wrote no such file"; }
        [ "$(stat -c %s "$k_work/$k_path" 2>/dev/null)" = "$k_bytes" ] && [ "$(sha "$k_work/$k_path")" = "$k_sha" ] ||
            { kit_clean; refuse "the SAPD kit: $k_path is not the file the tool named"; }
        echo "$k_path" >> "$k_list"
        k_n=$((k_n + 1))
    done <<EOF
$(sed -n 's/^@@KIT file: //p' "$X/tool.out")
EOF
    read -r k_pn k_pw k_more <<EOF
${k_last#@@KIT placed: }
EOF
    [ "$k_pw" = files ] && [ -z "$k_more" ] && is_dec "$k_pn" ||
        { kit_clean; refuse "the SAPD kit: oneios-tool's placed line is not as expected: $(echo "$k_last" | cut -c1-200)"; }
    [ "$k_n" -ge 1 ] && [ "$k_n" = "$k_pn" ] ||
        { kit_clean; refuse "the SAPD kit: the tool named $k_n files, its placed line $k_pn"; }
    # Nothing else: exactly the named files.
    k_extra=$(cd "$k_work" && find . ! -type d | sed 's|^\./||' |
        awk -v s="$k_list" 'BEGIN { while ((getline l < s) > 0) listed[l] = 1 } !($0 in listed)')
    [ -z "$k_extra" ] || { kit_clean; refuse "the SAPD kit: the tool left other files: $(echo $k_extra | cut -c1-200)"; }
    if [ "$k_had" = 1 ]; then
        mv "$k_dir" "$X/old" && mv "$k_work" "$k_dir" || {
            [ -d "$k_dir" ] || [ ! -d "$X/old" ] || mv "$X/old" "$k_dir" 2>/dev/null
            kit_clean
            die "could not replace $k_dir with refreshed SAPD kit"
        }
    fi
    rm -rf "$X"
    [ -n "$T" ] || sync
    say "@@RESULT kit placed $k_n files in ${k_dir#$STAGE/}"
    say "@@OK sapd-kit"
}

do_corefetch() {
    [ $# -eq 1 ] || usage "corefetch <dir>"
    f_dir=$1
    case "$f_dir" in "$STAGE"/*) ;; *) usage "corefetch: '$f_dir' is not a folder of the stage" ;; esac
    is_path "${f_dir#$STAGE/}" || usage "corefetch: '$f_dir' is not a plain path"
    [ "$f_dir" != "$STAGE/corefetch" ] || usage "corefetch: '$f_dir' is root's own work folder"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    tool_check
    [ ! -L "$f_dir" ] || refuse "the Apple Music fetch: $f_dir is a link"
    if [ -e "$f_dir" ]; then
        [ -d "$f_dir" ] && mine "$f_dir" || refuse "the Apple Music fetch: $f_dir is not root's folder"
        [ -z "$(ls -A "$f_dir")" ] || refuse "the Apple Music fetch: $f_dir is not empty"
    else
        mkdir -p "$f_dir" && own "$f_dir" 0700 || die "could not make $f_dir"
    fi
    # Root's own folder for the tool's output and its TMPDIR; the fetched APKs stay in the kit folder.
    X="$STAGE/corefetch"
    rm -rf "$X" && mkdir "$X" "$X/tmp" && own "$X" 0700 && own "$X/tmp" 0700 || die "could not make $X"
    fetch_clean() { rm -rf "$X" "$f_dir"; }
    TMPDIR="$X/tmp" nice -n 10 "$TOOL_BIN" corefp fetch --out "$f_dir" </dev/null >"$X/tool.out" 2>"$X/tool.err"
    f_rc=$?
    f_placed=$(grep -F '@@APKFET fetched: ' "$X/tool.out" 2>/dev/null | tail -n 1)
    f_last=$(tail -n 1 "$X/tool.out" 2>/dev/null)
    case "$f_placed" in "@@APKFET fetched: "*) f_last=$f_placed ;; esac
    f_err=$(grep -v '^ *$' "$X/tool.err" 2>/dev/null | tail -n 1 | cut -c1-200)
    case "$f_last" in
        "@@APKFET none: "*)
            [ $f_rc = 0 ] || { fetch_clean; refuse "the Apple Music fetch: oneios-tool meant to fetch nothing and ended with status $f_rc"; }
            [ -z "$(ls -A "$f_dir")" ] || { fetch_clean; refuse "the Apple Music fetch: oneios-tool said none and wrote files anyway"; }
            fetch_clean
            say "@@RESULT corefetch none $(clean_text "${f_last#@@APKFET none: }")"
            say "@@OK corefetch"
            return 0 ;;
        "@@APKFET error: "*)
            fetch_clean
            refuse "the Apple Music fetch: ${f_last#@@APKFET error: }" ;;
        "@@APKFET fetched: "*) ;;
        *)
            if [ $f_rc = 1 ] && ! grep -q "^@@APKFET" "$X/tool.out" && ! grep -q "corefp fetch" "$X/tool.err"; then
                fetch_clean
                refuse "the Apple Music fetch needs a newer runtime (its oneios-tool has no corefp fetch)"
            fi
            fetch_clean
            refuse "the Apple Music fetch: oneios-tool corefp fetch ended with status $f_rc${f_err:+: $f_err}" ;;
    esac
    [ $f_rc = 0 ] || { fetch_clean; refuse "the Apple Music fetch: oneios-tool said fetched and ended with status $f_rc${f_err:+: $f_err}"; }
    # Every file line: PATH SHA256 BYTES, a plain relative APK path, the file as it says (1 GiB at most, as the kit).
    f_list="$X/files.list"
    true > "$f_list"
    f_n=0
    [ -z "$(find "$f_dir" -type l 2>/dev/null | head -n 1)" ] || { fetch_clean; refuse "the Apple Music fetch: the tool left a link in the kit"; }
    while read -r f_path f_sha f_bytes; do
        [ -n "$f_path" ] && [ -n "$f_sha" ] && [ -n "$f_bytes" ] || continue
        is_path "$f_path" || { fetch_clean; refuse "the Apple Music fetch: an odd path from the tool: $f_path"; }
        is_hex64 "$f_sha" && is_dec "$f_bytes" && [ "$f_bytes" -le $KIT_MAX ] ||
            { fetch_clean; refuse "the Apple Music fetch: $f_path has an odd SHA-256 or size"; }
        [ -f "$f_dir/$f_path" ] && [ ! -L "$f_dir/$f_path" ] ||
            { fetch_clean; refuse "the Apple Music fetch: the tool named $f_path but wrote no such file"; }
        [ "$(stat -c %s "$f_dir/$f_path" 2>/dev/null)" = "$f_bytes" ] && [ "$(sha "$f_dir/$f_path")" = "$f_sha" ] ||
            { fetch_clean; refuse "the Apple Music fetch: $f_path is not the file the tool named"; }
        echo "$f_path" >> "$f_list"
        f_n=$((f_n + 1))
    done <<EOF
$(sed -n 's/^@@APKFET file: //p' "$X/tool.out")
EOF
    read -r f_pn f_pw f_more <<EOF
${f_last#@@APKFET fetched: }
EOF
    [ "$f_pw" = files ] && [ -z "$f_more" ] && is_dec "$f_pn" ||
        { fetch_clean; refuse "the Apple Music fetch: oneios-tool's fetched line is not as expected: $(echo "$f_last" | cut -c1-200)"; }
    [ "$f_n" -ge 1 ] && [ "$f_n" = "$f_pn" ] ||
        { fetch_clean; refuse "the Apple Music fetch: the tool named $f_n files, its fetched line $f_pn"; }
    # Nothing else: exactly the named files.
    f_extra=$(cd "$f_dir" && find . ! -type d | sed 's|^\./||' |
        awk -v s="$f_list" 'BEGIN { while ((getline l < s) > 0) listed[l] = 1 } !($0 in listed)')
    [ -z "$f_extra" ] || { fetch_clean; refuse "the Apple Music fetch: the tool left other files: $(echo $f_extra | cut -c1-200)"; }
    rm -rf "$X"
    [ -n "$T" ] || sync
    say "@@RESULT corefetch fetched $f_n files in ${f_dir#$STAGE/}"
    say "@@OK corefetch"
}

do_finish_kernel() {
    [ $# -eq 2 ] || [ $# -eq 4 ] || usage "finish kernel <kc-sha256> <build-id> [kb-<BUILD> <xnu path>]"
    kc=$1 bid=$2
    is_hex64 "$kc" || usage "finish: kernel SHA-256"
    is_bid "$bid" || usage "finish: kernel build id"
    if [ $# -eq 4 ]; then
        # Explicit pairing folder and xnu path: e.g. 24B156 default at kernel/xnu.macho with kb-24B156,
        # secondary 24A446 at kernel/24A446/xnu.macho with kb, or legacy 24B156 at kernel/24B156/xnu.macho.
        case "$3" in
            kb) KB_DIR= ;;
            kb-*) kbd_ok "$3" >/dev/null || usage "finish: '$3' is not kb or kb-<BUILD>"; KB_DIR=$3 ;;
            *) usage "finish: '$3' is not kb or kb-<BUILD>" ;;
        esac
        case "$4" in kernel/xnu.macho|kernel/*/xnu.macho) ;; *) usage "finish: '$4' is not a kernel/xnu.macho or kernel/<dir>/xnu.macho path" ;; esac
        is_path "$4" || usage "finish: xnu path '$4'"
        KB_XNU=$4
    fi
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    [ -f "$STAGE/runtime.conf" ] && mine "$STAGE/runtime.conf" || refuse "no OneiOS runtime is staged"
    if [ -n "$KB_DIR" ]; then
        ib=$(conf "$STAGE/image.conf" build 2>/dev/null)
        [ "$ib" = "${KB_DIR#kb-}" ] || refuse "the staged image set is ${ib:-unknown}, not ${KB_DIR#kb-}: a kernel built from $KB_DIR must never boot it"
    fi
    out="$STAGE/make-kernel/out"
    kc_check_prebuilt "$out" || refuse "no phone-built kernel is staged in $out: run the kernel build first"
    rm -rf "$out/tmp"
    [ "$(sha "$out/kernel.kc")" = "$kc" ] || refuse "the built kernel.kc is not $kc: run the kernel build again"
    why=$(kc_check_inputs "$out") || refuse "$why"
    kb="$STAGE/kernel-build/$bid"
    [ ! -L "$kb" ] || refuse "$kb is a link"
    rm -rf "$kb" && mkdir -p "$kb" && own "$kb" 0700 || die "could not make $kb"
    for f in kernel.kc.build.json kernel.kc.prelink.json kernel.kc.binds.json; do
        cp -p "$out/$f" "$kb/$f" && own "$kb/$f" 0600 || die "could not keep $f"
    done
    oldsha=$(awk '$2 == "kernel.kc" { print $1 }' "$STAGE/image.sha256" 2>/dev/null | head -n 1)
    oldbid=$(conf "$STAGE/image.conf" kernel_build_id 2>/dev/null)
    case "$oldbid" in ''|-*) oldbid="unknown" ;; esac
    kc_backup "$STAGE/kernel.prev" || die "could not set the old set aside"
    why=$(kc_activate "$out" "$kc" "$bid") || die "$why"
    ic="$STAGE/image.conf"
    {
        # awk, never basic-regex grep '\|': Android's toybox grep does not alternate on \|, which left the old
        # kernel_build_id line above the new one so status kept reading the old kernel (OneiOS issue 86).
        awk -F= '$1 != "kernel_build_id" && $1 != "kernel_kc_sha256"' "$ic"
        echo "kernel_build_id=$bid"
        echo "kernel_kc_sha256=$kc"
    } > "$ic.new" && own "$ic.new" 0600 && mv -f "$ic.new" "$ic" || die "could not write image.conf"
    # The A56's GPU addon, for an iOS 16.5 set only (its @@RESULT a56-gpu line; nothing for iOS 27).
    a56_gpu_place
    { [ -d "$STAGE/logs" ] || mkdir "$STAGE/logs"; } && own "$STAGE/logs" 0700 || die "could not make $STAGE/logs"
    name=$(kc_receipt update "${oldsha:-unknown}" "$oldbid" "$kc" "$bid") || die "could not write the receipt"
    [ -z "$GPU_LINE" ] || echo "a56 gpu: $GPU_LINE" >> "$STAGE/logs/$name.log" || die "could not write the receipt"
    [ -n "$T" ] || sync
    rm -rf "$out"
    say "@@OK finish kernel $bid (receipt logs/$name.log)"
}

do_restore_kernel() {
    [ $# -eq 1 ] && [ "$1" = kernel ] || usage "restore kernel"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    prev="$STAGE/kernel.prev"
    [ -d "$prev" ] && mine "$prev" || refuse "no previous kernel set is kept: nothing to restore"
    for f in kernel.kc kernel.kc.hashes manifest.json image.sha256 image.ids image.conf; do
        [ -f "$prev/$f" ] && [ ! -L "$prev/$f" ] && mine "$prev/$f" || refuse "the kept set lacks $f: stage the image set again"
    done
    kc=$(awk '$2 == "kernel.kc" { print $1 }' "$prev/image.sha256" 2>/dev/null | head -n 1)
    is_hex64 "$kc" || refuse "the kept set names no kernel.kc: stage the image set again"
    bid=$(awk -F= '$1 == "kernel_build_id" { print $2 }' "$prev/image.conf" 2>/dev/null | tail -n 1)
    case "$bid" in ''|-*|*[!A-Za-z0-9._-]*) bid="unknown" ;; esac
    [ "$(sha "$prev/kernel.kc")" = "$kc" ] || refuse "the kept kernel.kc does not match its list: stage the image set again"
    for f in kernel.kc.hashes manifest.json; do
        [ "$(sha "$prev/$f")" = "$(awk -v p="$f" '$2 == p { print $1 }' "$prev/image.sha256" | head -n 1)" ] ||
            refuse "the kept set's $f does not match its list: stage the image set again"
    done
    # The GPU addon and owner-trust.json as the kept set had them (gpu.kept; a set kept by an app before it
    # has none, and then both stay as they are, as before).
    gpu=0
    if [ -f "$prev/gpu.kept" ]; then
        mine "$prev/gpu.kept" || refuse "the kept set's gpu.kept is not root's: stage the image set again"
        gpu=1
        while read -r g_how g_p || [ -n "$g_how" ]; do
            case "$g_how $g_p" in
                "kept $GPU_TRUST"|"kept $GPU_ADDON")
                    g_b="$prev/${g_p##*/}"
                    [ -f "$g_b" ] && [ ! -L "$g_b" ] && mine "$g_b" || refuse "the kept set lacks ${g_p##*/}: stage the image set again"
                    [ "$(sha "$g_b")" = "$(awk -v p="$g_p" '$2 == p { print $1 }' "$prev/image.sha256" | head -n 1)" ] ||
                        refuse "the kept set's ${g_p##*/} does not match its list: stage the image set again" ;;
                "none $GPU_TRUST"|"none $GPU_ADDON")
                    [ "$(list_count "$prev/image.sha256" "$g_p")" = 0 ] || refuse "the kept set lists $g_p but did not keep it: stage the image set again" ;;
                *) refuse "the kept set's gpu.kept is not as expected: stage the image set again" ;;
            esac
        done < "$prev/gpu.kept"
    fi
    oldsha=$(awk '$2 == "kernel.kc" { print $1 }' "$STAGE/image.sha256" 2>/dev/null | head -n 1)
    oldbid=$(conf "$STAGE/image.conf" kernel_build_id 2>/dev/null)
    case "$oldbid" in ''|-*) oldbid="unknown" ;; esac
    cur="$STAGE/kernel.cur-$$"
    rm -rf "$cur" && mkdir "$cur" && own "$cur" 0700 || die "could not make $cur"
    # The live set aside, the kept one in, the lists rewritten for the kept
    # files; the set aside becomes the new fallback, so a restore is
    # itself restorable.
    for f in kernel.kc kernel.kc.hashes manifest.json; do
        mv -f "$STAGE/image/$f" "$cur/$f" || die "could not move the live $f aside"
    done
    for f in image.sha256 image.ids image.conf; do
        mv -f "$STAGE/$f" "$cur/$f" || die "could not move the live $f aside"
    done
    for f in kernel.kc kernel.kc.hashes manifest.json; do
        mv -f "$prev/$f" "$STAGE/image/$f" || die "could not put the kept $f back"
    done
    for f in image.sha256 image.ids image.conf; do
        mv -f "$prev/$f" "$STAGE/$f" || die "could not put the kept $f back"
    done
    for f in kernel.kc kernel.kc.hashes manifest.json image.sha256 image.ids image.conf; do
        mv -f "$cur/$f" "$prev/$f" || die "could not keep the fallback"
    done
    if [ $gpu = 1 ]; then
        # The live GPU files aside (recorded, so the new fallback has them too), the kept ones in.
        printf '' > "$cur/gpu.kept" || die "could not keep the fallback"
        for g_p in "$GPU_TRUST" "$GPU_ADDON"; do
            if [ -f "$STAGE/image/$g_p" ] && [ ! -L "$STAGE/image/$g_p" ]; then
                mv -f "$STAGE/image/$g_p" "$cur/${g_p##*/}" || die "could not move the live ${g_p##*/} aside"
                echo "kept $g_p" >> "$cur/gpu.kept"
            else
                echo "none $g_p" >> "$cur/gpu.kept"
            fi
        done
        while read -r g_how g_p || [ -n "$g_how" ]; do
            [ "$g_how" = kept ] || continue
            g_d="$STAGE/image/$g_p"
            { [ -d "${g_d%/*}" ] || mkdir -p "${g_d%/*}"; } && mv -f "$prev/${g_p##*/}" "$g_d" && own "$g_d" 0644 ||
                die "could not put the kept ${g_p##*/} back"
            echo "$(file_id "$g_d") $g_p" >> "$cur/ids.changes"
        done < "$prev/gpu.kept"
        for g_p in "$GPU_TRUST" "$GPU_ADDON"; do
            [ ! -f "$cur/${g_p##*/}" ] || mv -f "$cur/${g_p##*/}" "$prev/${g_p##*/}" || die "could not keep the fallback"
        done
        own "$cur/gpu.kept" 0600 && mv -f "$cur/gpu.kept" "$prev/gpu.kept" || die "could not keep the fallback"
    fi
    # The kept list's ids are those of the files before kc_backup copied them: the files now in the image are
    # the copies (other inodes), so their ids are set again (their sums were checked above).
    for f in kernel.kc kernel.kc.hashes manifest.json; do
        echo "$(file_id "$STAGE/image/$f") $f" >> "$cur/ids.changes"
    done
    ids_set "$STAGE/image.ids" "$cur/ids.changes" > "$cur/image.ids" && mv -f "$cur/image.ids" "$STAGE/image.ids" ||
        die "could not rewrite image.ids"
    rm -f "$cur/ids.changes"
    rmdir "$cur" 2>/dev/null
    name=$(kc_receipt restore "${oldsha:-unknown}" "$oldbid" "$kc" "$bid") || die "could not write the receipt"
    [ -n "$T" ] || sync
    say "@@OK restore kernel $bid (receipt logs/$name.log)"
}

require_unmounted_stage() {
    for m in "$T/proc/1/mountinfo" "$T/proc/self/mountinfo"; do
        [ -r "$m" ] || refuse "could not read $m"
        mounted=$(awk -v s="${STAGE#$T}" '$5 == s || index($5, s "/") == 1 { print "mounted"; exit }' "$m") ||
            refuse "could not read $m"
        [ -z "$mounted" ] || refuse "something is mounted in the stage: restart the phone first"
    done
}

# Tool output is data, not launcher protocol. Keep errors on one bounded line.
ikernel_reason() {
    printf '%s\n' "$1" | awk '
        /^WARNING: linker: / { next }
        /^error:|^oneios-tool phone ikernel:/ { text = "" }
        NF { gsub(/[[:cntrl:]]/, " "); text = substr(text (text ? " " : "") $0, 1, 440) }
        END { print text }
    '
}

repair_failed() {
    reason=$(ikernel_reason "$repair_log")
    printf '@@REFUSED iKernel repair (%s): %s\n' "$1" "${reason:-no answer (exit $2)}"
    exit "$EXIT_REFUSED"
}

# Keep case patterns outside command substitution for older /bin/sh parsers.
ikernel_update_progress() {
    last_step=
    while IFS= read -r line; do
        case "$line" in
            "iKernel: downloading "*) echo "@@STEP Downloading iOS 27.3 from Apple…" >&3 ;;
            *.dmg.aea:\ *%\ \(*MiB\))
                pct=${line#*: }
                pct=${pct%%%*}
                case "$pct" in ''|*[!0-9]*) continue ;; esac
                case "${line%%:*}" in
                    141-82188-100.dmg.aea) file="iOS System" ;;
                    141-81272-109.dmg.aea) file="iOS cryptex" ;;
                    *) continue ;;
                esac
                if [ "$last_step" != "$file $pct" ]; then
                    printf '@@STEP Downloading %s… %s%%\n' "$file" "$pct" >&3
                    last_step="$file $pct"
                fi ;;
            "iKernel: verifying 24C69 "*) echo "@@STEP Verifying iOS 27.3…" >&3 ;;
            "iKernel: preserving "*) echo "@@STEP Copying your iOS data…" >&3 ;;
            "iKernel: checking copied iOS data"*) echo "@@STEP Checking the copy of your iOS data…" >&3 ;;
            "iKernel: staged 24C69"*) echo "@@STEP Checking the new installation…" >&3 ;;
            *) printf '%s\n' "$line" ;;
        esac
    done
}

do_update_ikernel() {
    [ $# -eq 0 ] || usage "update-ikernel"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    require_unmounted_stage
    say "@@STEP Checking the staged runtime and image…"
    [ "$(conf_engine_read)" = ikernel ] || refuse "Select iKernel before updating native iOS."
    mine "$STAGE/runtime/bin" && runtime_bin_present bin/oneios-tool ||
        refuse "Update the OneiOS runtime first."
    tool_check
    ikernel_bins_ok
    image_check
    ib=$(conf "$STAGE/image.conf" build 2>/dev/null)
    mine "$STAGE/image" && mine "$STAGE/image.conf" && { [ "$ib" = 24B156 ] || [ "$ib" = 24C69 ]; } ||
        refuse "The iOS 27.3 update needs an iPhone18,2 24B156 or 24C69 image."

    if [ ! -e "$STAGE/ikernel-root" ]; then
        say "@@STEP Preparing iKernel from your iOS image…"
        report=$("$TOOL_BIN" phone ikernel prepare-v54 --local "$STAGE" </dev/null 2>&1) || {
            reason=$(ikernel_reason "$report")
            printf '@@REFUSED iOS update failed. %s\n' "${reason:-Check the runtime and try again.}"
            exit "$EXIT_REFUSED"
        }
    fi

    # Keep the tool's exit status through the progress pipe. Never relay raw
    # tool output as a protocol line, even on download or validation failure.
    exec 3>&1
    report=$({
        "$TOOL_BIN" phone ikernel update-v54 --local "$STAGE" </dev/null 2>&1
        printf '\nexit=%s\n' "$?"
    } | ikernel_update_progress)
    exec 3>&-
    checked=$(printf '%s\n' "$report" | sed '/^$/d' | tail -n 2)
    if [ "$checked" != "iKernel: installed 24C69
exit=0" ]; then
        reason=$(ikernel_reason "$report")
        printf '@@REFUSED iOS update failed. %s\n' "${reason:-Check the runtime and try again.}"
        exit "$EXIT_REFUSED"
    fi
    say "@@RESULT native 24C69"
    say "@@OK update-ikernel"
}

do_remove_old_ios() {
    [ $# -eq 0 ] || usage "remove-old-ios"
    stage_ok
    session_open && refuse "Return to One UI before deleting the old iOS copy."
    require_unmounted_stage
    if [ ! -e "$STAGE/ikernel-root" ] && [ ! -L "$STAGE/ikernel-root" ]; then
        old_list=$(old_ios_paths)
        if [ -z "$old_list" ]; then
            say "@@RESULT native-old-freed 0"
            say "@@OK remove-old-ios"
            return 0
        fi
        say "@@STEP Deleting leftover old iOS files…"
        old_kib=$(du -sk $old_list 2>/dev/null | awk '{ s += $1 } END { printf "%.0f", s + 0 }')
        for p in $old_list; do
            rm -rf "$p" || die "could not delete ${p##*/}"
        done
        old_bytes=$(awk -v k="$old_kib" 'BEGIN { printf "%.0f", k * 1024 }')
        say "@@RESULT native-old-freed $old_bytes"
        say "@@OK remove-old-ios"
        return 0
    fi
    mine "$STAGE/runtime/bin" && runtime_bin_present bin/oneios-tool ||
        refuse "Update the OneiOS runtime first."
    tool_check
    "$TOOL_BIN" phone ikernel old-v54 --help </dev/null >/dev/null 2>&1 ||
        refuse "Update the OneiOS runtime to delete the old iOS copy."
    say "@@STEP Checking iOS 27.3, then deleting the old copy…"
    old_log=$("$TOOL_BIN" phone ikernel old-v54 --local "$STAGE" --remove </dev/null 2>&1) || {
        reason=$(ikernel_reason "$old_log")
        printf '@@REFUSED %s\n' "${reason:-The old iOS copy was not deleted.}"
        exit "$EXIT_REFUSED"
    }
    case "$old_log" in
        *"iKernel: no old iOS copy"*) say "@@RESULT native-old-freed 0" ;;
        *)
            old_bytes=$(printf '%s\n' "$old_log" | sed -n 's/^iKernel: deleted old iOS [0-9A-Za-z]* \([0-9][0-9]*\)$/\1/p')
            is_dec "$old_bytes" || refuse "The old iOS copy was not deleted. Check the runtime and try again."
            say "@@RESULT native-old-freed $old_bytes" ;;
    esac
    say "@@OK remove-old-ios"
}

do_repair_ikernel() {
    [ $# -eq 0 ] || usage "repair-ikernel"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    require_unmounted_stage
    say "@@STEP Checking the staged runtime and image…"
    [ "$(conf_engine_read)" = ikernel ] || refuse "iKernel repair (check): select iKernel first"
    mine "$STAGE/runtime/bin" && runtime_bin_present bin/oneios-tool ||
        refuse "iKernel needs the matching runtime's bin/oneios-tool"
    tool_check
    ikernel_bins_ok
    image_check
    ib=$(conf "$STAGE/image.conf" build 2>/dev/null)
    mine "$STAGE/image" && mine "$STAGE/image.conf" && { [ "$ib" = 24B156 ] || [ "$ib" = 24C69 ]; } ||
        refuse "iKernel repair (check): this needs an iPhone18,2 24B156 or 24C69 image"

    say "@@STEP Restoring supported firmware files…"
    repair_log=$("$TOOL_BIN" phone ikernel prepare-v54 --local "$STAGE" --repair </dev/null 2>&1) ||
        repair_failed restore "$?"
    say "@@STEP Verifying the repaired iKernel files…"
    repair_log=$("$TOOL_BIN" phone ikernel prepare-v54 --local "$STAGE" --check </dev/null 2>&1) ||
        repair_failed verify "$?"
    # A successful --check can also mean "needs preparation". Only accept ready.
    checked=$(printf '%s\n' "$repair_log" | sed '/^WARNING: linker: /d')
    [ "$checked" = "iKernel root ready" ] || repair_failed verify 0
    say "@@OK repair-ikernel"
}

macos_prepare_progress() {
    while IFS= read -r pm_line; do
        case "$pm_line" in
            "iKernel: "*|"macos prepare: "*) printf '@@STEP %s\n' "$(clean_text "$pm_line")" >&3 ;;
            # The tool's own steps (download, fwprep install, job, registry, check-root): shown as they run, and kept
            # in the report for the reason of a refusal.
            "@@STEP "*)
                printf '@@STEP %s\n' "$(clean_text "${pm_line#@@STEP }")" >&3
                printf '%s\n' "$pm_line" ;;
            MACOS_PREPARE_EXIT=*) printf '%s\n' "$pm_line" ;;
            *) printf '%s\n' "$pm_line" ;;
        esac
    done
}

do_prepare_macos() {
    [ $# -eq 0 ] || [ $# -eq 1 ] || usage "prepare-macos [ipsw_path_or_url]"
    pm_arg=""
    if [ $# -eq 1 ]; then
        case "$1" in
            *..*|*[!A-Za-z0-9._:/%+-]*) usage "prepare-macos: invalid IPSW path or URL" ;;
            https://*)
                [ ${#1} -le 440 ] || usage "prepare-macos: IPSW URL is too long"
                pm_arg=$1 ;;
            /*.ipsw)
                case "$1" in *//*) usage "prepare-macos: invalid IPSW path" ;; esac
                [ ${#1} -le 310 ] || usage "prepare-macos: IPSW path is too long"
                [ -f "$1" ] && [ ! -L "$1" ] || refuse "macOS prepare: IPSW file not found at $1"
                pm_arg=$1 ;;
            *) usage "prepare-macos: expected an HTTPS URL or local .ipsw path" ;;
        esac
    fi
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    require_unmounted_stage
    say "@@STEP Checking the staged runtime…"
    mine "$STAGE/runtime/bin" && runtime_bin_present bin/oneios-tool ||
        refuse "macOS prepare needs a newer runtime (its oneios-tool has no prepare-macos)"
    tool_check
    ikernel_bins_ok
    "$TOOL_BIN" phone ikernel prepare-macos --help </dev/null >/dev/null 2>&1 ||
        refuse "macOS prepare needs a newer runtime (its oneios-tool has no prepare-macos)"
    say "@@STEP Preparing macOS root (experimental)…"
    exec 3>&1
    pm_report=$({
        if [ -n "$pm_arg" ]; then
            "$TOOL_BIN" phone ikernel prepare-macos --local "$STAGE" --ipsw "$pm_arg" </dev/null 2>&1
        else
            "$TOOL_BIN" phone ikernel prepare-macos --local "$STAGE" </dev/null 2>&1
        fi
        printf '\nMACOS_PREPARE_EXIT=%s\n' "$?"
    } | macos_prepare_progress)
    exec 3>&-
    pm_exit=$(printf '%s\n' "$pm_report" | sed -n 's/^MACOS_PREPARE_EXIT=//p' | tail -n 1)
    if [ "$pm_exit" != 0 ]; then
        pm_why=$(ikernel_reason "$(printf '%s\n' "$pm_report" | sed '/^MACOS_PREPARE_EXIT=/d')")
        refuse "macOS prepare failed. ${pm_why:-Check the runtime and try again.}"
    fi
    macos_root_ready || refuse "macOS prepare finished, but the macOS root could not be verified"
    say "@@RESULT macos-root ready"
    say "@@OK prepare-macos"
}

gunyah_prepare_progress() {
    gh_error=
    while IFS= read -r gh_line; do
        case "$gh_line" in
            "gunyah prepare: "*) printf '@@STEP %s\n' "$(clean_text "${gh_line#gunyah prepare: }")" >&3 ;;
            "gunyah prepare failed: "*) gh_error=$(clean_text "${gh_line#gunyah prepare failed: }") ;;
            "oneios-tool build gunyah: "*) gh_error=$(clean_text "${gh_line#oneios-tool build gunyah: }") ;;
            GUNYAH_PREPARE_EXIT=*) printf '%s\n' "$gh_line" ;;
        esac
    done
    printf '%s\n' "$gh_error"
}

# A setup can outlive the app that started it: it holds the setup's lock and nobody reads it any more, so a new setup
# would be refused until it ends. The app runs one job at a time, so any setup still running here is such a leftover.
gunyah_end_setup() {
    pids=$(tool_pids "build gunyah prepare")
    [ -n "$pids" ] || return 0
    say "@@STEP Stopping an earlier Gunyah setup…"
    end_tool_pids "$pids"
}

# Deletes the guest, its iOS data and what a failed setup left. The record of the last start stays (.gunyah-start: the
# session script reads it to keep a phone that reset or refused from trying again).
do_gunyah_reset() {
    [ $# -eq 0 ] || usage "gunyah-reset"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    gh_dir="$T/data/local/tmp/oneos-ios"
    gh_work="$T/data/local/tmp/.oneos-ios.prepare"
    for m in "$T/proc/1/mountinfo" "$T/proc/self/mountinfo"; do
        [ -r "$m" ] || refuse "could not read $m"
        mounted=$(awk -v a="${gh_dir#$T}" -v b="${gh_work#$T}" '
            $5 == a || $5 == b || index($5, a "/") == 1 || index($5, b "/") == 1 { print "mounted"; exit }' "$m") ||
            refuse "could not read $m"
        [ -z "$mounted" ] || refuse "something is mounted in the Gunyah guest: restart the phone first"
    done
    gunyah_end_setup
    say "@@STEP Deleting the Gunyah guest…"
    # A link is removed, never followed.
    rm -rf "$gh_work" || die "could not delete $gh_work"
    if [ -d "$gh_dir" ] && [ ! -L "$gh_dir" ]; then
        for gh_file in "$gh_dir"/* "$gh_dir"/.[!.]*; do
            case "${gh_file##*/}" in .gunyah-start) continue ;; esac
            rm -rf "$gh_file" || die "could not delete $gh_file"
        done
        rmdir "$gh_dir" 2>/dev/null
    else
        rm -f "$gh_dir" || die "could not delete $gh_dir"
    fi
    say "@@OK gunyah-reset"
}

# Something a reset would delete.
gunyah_leftovers() {
    [ -e "$T/data/local/tmp/.oneos-ios.prepare" ] && return 0
    for gh_file in "$T/data/local/tmp/oneos-ios"/*; do [ -e "$gh_file" ] && return 0; done
    return 1
}

do_gunyah_prepare() {
    [ $# -eq 0 ] || usage "gunyah-prepare"
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    require_unmounted_stage
    gunyah_kit_present || refuse "Gunyah setup needs /dev/gunyah and a runtime with the guest setup kit."
    # Before the download of several gigabytes: a phone that cannot run the guest is told now.
    case "$(gunyah_blocked)" in
        firmware) refuse "this phone's locked firmware refuses Gunyah VMs. Use Hosted XNU or iKernel." ;;
        reset) refuse "the phone restarted during its last Gunyah start. Use Hosted XNU or iKernel, or set gunyah-force=1 to try again." ;;
        refused) refuse "this phone's firmware refused the last Gunyah VM. Use Hosted XNU or iKernel, or set gunyah-force=1 to try again." ;;
    esac
    gunyah_end_setup
    say "@@STEP Verifying the staged Gunyah setup kit…"
    tool_check
    gh_kernel=kernel
    [ ! -f "$STAGE/runtime/kernel/24A446/xnu.macho.build.json" ] || gh_kernel=kernel/24A446
    for gh_input in lib/gunyah/loaders/manifest.json lib/gunyah/kernel-seed/manifest.json \
        lib/profiles/ios-27.0.1-iPhone18-2.toml "$gh_kernel/xnu.macho.build.json" \
        "$gh_kernel/gpuaddon" "$gh_kernel/gpuaddon.cdhashes"; do
        gh_file="$STAGE/runtime/$gh_input"
        gh_want=$(awk -v p="$gh_input" '$2 == p { print $1 }' "$STAGE/runtime.sha256")
        [ -f "$gh_file" ] && [ ! -L "$gh_file" ] && mine "$gh_file" &&
            is_hex64 "$gh_want" && [ "$(sha "$gh_file")" = "$gh_want" ] ||
            refuse "Gunyah setup kit changed: stage the runtime again"
    done
    # Stream bounded progress lines only. Preserve the actual tool exit status.
    exec 3>&1
    gh_report=$({
        "$TOOL_BIN" build gunyah prepare --runtime "$STAGE/runtime" </dev/null 2>&1
        printf '\nGUNYAH_PREPARE_EXIT=%s\n' "$?"
    } | gunyah_prepare_progress)
    exec 3>&-
    gh_exit=$(printf '%s\n' "$gh_report" | sed -n 's/^GUNYAH_PREPARE_EXIT=//p')
    if [ "$gh_exit" != 0 ]; then
        gh_why=$(printf '%s\n' "$gh_report" | sed '/^GUNYAH_PREPARE_EXIT=/d' | tail -n 1)
        refuse "Gunyah setup failed. ${gh_why:-Check the runtime and try again.}"
    fi
    gunyah_ready || refuse "Gunyah setup finished, but the staged guest could not be verified"
    say "@@OK gunyah-prepare"
}

do_ikernel_storage() {
    [ $# -eq 1 ] || usage "ikernel-storage show|auto|<GiB>"
    case "$1" in
        show) set -- ;;
        auto) set -- --auto ;;
        [1-9]*)
            is_dec "$1" && [ ${#1} -le 10 ] || usage "ikernel-storage show|auto|<GiB>"
            set -- --gib "$1" ;;
        *) usage "ikernel-storage show|auto|<GiB>" ;;
    esac
    stage_ok
    session_open && refuse "Return to One UI before managing iOS storage."
    require_unmounted_stage
    [ "$(conf_engine_read)" = ikernel ] || refuse "Select iKernel first."
    mine "$STAGE/runtime/bin" && runtime_bin_present bin/oneios-tool ||
        refuse "Install the latest OneiOS runtime to manage iOS storage."
    tool_check
    storage_log=$("$TOOL_BIN" phone ikernel storage --local "$STAGE" --json "$@" </dev/null 2>&1) || {
        reason=$(ikernel_reason "$storage_log")
        case "$reason" in
            *"unknown"*storage*|*"unrecognized"*storage*|*"Usage:"*|*"usage:"*|'')
                refuse "Update the OneiOS runtime to manage iOS storage." ;;
        esac
        printf '@@REFUSED %s\n' "$reason"
        exit "$EXIT_REFUSED"
    }
    # Only pass one data record to the app. Never forward tool output as root commands.
    storage_json=$(printf '%s\n' "$storage_log" | awk '
        /^WARNING: linker: / { next }
        /^\{.*\}$/ && !seen++ && length <= 490 { line = $0; next }
        { bad = 1 }
        END { if (!bad) print line }
    ')
    [ -n "$storage_json" ] || refuse "Update the OneiOS runtime to manage iOS storage."
    printf '@@RESULT storage %s\n' "$storage_json"
    say "@@OK ikernel-storage"
}

# --- iOS storage ----------------------------------------------------------------
# The active image build's kernelcache folder (kb for 24A446/20F66, kb-<BUILD> for newer builds).
active_kb_dir() {
    ib=$(conf "$STAGE/image.conf" build 2>/dev/null)
    case "$ib" in
        ''|24A446|20F66) echo "$STAGE/kb" ;;
        *) echo "$STAGE/kb-$ib" ;;
    esac
}

# Private .v54-* slots that hold a replaced native iOS copy or leftover upgrade archives (ignoring
# slots that contain only the tiny firmware/profile.toml receipt kept by old-v54).
old_ios_paths() {
    for d in "$STAGE"/.v54-*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        has_old=0
        for sub in "$d/root" "$d/disks" "$d/.removing-root" "$d/.removing-disks" "$d/.prepare"; do
            [ ! -e "$sub" ] && [ ! -L "$sub" ] || { has_old=1; break; }
        done
        if [ "$has_old" = 0 ] && [ -d "$d/firmware" ] && [ ! -L "$d/firmware" ]; then
            for fw in "$d/firmware"/*; do
                [ -e "$fw" ] || [ -L "$fw" ] || continue
                case "${fw##*/}" in profile.toml) continue ;; esac
                has_old=1
                break
            done
        fi
        [ "$has_old" = 1 ] && echo "$d"
    done
}

# The native runtime can load a complete kit directly from the stage, even after an engine change.
native_kit_present() {
    [ -d "$STAGE/sapd-kit" ] && mine "$STAGE/sapd-kit" &&
        [ -f "$STAGE/sapd-kit/sapd-ios" ] && mine "$STAGE/sapd-kit/sapd-ios" &&
        [ -s "$STAGE/sapd-kit/sapd-ios" ]
}

# The paths of one storage id, one a line. None has a space, and a link among them is removed, never followed.
#   downloads       unfinished downloads/imports, old build caches (make/, inactive kb-*), interrupted repairs
#   kernel-backup   the kernel set an update replaced (restore kernel needs it)
#   ikernel         the native iKernel root, disks and scratch (only cleanable when another engine is selected)
#   hosted-data     Hosted XNU's writable data volume (only cleanable when another engine is selected)
storage_paths() { # <id>
    case "$1" in
        downloads)
            act_kb=$(active_kb_dir)
            set -- "$STAGE"/image.new "$STAGE"/image.new.sha256 "$STAGE"/image.new.ids "$STAGE"/runtime.new \
                "$STAGE"/runtime.new.sha256 "$STAGE"/runtime.new.ids "$STAGE"/image.old-* "$STAGE"/runtime.old-* \
                "$STAGE"/make "$STAGE"/make-kernel "$STAGE"/corefetch "$STAGE"/tmp-bundle \
                "$STAGE"/.ikernel-prepare "$STAGE"/.ikernel-cryptex-repair "$STAGE"/.ikernel-launchd-repair \
                "$STAGE".trash-*
            native_kit_present || set -- "$@" "$STAGE/sapd-kit"
            for p in "$@"; do
                if [ -e "$p" ] || [ -L "$p" ]; then echo "$p"; fi
            done
            for p in "$STAGE"/kb "$STAGE"/kb-*; do
                [ -e "$p" ] || [ -L "$p" ] || continue
                [ "$p" = "$act_kb" ] || echo "$p"
            done
            return 0 ;;
        kernel-backup) set -- "$STAGE"/kernel.prev "$STAGE"/kernel.cur-* ;;
        gunyah) set -- "$T/data/local/tmp/oneos-ios" "$T/data/local/tmp/.oneos-ios.prepare" ;;
        image)
            set -- "$STAGE"/image "$(active_kb_dir)"
            if native_kit_present; then set -- "$@" "$STAGE/sapd-kit"; fi ;;
        runtime) set -- "$STAGE"/runtime ;;
        hosted-data) set -- "$STAGE"/data ;;
        ikernel) set -- "$STAGE"/ikernel-root "$STAGE"/disks "$STAGE"/ikernel-scratch "$STAGE"/.v54-exchange ;;
        remove-macos) set -- "$STAGE"/ikernel-macos-root "$STAGE"/ikernel-macos-scratch ;;
        old-ios) old_ios_paths; return 0 ;;
        *) return 0 ;;
    esac
    for p in "$@"; do
        if [ -e "$p" ] || [ -L "$p" ]; then echo "$p"; fi
    done
}

do_storage() {
    case "${1:-}" in
        show) [ $# -eq 1 ] || usage "storage show" ;;
        clean)
            shift
            [ $# -ge 1 ] || usage "storage clean <downloads|kernel-backup|ikernel|hosted-data|remove-macos>..."
            for id in "$@"; do
                case "$id" in downloads|kernel-backup|ikernel|hosted-data|remove-macos) ;; *) usage "storage clean: '$id' cannot be deleted here" ;; esac
            done
            storage_clean "$@"
            return ;;
        *) usage "storage show|clean <id>..." ;;
    esac
    say "@@STEP Measuring iOS storage…"
    # One du over everything: a file linked into two places (the Gunyah guest and make/inputs use the installed image)
    # counts once, where it comes first. What is in use comes first, so each later number is what deleting it really frees.
    known=" $(for id in image runtime hosted-data ikernel remove-macos old-ios kernel-backup downloads; do storage_paths "$id"; done | tr '\n' ' ') "
    {
        for id in image runtime hosted-data ikernel remove-macos other gunyah old-ios kernel-backup downloads; do
            if [ "$id" = other ]; then
                for p in "$STAGE"/* "$STAGE"/.[!.]*; do
                    [ -e "$p" ] || continue
                    case "$known" in *" $p "*) ;; *) echo "other $p" ;; esac
                done
            else
                storage_paths "$id" | sed "s|^|$id |"
            fi
        done
    } | {
        plan=$(cat)
        [ -n "$plan" ] || exit 0
        { printf '%s\n==\n' "$plan"; du -sk $(printf '%s\n' "$plan" | sed 's/^[^ ]* //') 2>/dev/null; } | awk '
            $0 == "==" { sizes = 1; next }
            !sizes { of[$2] = $1; if (!($1 in kb)) { kb[$1] = 0; order[++n] = $1 }; next }
            $2 in of { kb[of[$2]] += $1 }
            END { for (i = 1; i <= n; i++) printf "@@RESULT storage-item %s %.0f\n", order[i], kb[order[i]] }'
    }
    free=$(df -k "$T/data/local/tmp" 2>/dev/null | awk 'NR > 1 { v = $(NF - 2) } END { print v }')
    if is_dec "$free"; then say "@@RESULT storage-free $free"; fi
    say "@@OK storage"
}

storage_clean() {
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    require_unmounted_stage
    [ -z "$(tool_pids "")" ] || refuse "a download or build is still running: let it finish or stop it first"
    eng=$(conf_engine_read)
    for id in "$@"; do
        case "$id:$eng" in
            ikernel:ikernel) refuse "iKernel is selected: switch to Hosted XNU before deleting the iKernel installation" ;;
            hosted-data:xnu) refuse "Hosted XNU is selected: switch to iKernel before deleting Hosted XNU data" ;;
        esac
    done
    say "@@STEP Deleting old iOS files…"
    for id in "$@"; do
        for p in $(storage_paths "$id"); do
            rm -rf "$p" || die "could not delete ${p##*/}"
        done
    done
    say "@@OK storage"
}

# Older runtimes can launch iKernel without a hardware GPU. Only the verified
# runtime's preflight can confirm that it enforces the automatic profile.
confirms_auto_metal() {
    printf '%s\n' "$out" | grep -Fqx 'Automatic profile: iKernel with hardware Metal required'
}

check_auto_metal() {
    [ "$ENG_ARG" = ikernel-metal ] || return 0
    confirms_auto_metal ||
        refuse "Automatic profiles require hardware Metal. Update the OneiOS runtime and check that host-device is auto."
}

do_switch() {
    [ $# -eq 2 ] || [ $# -eq 3 ] || [ $# -eq 4 ] || usage "switch <versionCode> <ack> [hosted|takeover] [xnu|ikernel|ikernel-metal|gunyah]"
    # The Android takeover's toggle (docs/oneios.md, "Android takeover"): only takeover is passed on; hosted, or no
    # third word, passes nothing, so a session-mode= in xnuhost.conf still decides.
    SMODE=""
    case "${3:-hosted}" in hosted) ;; takeover) SMODE=takeover ;; *) usage "switch: the session mode is hosted or takeover" ;; esac
    ENG_ARG=""
    if [ $# -eq 4 ]; then
        case "$4" in
            ikernel-metal) [ "$SMODE" = takeover ] || refuse "an automatic profile needs takeover"; ENG_ARG=$4 ;;
            xnu|ikernel|gunyah) ENG_ARG=$4 ;;
            *) usage "switch: the engine is xnu, ikernel or gunyah" ;;
        esac
    fi
    is_dec "$1" || usage "switch versionCode '$1'"
    case "$2" in 1) ;; *) refuse "the experimental tick was not given" ;; esac
    stage_ok
    session_open && refuse "an iOS session is already running"
    ENGINE=""
    GUEST_OS=""
    # Gunyah (the app's pick, never xnuhost.conf's): the Gunyah session (OneiOS runtime/scripts/oneios_gunyah.sh) stops One UI itself, so no takeover.
    # The switch's preflight checks /dev/gunyah, the session, bin/oneios-gunyah, lib/gunyah/crosvm and the staged images.
    if [ "$ENG_ARG" = gunyah ]; then
        ENGINE=gunyah
        SMODE=""
    elif [ "$ENG_ARG" = ikernel-metal ] || [ "$ENG_ARG" = ikernel ] || { [ -z "$ENG_ARG" ] && [ "$(conf_engine_read)" = ikernel ]; }; then
        ENGINE=ikernel
        SMODE=takeover
        ikernel_bins_ok
        if [ "$(guest_os_read)" = macos ]; then
            macos_active_root_ready || refuse "macOS root is not prepared yet: prepare macOS root or select iOS"
            GUEST_OS=macos
        fi
    fi
    # (Exported only for takeover / ikernel: a hosted XNU switch runs with exactly the environment it always had.)
    [ -z "$SMODE" ] || { ONEIOS_SESSION_MODE=$SMODE; export ONEIOS_SESSION_MODE; }
    [ -z "$ENGINE" ] || { ONEIOS_ENGINE=$ENGINE; export ONEIOS_ENGINE; }
    [ -z "$GUEST_OS" ] || { ONEIOS_GUEST_OS=$GUEST_OS; export ONEIOS_GUEST_OS; }
    [ "$ENG_ARG" != ikernel-metal ] || export ONEIOS_REQUIRE_METAL=1
    sync_runtime_scripts
    for f in oneios_switch.sh oneios_return.sh; do
        [ -f "$STAGE/$f" ] && mine "$STAGE/$f" || refuse "$f is not staged: set up again"
    done
    if [ -n "$T" ]; then
        out=$(ONEIOS_TEST_ROOT="$T" sh "$STAGE/oneios_switch.sh" --check 2>&1)
        why=$(printf '%s\n' "$out" | sed -n 's/^PREFLIGHT REFUSED: //p' | head -n 1)
        [ -z "$why" ] || refuse "$why"
        check_auto_metal
        refuse "test root: every stage check passed, nothing was started"
    fi
    find_bb
    [ -n "$BB" ] || refuse "no busybox at the root manager's paths"
    for a in sh nsenter setsid; do
        "$BB" --list 2>/dev/null | grep -q -x "$a" || refuse "$BB lacks $a"
    done
    # The preflight first, here, so its refusal is the app's answer: one line,
    # and nothing was changed.
    exec 3>&1
    out=$(run_preflight env ONEIOS_APP=1 ONEIOS_ACK_EXPERIMENTAL=1 "$BB" nsenter -t 1 -m -- /system/bin/sh "$STAGE/oneios_switch.sh" --check </dev/null)
    exec 3>&-
    why=$(printf '%s\n' "$out" | sed -n 's/^PREFLIGHT REFUSED: //p' | head -n 1 | cut -c1-400)
    [ -z "$why" ] || refuse "$why"
    printf '%s\n' "$out" | grep -q '^PREFLIGHT OK$' || refuse "the preflight gave no answer: $(printf '%s\n' "$out" | tail -n 1 | cut -c1-200)"
    check_auto_metal
    # The detached process repeats preflight and may prepare V54 for several minutes.
    # Tie the read-only log view to this attempt even if two launches share a second.
    attempt="$(date +%s).$$"
    offset=0
    if [ -e "$STAGE/switch.log" ] || [ -L "$STAGE/switch.log" ]; then
        log_plain "$STAGE/switch.log" || refuse "switch.log is not a plain file"
        offset=$(stat -c %s "$STAGE/switch.log") || die "could not measure switch.log"
        is_dec "$offset" || die "invalid switch.log size"
    fi
    printf '%s\n' "=== OneOS app switch $(date '+%F %T') epoch ${attempt%.*} versionCode $1 ===" \
        "=== OneOS switch attempt $attempt ===" >>"$STAGE/switch.log" || die "could not write switch.log"
    # Out of the app's cgroup: the app dies when One UI's framework stops.
    echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    for v in $(env | sed -n 's/^\(ONEIOS_[A-Za-z0-9_]*\)=.*/\1/p'); do unset "$v"; done
    [ -z "$SMODE" ] || { ONEIOS_SESSION_MODE=$SMODE; export ONEIOS_SESSION_MODE; }
    [ -z "$ENGINE" ] || { ONEIOS_ENGINE=$ENGINE; export ONEIOS_ENGINE; }
    [ -z "$GUEST_OS" ] || { ONEIOS_GUEST_OS=$GUEST_OS; export ONEIOS_GUEST_OS; }
    [ "$ENG_ARG" != ikernel-metal ] || export ONEIOS_REQUIRE_METAL=1
    # The app's versionCode (is_dec above), for xnuhost's versions: line (OneiOS docs/booter.md 2.9b).
    ONEIOS_APP_VERSION_CODE=$1; export ONEIOS_APP_VERSION_CODE
    (
        ONEIOS_APP=1 ONEIOS_ACK_EXPERIMENTAL=1 "$BB" nsenter -t 1 -m -- "$BB" setsid /system/bin/sh "$STAGE/oneios_switch.sh" ||
            echo "!!! Switch launcher exited with status $?"
    ) </dev/null >>"$STAGE/switch.log" 2>&1 &
    say "@@RESULT switch-attempt $attempt $offset"
    say "@@OK switch"
}

do_return() {
    [ $# -eq 0 ] || usage "return"
    stage_ok
    [ -f "$STAGE/oneios_return.sh" ] && mine "$STAGE/oneios_return.sh" || refuse "oneios_return.sh is not staged"
    session_open || { say "@@OK return nothing"; return; }
    [ -z "$T" ] || refuse "test root: a session is open, nothing was started"
    find_bb
    [ -n "$BB" ] || refuse "no busybox at the root manager's paths"
    echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    "$BB" nsenter -t 1 -m -- "$BB" setsid /system/bin/sh "$STAGE/oneios_return.sh" app </dev/null >>"$STAGE/return.log" 2>&1 &
    say "@@OK return started"
}

do_remove() {
    [ $# -eq 0 ] || usage "remove"
    [ -e "$STAGE" ] || [ -L "$STAGE" ] || { say "@@OK remove nothing"; return; }
    stage_ok
    session_open && refuse "an iOS session is running: return to One UI first"
    require_unmounted_stage
    trash="$STAGE.trash-$(date +%s)"
    mv "$STAGE" "$trash" || die "could not move the stage aside"
    rm -rf "$trash" || die "could not delete $trash"
    say "@@OK remove"
}

# --- xnuhost's switches (docs/oneios.md, "UI (2026-11-25)") ------------------
# Separate mutable user/session config at $STAGE/config/xnuhost.conf (outside
# image/ and manifest.json, overriding image/xnuhost.conf and
# image/overlay/userland/xnuhost.conf, surviving image/runtime restaging and
# kernel updates; matches `oneios-tool phone conf` and xnuhost's
# /data/config/xnuhost.conf). Root keeps a working copy in $STAGE/conf (synced
# whenever the live file changes or is removed externally), runs the staged
# bin/oneios-tool conf on that copy (only the file root hashed at staging, as
# tool does), and installs changes atomically into $STAGE/config/xnuhost.conf
# (0644, dir 0700) without touching image/, manifest.json, image.sha256,
# image.ids or kernel.prev/. Every call names the staged runtime's catalog
# (--runtime, its lib/switches.json); a tool that has conf but cannot read that
# catalog checks with its own. A runtime whose tool has no conf (older than
# v0.1.33: its answer is usage, exit 2) gets the plain file: shown as it is,
# written as given, no checks. The tool keeps FILE.bak beside the copy (its
# Restore previous). Writes are refused during a session. The answer:
# @@RESULT conf tool|plain, then parts (@@RESULT part <name>, each line
# "| <text>"): catalog (load), show (the tool's conf show), text (the plain
# file), answer (the tool's answer to check, set, unset, write, restore).
CONF_REL=config/xnuhost.conf
CONF_MAX=65536
CONF_NAMES_MAX=64
CONF_LIMIT=30
# The first OneiOS runtime whose oneios-tool has switches and conf.
CONF_FIRST=0.1.33
conf_cmd() { # <out> <stdin> <op> <args...>: oneios-tool conf <op> --json [--runtime DIR] <args...>
    c_o=$1 c_i=$2 c_op=$3
    shift 3
    if [ -n "$CONF_RT" ]; then
        conf_run "$c_o" "$c_i" conf "$c_op" --json --runtime "$CONF_RT" "$@"
    else
        conf_run "$c_o" "$c_i" conf "$c_op" --json "$@"
    fi
}
conf_tool_ok() { # the staged bin/oneios-tool can run: the runtime is root's, the tool the file hashed at staging
    [ -f "$STAGE/runtime.conf" ] && mine "$STAGE/runtime.conf" && [ -d "$STAGE/runtime" ] || return 1
    [ -f "$TOOL_BIN" ] && [ ! -L "$TOOL_BIN" ] && [ -x "$TOOL_BIN" ] || return 1
    c_want=$(awk '$2 == "bin/oneios-tool" { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$c_want" ] && [ "$(sha "$TOOL_BIN")" = "$c_want" ]
}
conf_run() { # <out> <stdin> <args...>: the tool's standard output into <out>; returns its exit code
    c_out=$1 c_in=$2
    shift 2
    TMPDIR="$CONF_W" timeout "$CONF_LIMIT" "$TOOL_BIN" "$@" < "$c_in" > "$c_out" 2> "$CONF_W/err"
}
conf_err() { head -c 300 "$CONF_W/err" 2>/dev/null | tr '\n' ' '; }
conf_part() { # <name> <file>: one part of the answer
    say "@@RESULT part $1"
    awk '{ print "| " $0 }' "$2"
}
conf_take() { # <file>: stdin into <file>, CONF_MAX bytes at most
    head -c $((CONF_MAX + 1)) > "$1" || die "could not read the text"
    c_n=$(wc -c < "$1" | tr -d ' ')
    is_dec "$c_n" && [ "$c_n" -le "$CONF_MAX" ] || refuse "the text is over $CONF_MAX bytes"
}
conf_install() { # <file>: becomes $STAGE/config/xnuhost.conf atomically (no manifest/image list changes)
    CONF_CHANGED=0
    c_new=$1
    if [ ! -f "$c_new" ]; then
        [ ! -f "$CONF_LIVE" ] || die "could not read the new xnuhost.conf"
        say "@@RESULT conf unchanged"
        return 0
    fi
    c_sha=$(sha "$c_new")
    if [ -f "$CONF_LIVE" ] && [ "$c_sha" = "$(sha "$CONF_LIVE")" ]; then
        say "@@RESULT conf unchanged"
        return 0
    fi
    c_bytes=$(wc -c < "$c_new" | tr -d ' ')
    is_dec "$c_bytes" && is_hex64 "$c_sha" || die "could not read the new xnuhost.conf"
    [ ! -L "$CONF_DIR" ] || refuse "$CONF_DIR is a link"
    { [ -d "$CONF_DIR" ] || mkdir "$CONF_DIR"; } && own "$CONF_DIR" 0700 || die "could not make $CONF_DIR"
    [ ! -L "$CONF_LIVE" ] || refuse "$CONF_LIVE is a link"
    rm -f "$CONF_LIVE.part"
    cp "$c_new" "$CONF_LIVE.part" && own "$CONF_LIVE.part" 0644 && mv -f "$CONF_LIVE.part" "$CONF_LIVE" || {
        rm -f "$CONF_LIVE.part"
        die "could not put the new xnuhost.conf in place"
    }
    cp "$CONF_LIVE" "$CONF_W/xnuhost.conf" && own "$CONF_W/xnuhost.conf" 0600 || die "could not keep the copy"
    [ -n "$T" ] || sync
    SHOW_FRESH=
    CONF_CHANGED=1
    say "@@RESULT conf installed $c_sha $c_bytes"
}
conf_work() { # CONF_W: root's folder with a copy of the live file (or empty when none exists yet)
    CONF_W="$STAGE/conf"
    [ ! -L "$CONF_W" ] || refuse "$CONF_W is a link"
    if [ -f "$CONF_LIVE" ]; then
        if [ -d "$CONF_W" ] && mine "$CONF_W" && [ -f "$CONF_W/xnuhost.conf" ] &&
            [ "$(sha "$CONF_W/xnuhost.conf")" = "$(sha "$CONF_LIVE")" ]; then
            return 0
        fi
        rm -rf "$CONF_W" && mkdir "$CONF_W" && own "$CONF_W" 0700 || die "could not make $CONF_W"
        cp "$CONF_LIVE" "$CONF_W/xnuhost.conf" && own "$CONF_W/xnuhost.conf" 0600 || die "could not copy xnuhost.conf"
    else
        if [ -d "$CONF_W" ] && mine "$CONF_W" && [ ! -f "$CONF_W/xnuhost.conf" ]; then
            return 0
        fi
        rm -rf "$CONF_W" && mkdir "$CONF_W" && own "$CONF_W" 0700 || die "could not make $CONF_W"
    fi
}
conf_show_part() { # the file now: the tool's conf show (again after a change), or the plain text
    if [ "$CONF_MODE" = tool ]; then
        if [ -z "$SHOW_FRESH" ]; then
            conf_cmd "$CONF_W/show.json" /dev/null show "$CONF_W/xnuhost.conf"
            c_rc=$?
            [ $c_rc -le 1 ] || die "oneios-tool conf show failed (exit $c_rc): $(conf_err)"
        fi
        conf_part show "$CONF_W/show.json"
    elif [ -f "$CONF_LIVE" ]; then
        conf_part text "$CONF_LIVE"
    else
        say "@@RESULT part text"
    fi
}
conf_answer() { # <rc> <op>: the tool's answer to a change; 0 puts the copy in, a refusal leaves everything as it was
    a_rc=$1 a_err=$(conf_err)
    [ "$a_rc" -le 2 ] || die "oneios-tool conf $2 failed (exit $a_rc): $a_err"
    conf_part answer "$CONF_W/answer.json"
    if [ "$a_rc" = 0 ]; then
        conf_install "$CONF_W/xnuhost.conf"
        conf_show_part
        return 0
    fi
    if [ -f "$CONF_LIVE" ]; then
        cp "$CONF_LIVE" "$CONF_W/xnuhost.conf" && own "$CONF_W/xnuhost.conf" 0600 || die "could not copy xnuhost.conf"
    else
        rm -f "$CONF_W/xnuhost.conf"
    fi
    SHOW_FRESH=
    conf_show_part
    [ "$a_rc" = 1 ] && refuse "oneios-tool refused conf $2 (its answer above)"
    refuse "oneios-tool: usage: conf $2: $a_err"
}
do_conf() {
    [ $# -eq 1 ] || usage "conf <load|show|check|set|unset|write|write-force|restore|engine>"
    op=$1
    case "$op" in
        load|show|check|set|unset|write|write-force|restore|engine) ;;
        *) usage "conf: '$op' is not load, show, check, set, unset, write, write-force, restore or engine" ;;
    esac
    stage_ok
    CONF_DIR="$STAGE/config"
    CONF_LIVE="$STAGE/$CONF_REL"
    [ ! -L "$CONF_DIR" ] || refuse "$CONF_DIR is a link"
    if [ -e "$CONF_DIR" ]; then
        [ -d "$CONF_DIR" ] && mine "$CONF_DIR" || refuse "$CONF_DIR is not root's"
    fi
    [ ! -L "$CONF_LIVE" ] || refuse "$CONF_LIVE is a link"
    if [ -e "$CONF_LIVE" ]; then
        [ -f "$CONF_LIVE" ] && mine "$CONF_LIVE" || refuse "$CONF_LIVE is not root's"
    fi
    case "$op" in load|show|check) ;; *) session_open && refuse "an iOS session is running: return to One UI first" ;; esac
    conf_work
    CONF_MODE=plain SHOW_FRESH= CONF_RT="$STAGE/runtime"
    if conf_tool_ok; then
        conf_cmd "$CONF_W/show.json" /dev/null show "$CONF_W/xnuhost.conf"
        c_rc=$?
        if [ $c_rc = 1 ]; then
            # The runtime's catalog could not be read: the tool's own one.
            CONF_RT=
            conf_cmd "$CONF_W/show.json" /dev/null show "$CONF_W/xnuhost.conf"
            c_rc=$?
        fi
        case $c_rc in
            0) CONF_MODE=tool SHOW_FRESH=1 ;;
            1|2) ;;
            *) die "oneios-tool conf show failed (exit $c_rc): $(conf_err)" ;;
        esac
    fi
    say "@@RESULT conf $CONF_MODE"
    case "$op" in
        load)
            if [ "$CONF_MODE" = tool ] && conf_run "$CONF_W/catalog.json" /dev/null switches --json --runtime "$STAGE/runtime"; then
                conf_part catalog "$CONF_W/catalog.json"
            else
                say "@@RESULT catalog none"
            fi
            conf_show_part ;;
        show) conf_show_part ;;
        check)
            [ "$CONF_MODE" = tool ] || refuse "this runtime's oneios-tool cannot check xnuhost.conf: get the runtime (v$CONF_FIRST or newer)"
            conf_take "$CONF_W/check.conf"
            conf_cmd "$CONF_W/answer.json" /dev/null check "$CONF_W/check.conf"
            c_rc=$?
            [ $c_rc -le 1 ] || die "oneios-tool conf check failed (exit $c_rc): $(conf_err)"
            conf_part answer "$CONF_W/answer.json" ;;
        set|unset)
            [ "$CONF_MODE" = tool ] || refuse "this runtime's oneios-tool cannot change switches: get the runtime (v$CONF_FIRST or newer)"
            conf_take "$CONF_W/in"
            set --
            c_n=0
            while IFS= read -r c_l || [ -n "$c_l" ]; do
                [ -n "$c_l" ] || continue
                c_n=$((c_n + 1))
                [ $c_n -le $CONF_NAMES_MAX ] || refuse "conf $op: more than $CONF_NAMES_MAX switches at once"
                c_k=${c_l%%=*}
                case "$c_k" in ''|[!A-Za-z0-9]*|*[!A-Za-z0-9._-]*) refuse "conf $op: '$c_k' is not a switch name" ;; esac
                [ ${#c_k} -le 64 ] || refuse "conf $op: '$c_k' is not a switch name"
                if [ "$op" = unset ]; then
                    [ "$c_l" = "$c_k" ] || refuse "conf unset takes names, one a line"
                else
                    [ "$c_l" != "$c_k" ] || refuse "conf set takes NAME=VALUE, one a line"
                fi
                set -- "$@" "$c_l"
            done < "$CONF_W/in"
            [ $# -gt 0 ] || refuse "conf $op: no switch named"
            conf_cmd "$CONF_W/answer.json" /dev/null "$op" "$CONF_W/xnuhost.conf" "$@"
            conf_answer $? "$op" ;;
        write|write-force)
            conf_take "$CONF_W/in"
            if [ "$CONF_MODE" = tool ]; then
                if [ "$op" = write-force ]; then
                    conf_cmd "$CONF_W/answer.json" "$CONF_W/in" write --force "$CONF_W/xnuhost.conf"
                else
                    conf_cmd "$CONF_W/answer.json" "$CONF_W/in" write "$CONF_W/xnuhost.conf"
                fi
                conf_answer $? "$op"
            else
                # The plain file: the one before kept for Restore previous.
                if [ -f "$CONF_LIVE" ]; then
                    cp "$CONF_LIVE" "$CONF_W/plain.new-prev" || die "could not keep the file before"
                else
                    true > "$CONF_W/plain.new-prev" || die "could not keep the file before"
                fi
                conf_install "$CONF_W/in"
                mv -f "$CONF_W/plain.new-prev" "$CONF_W/plain.prev" || die "could not keep the file before"
                conf_show_part
            fi ;;
        restore)
            if [ "$CONF_MODE" = tool ]; then
                conf_cmd "$CONF_W/answer.json" /dev/null restore "$CONF_W/xnuhost.conf"
                conf_answer $? "$op"
            else
                [ -f "$CONF_W/plain.prev" ] || refuse "no earlier xnuhost.conf is kept: nothing to restore"
                if [ -f "$CONF_LIVE" ]; then
                    cp "$CONF_LIVE" "$CONF_W/plain.new-prev" || die "could not keep the file before"
                else
                    true > "$CONF_W/plain.new-prev" || die "could not keep the file before"
                fi
                conf_install "$CONF_W/plain.prev"
                mv -f "$CONF_W/plain.new-prev" "$CONF_W/plain.prev" || die "could not keep the file before"
                conf_show_part
            fi ;;
        engine)
            conf_take "$CONF_W/in"
            c_eng=$(tr -d '\r' < "$CONF_W/in" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//' | grep -v '^$')
            case "$c_eng" in
                xnu|ikernel) ;;
                *) refuse "engine '$c_eng' is not xnu or ikernel" ;;
            esac
            if [ "$c_eng" = ikernel ]; then
                ikernel_bins_ok
            fi
            if [ -f "$CONF_LIVE" ]; then
                cp "$CONF_LIVE" "$CONF_W/engine.prev" || die "could not keep the file before"
            else
                true > "$CONF_W/engine.prev" || die "could not keep the file before"
            fi
            awk -v mode="$c_eng" '
                {
                    line = $0
                    sub(/\r$/, "", line)
                    t = line
                    sub(/^[ \t]+/, "", t)
                    if (t != "" && substr(t, 1, 1) != "#") {
                        eq = index(t, "=")
                        if (eq > 1) {
                            k = substr(t, 1, eq - 1)
                            sub(/[ \t]+$/, "", k)
                            if (k == "engine") next
                            if (mode == "ikernel" && (k == "session-mode" || k == "ram" || k == "ram-percent" || k == "ram-session-reserve" || k == "ram-giveback")) next
                        }
                    }
                    lines[++n] = line
                }
                END {
                    while (n > 0 && lines[n] == "") n--
                    for (i = 1; i <= n; i++) print lines[i]
                }
            ' "$CONF_W/engine.prev" > "$CONF_W/engine.new" || die "could not rewrite xnuhost.conf"
            if [ "$c_eng" = ikernel ]; then
                printf 'engine=ikernel\nsession-mode=takeover\n' >> "$CONF_W/engine.new" || die "could not write engine=ikernel"
            else
                # An explicit Hosted XNU pick: with no engine= the switch picks iKernel (OneiOS #529).
                printf 'engine=xnu\n' >> "$CONF_W/engine.new" || die "could not write engine=xnu"
            fi
            if [ ! -f "$CONF_LIVE" ] && [ ! -s "$CONF_W/engine.new" ]; then
                say "@@RESULT conf unchanged"
            else
                conf_install "$CONF_W/engine.new"
                if [ "$CONF_CHANGED" = 1 ]; then
                    if [ "$CONF_MODE" = tool ]; then
                        mv -f "$CONF_W/engine.prev" "$CONF_W/xnuhost.conf.bak" && own "$CONF_W/xnuhost.conf.bak" 0600 || die "could not keep the file before"
                    else
                        mv -f "$CONF_W/engine.prev" "$CONF_W/plain.prev" && own "$CONF_W/plain.prev" 0600 || die "could not keep the file before"
                    fi
                fi
            fi
            rm -f "$CONF_W/engine.prev" "$CONF_W/engine.new"
            say "@@RESULT engine $c_eng"
            conf_show_part ;;
    esac
    say "@@OK conf $op"
}

# --- Hardware checks ----------------------------------------------------------
# OneiOS's phone tools (its runtime's bin/), each alone, as root, beside a
# running One UI. Nothing here stops or starts a service, a session or a
# process of One UI's; the tools' own READMEs in OneiOS say what each touches.
# The table is the same as OneiosChecks.ALL in the app (a test compares them).
CHECKS="$STAGE/checks"
check_cmd() { # <id>: TOOL (a file of the runtime's bin/), ARGS, LIMIT in seconds
    R="$STAGE/runtime/bin"
    case "$1" in
        cpu) TOOL=bridgectl ARGS="cpu" LIMIT=15 ;;
        gpu) TOOL=gpuctl ARGS="" LIMIT=120 ;;
        display) TOOL=displayctl ARGS="test" LIMIT=30 ;;
        haptic) TOOL=bridgectl ARGS="haptic 200 1000" LIMIT=10 ;;
        haptic-pattern) TOOL=bridgectl ARGS="haptic-pattern" LIMIT=15 ;;
        audio) TOOL=bridgectl ARGS="audio $R/oneios-audio" LIMIT=20 ;;
        bt) TOOL=bridgectl ARGS="bt" LIMIT=45 ;;
        brightness) TOOL=brightctl ARGS="info" LIMIT=10 ;;
        levels) TOOL=brightctl ARGS="levels" LIMIT=30 ;;
        als) TOOL=brightctl ARGS="als 10" LIMIT=25 ;;
        camera-list) TOOL=camctl ARGS="--backend ndk list" LIMIT=30 ;;
        camera) TOOL=camctl ARGS="--backend ndk --camera wide --frames 90 --out $CHECKS/camera.png capture" LIMIT=45 ;;
        camera-hal-list) TOOL=camctl ARGS="--backend hal list" LIMIT=30 ;;
        camera-hal) TOOL=camctl ARGS="-v --backend hal --camera wide --frames 90 --out $CHECKS/camera-hal.png capture" LIMIT=45 ;;
        *) usage "check: '$1' is not a hardware check" ;;
    esac
}
# Is <pid> still the tool this check started (not another process that got its number)?
check_is_tool() { cat "/proc/$1/cmdline" 2>/dev/null | grep -q -F "$STAGE/runtime/bin/$TOOL"; }
# What a check may change, read before its tool runs.
check_save() { # <id>
    true > "$CHECKS/saved.backlight"
    true > "$CHECKS/saved.als"
    case "$1" in
        levels)
            for d in "$T"/sys/class/backlight/*; do
                [ -r "$d/brightness" ] && echo "${d##*/} $(cat "$d/brightness")"
            done > "$CHECKS/saved.backlight" ;;
    esac
    case "$1" in
        brightness|levels|als)
            for d in "$T"/sys/class/input/event*; do
                [ "$(cat "$d/device/name" 2>/dev/null)" = als_rear ] && [ -r "$d/device/enable" ] && echo "${d##*/} $(cat "$d/device/enable")"
            done > "$CHECKS/saved.als" ;;
    esac
}
# The put-back step, for a tool that was ended before it could do its own: the
# tool and its helpers are gone, the backlight has the level and the light
# sensor the enable value read before the tool ran, the display test's layer
# and folder are removed.
check_restore() { # <id>
    if [ -z "$T" ]; then
        pkill -9 -f "$STAGE/runtime/bin/$TOOL" 2>/dev/null
        case "$1" in
            display) pkill -f OneiOSDisplay 2>/dev/null; pkill -9 -f "$STAGE/runtime/bin/oneios-display" 2>/dev/null ;;
            audio) pkill -9 -f "$STAGE/runtime/bin/oneios-audio" 2>/dev/null ;;
            camera*) pkill -9 -f "$STAGE/runtime/bin/oneios-camera" 2>/dev/null ;;
        esac
    fi
    # displayctl's own folder (its socket), left by a killed display test.
    for d in "$CHECKS"/displayctl.??????; do
        [ -d "$d" ] && [ ! -L "$d" ] && unlink "$d/display.sock" 2>/dev/null
        [ -d "$d" ] && [ ! -L "$d" ] && rmdir "$d" 2>/dev/null
    done
    if [ -f "$CHECKS/saved.backlight" ] && [ ! -L "$CHECKS/saved.backlight" ]; then
        while read -r name value; do
            case "$name" in ''|*[!A-Za-z0-9._-]*) continue ;; esac
            is_dec "$value" || continue
            n="$T/sys/class/backlight/$name/brightness"
            [ -w "$n" ] && echo "$value" > "$n" && say "@@INFO put back: backlight $name $value"
        done < "$CHECKS/saved.backlight"
    fi
    if [ -f "$CHECKS/saved.als" ] && [ ! -L "$CHECKS/saved.als" ]; then
        while read -r name value; do
            case "$name" in event[0-9]*) ;; *) continue ;; esac
            case "$name" in *[!a-z0-9]*) continue ;; esac
            case "$value" in 0|1) ;; *) continue ;; esac
            n="$T/sys/class/input/$name/device/enable"
            [ -w "$n" ] && echo "$value" > "$n" && say "@@INFO put back: light sensor $name enable $value"
        done < "$CHECKS/saved.als"
    fi
    true > "$CHECKS/saved.backlight"
    true > "$CHECKS/saved.als"
    [ ! -e "$CHECKS/timeout" ] || unlink "$CHECKS/timeout"
}
checks_dir() {
    [ ! -L "$CHECKS" ] || refuse "$CHECKS is a link"
    [ -d "$CHECKS" ] || mkdir "$CHECKS" || die "could not make $CHECKS"
    own "$CHECKS" 0700 || die "could not make $CHECKS root's"
}

do_check() {
    [ $# -eq 1 ] || usage "check <id>"
    id=$1
    check_cmd "$id"
    stage_ok
    session_open && refuse "an iOS session is running: the hardware checks only run beside One UI"
    [ -f "$STAGE/runtime.conf" ] && mine "$STAGE/runtime.conf" && [ -d "$STAGE/runtime" ] || refuse "no OneiOS runtime is staged: the checks are its tools"
    [ -n "$T" ] || [ "$(getprop sys.boot_completed 2>/dev/null)" = 1 ] || refuse "One UI is not fully up"
    bin="$STAGE/runtime/bin/$TOOL"
    if [ ! -f "$bin" ] || [ -L "$bin" ] || [ ! -x "$bin" ]; then
        say "@@RESULT check $id missing $TOOL"
        say "@@OK check $id"
        return
    fi
    # Only the file root hashed when the runtime was staged.
    want=$(awk -v p="bin/$TOOL" '$2 == p { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$want" ] && [ "$(sha "$bin")" = "$want" ] || refuse "bin/$TOOL is not the file that was staged: stage the runtime again"
    checks_dir
    limit=$LIMIT
    if [ -n "$T" ] && is_dec "${ONEIOS_CHECK_LIMIT:-x}"; then limit=$ONEIOS_CHECK_LIMIT; fi
    log="$CHECKS/$id.log"
    true > "$log"
    [ ! -e "$CHECKS/timeout" ] || unlink "$CHECKS/timeout"
    [ ! -e "$CHECKS/$id.png" ] || unlink "$CHECKS/$id.png"
    check_save "$id"
    # The tool, with nothing on its stdin and its temporary files in the stage.
    TMPDIR="$CHECKS" "$bin" $ARGS > "$log" 2>&1 < /dev/null &
    pid=$!
    # The time limit: SIGTERM (the tools put back what they changed on it), 2 s, SIGKILL.
    (
        sleep "$limit"
        check_is_tool "$pid" || exit 0
        true > "$CHECKS/timeout"
        kill -TERM "$pid" 2>/dev/null
        sleep 2
        check_is_tool "$pid" && kill -KILL "$pid" 2>/dev/null
    ) < /dev/null > /dev/null 2>&1 &
    dog=$!
    # The tool's lines as they come, so the app shows them while it runs (a GPU check takes up to two minutes):
    # once a second, whole lines only, each "| "-prefixed and cut at 2000 characters, at most 20000 of them. The
    # loop ends with the tool (a zombie's cmdline is empty, so check_is_tool fails); the rest after the wait.
    sent=0
    check_flush() { # [all]: the log's lines after the first $sent; with all, the last one without its newline too
        n=$(wc -l < "$log" 2>/dev/null)
        [ "$1" = all ] && n=$((n + 1))
        [ "$n" -gt "$sent" ] 2>/dev/null || return 0
        [ "$sent" -ge 20000 ] || sed -n "$((sent + 1)),${n}p" "$log" | head -n $((20000 - sent)) | cut -c1-2000 | sed 's/^/| /'
        sent=$n
    }
    while check_is_tool "$pid"; do
        sleep 1
        check_flush
    done
    wait "$pid"
    rc=$?
    kill "$dog" 2>/dev/null
    timed=0
    [ ! -e "$CHECKS/timeout" ] || timed=1
    check_flush all
    if [ $timed = 1 ]; then
        check_restore "$id"
        say "@@RESULT check $id timeout $limit"
    else
        say "@@RESULT check $id exit $rc"
    fi
    # When the staged runtime carries oneios-tool, ask it to classify the tool's output so tool-specific
    # stdout parsing stays in OneiOS rather than duplicated in OneOS.
    tool="$STAGE/runtime/bin/oneios-tool"
    if [ -f "$tool" ] && [ ! -L "$tool" ] && [ -x "$tool" ]; then
        twant=$(awk '$2 == "bin/oneios-tool" { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
        if [ -n "$twant" ] && [ "$(sha "$tool")" = "$twant" ]; then
            if [ $timed = 1 ]; then
                cflag="--timeout $limit"
            else
                cflag="--exit $rc"
            fi
            v_out=
            v_line=
            v_hint=
            while IFS= read -r kv; do
                case "$kv" in
                    outcome=*) v_out=${kv#outcome=} ;;
                    line=*) v_line=${kv#line=} ;;
                    hint=*) v_hint=${kv#hint=} ;;
                esac
            done <<EOF
$("$tool" checks classify "$id" $cflag --kv < "$log" 2>/dev/null)
EOF
            case "$v_out" in
                pass|fail|skipped)
                    [ -n "$v_line" ] && say "@@RESULT verdict $id $v_out $v_line"
                    [ -n "$v_hint" ] && say "@@RESULT hint $id $v_hint"
                    ;;
            esac
        fi
    fi
    say "@@OK check $id"
}

do_uncheck() {
    [ $# -eq 1 ] || usage "uncheck <id>"
    check_cmd "$1"
    stage_ok
    session_open && refuse "an iOS session is running"
    [ -d "$CHECKS" ] && [ ! -L "$CHECKS" ] && mine "$CHECKS" || { say "@@OK uncheck nothing"; return; }
    check_restore "$1"
    say "@@OK uncheck $1"
}

do_checkfile() {
    [ $# -eq 1 ] || usage "checkfile <id>"
    case "$1" in camera|camera-hal) ;; *) usage "checkfile: '$1' has no picture" ;; esac
    stage_ok
    f="$CHECKS/$1.png"
    [ -d "$CHECKS" ] && [ ! -L "$CHECKS" ] && mine "$CHECKS" && [ -f "$f" ] && [ ! -L "$f" ] || refuse "the check left no picture"
    size=$(stat -c %s "$f" 2>/dev/null)
    is_dec "$size" && [ "$size" -ge 1 ] && [ "$size" -le 8388608 ] || refuse "the picture is empty or larger than 8 MiB"
    say "@@RESULT file $1 $size $(sha "$f")"
    base64 "$f" | sed 's/^/| /'
    say "@@OK checkfile $1"
}

# --- oneios-tool --------------------------------------------------------------
# OneiOS's Rust tools (its tools/oneios-tool, README "serve") from the staged
# runtime, for one flow of the app (docs/oneios.md, "oneios-tool in the app").
# Only the file root hashed when the runtime was staged runs; at nice 10, never
# realtime; its temporary files in $STAGE/tool. It takes the app's pipe as its
# stdin and stdout (exec: no shell stays between them), reads one request a
# line, and ends when the app closes the pipe or after its idle time; it leaves
# no process behind. `tool work` is refused during a session; `tool read` is
# not (the logs, the CPU), and the tool itself then refuses its heavy requests
# (`session`). Requests write only under the stage (the tool's --stage). `untool`
# ends what is left when the app could not end it (the app's own backstop, as
# `uncheck` is for the checks). What each request may write is in its README.
TOOL_BIN="$STAGE/runtime/bin/oneios-tool"
tool_pids() { # tool_pids COMMAND: the processes of the staged bin/oneios-tool COMMAND (by their command line) and theirs
    # One grep over every command line (a fork per process would take seconds on the phone). The arguments are
    # NUL-separated there, so the match is the path; a process is the tool's when its command line also says COMMAND.
    found=
    for f in $(grep -l -F -- "$TOOL_BIN" /proc/[0-9]*/cmdline 2>/dev/null); do
        p=${f#/proc/}
        p=${p%/cmdline}
        [ "$p" = "$$" ] && continue
        { tr '\0' ' ' < "$f"; } 2>/dev/null | grep -q -F "$TOOL_BIN $1" && found="$found $p"
    done
    [ -n "$found" ] || return 0
    # Their children, four levels down (the parent is field 4 of /proc/PID/stat; a name with spaces sits in (...)).
    all="$found "
    for level in 1 2 3 4; do
        for s in /proc/[0-9]*/stat; do
            { read -r l < "$s"; } 2>/dev/null || continue
            pid=${l%% *}
            rest=${l##*) }
            ppid=${rest#* }
            ppid=${ppid%% *}
            case "$all" in *" $pid "*) ;; *" $ppid "*) all="$all$pid " ;; esac
        done
    done
    echo $all
}

do_tool() {
    [ $# -eq 1 ] || usage "tool <work|read>"
    case "$1" in work|read) ;; *) usage "tool: '$1' is not work or read" ;; esac
    stage_ok
    if [ "$1" = work ]; then
        session_open && refuse "an iOS session is running: return to One UI first"
    fi
    [ -f "$STAGE/runtime.conf" ] && mine "$STAGE/runtime.conf" && [ -d "$STAGE/runtime" ] ||
        refuse "no OneiOS runtime is staged: oneios-tool comes with it"
    if [ ! -f "$TOOL_BIN" ] || [ -L "$TOOL_BIN" ] || [ ! -x "$TOOL_BIN" ]; then
        refuse "this runtime has no bin/oneios-tool: get a newer runtime"
    fi
    want=$(awk '$2 == "bin/oneios-tool" { print $1 }' "$STAGE/runtime.sha256" 2>/dev/null | head -n 1)
    [ -n "$want" ] && [ "$(sha "$TOOL_BIN")" = "$want" ] || refuse "bin/oneios-tool is not the file that was staged: stage the runtime again"
    tmp="$STAGE/tool"
    [ ! -L "$tmp" ] || refuse "$tmp is a link"
    [ -d "$tmp" ] || mkdir "$tmp" || die "could not make $tmp"
    own "$tmp" 0700 || die "could not make $tmp root's"
    say "@@OK tool $1"
    TMPDIR="$tmp" exec nice -n 10 "$TOOL_BIN" serve --stage "$STAGE"
}

end_tool_pids() { # SIGTERM to these, then SIGKILL to what is left
    pids=$1
    # shellcheck disable=SC2086
    kill -TERM $pids 2>/dev/null
    # Up to 2 s for them to go (only the processes found: no second scan of /proc), then SIGKILL.
    n=0
    while [ $n -lt 20 ]; do
        left=
        for p in $pids; do [ -d "/proc/$p" ] && left="$left $p"; done
        [ -n "$left" ] || break
        sleep 0.1
        n=$((n + 1))
    done
    # shellcheck disable=SC2086
    [ -z "$left" ] || kill -KILL $left 2>/dev/null
}

do_untool() {
    [ $# -eq 0 ] || usage "untool"
    stage_ok
    pids=$(tool_pids serve)
    [ -n "$pids" ] || { say "@@OK untool nothing"; return; }
    end_tool_pids "$pids"
    say "@@OK untool $(echo $pids | wc -w | tr -d ' ')"
}

# --- Session logs -------------------------------------------------------------
# What the last iOS sessions left behind, for the app's Session logs screen
# (docs/oneios.md). Both verbs only read: no file is made, changed or moved,
# and they answer during a session too. session/ is the guest's to write, so a
# log is read only when it is a plain file with one name in a folder that is
# no link: a link left there would otherwise hand the app a file of One UI's.
# Sizes and offsets are compared and added with awk (mksh counts in 32 bits).
LOG_CHUNK_MAX=1048576
LOG_READ_LIMIT=20
LOG_TAIL_LINES=40
log_path() { # <id>: F, that log's file
    case "$1" in
        session) F="$STAGE/session/xnuhost.log" ;;
        switch) F="$STAGE/switch.log" ;;
        return) F="$STAGE/return.log" ;;
        display) F="$STAGE/control/display.log" ;;
        feeder) F="$STAGE/control/watchdog_feeder.log" ;;
        gunyah-session) F="$T/data/local/tmp/oneos-ios/logs/kms-session.log" ;;
        gunyah-crosvm) F="$T/data/local/tmp/oneos-ios/logs/crosvm.log" ;;
        gunyah-console) F="$T/data/local/tmp/oneos-ios/logs/console.log" ;;
        gunyah-bridge) F="$T/data/local/tmp/oneos-ios/logs/hw-bridge.log" ;;
        xnuhost-[0-9]*)
            is_dec "${1#xnuhost-}" || usage "'$1' is not a session log"
            F="$STAGE/logs/$1.log" ;;
        update-[0-9]*)
            rest=${1#update-}
            case "$rest" in
                *-*) is_dec "${rest%-*}" && is_dec "${rest#*-}" || usage "'$1' is not an update receipt" ;;
                *) is_dec "$rest" || usage "'$1' is not an update receipt" ;;
            esac
            F="$STAGE/logs/$1.log" ;;
        *) usage "'$1' is not a session log" ;;
    esac
}
log_plain() { # <file>
    [ -d "${1%/*}" ] && [ ! -L "${1%/*}" ] && [ -f "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %h "$1" 2>/dev/null)" = 1 ]
}
num_le() { awk -v a="$1" -v b="$2" 'BEGIN { exit !(a + 0 <= b + 0) }'; }
log_row() { # <id>: its size, the time of its last write, its last lines
    log_path "$1"
    log_plain "$F" || return 0
    size=$(stat -c %s "$F" 2>/dev/null)
    mtime=$(stat -c %Y "$F" 2>/dev/null)
    is_dec "$size" && is_dec "$mtime" || return 0
    say "@@RESULT log $1 $size $mtime"
    # The end of the file; a first line cut by the 16 KiB is left out.
    if num_le "$size" 16384; then
        timeout "$LOG_READ_LIMIT" tail -c 16384 "$F" 2>/dev/null
    else
        timeout "$LOG_READ_LIMIT" tail -c 16384 "$F" 2>/dev/null | sed 1d
    fi | tail -n "$LOG_TAIL_LINES" | cut -c1-400 | awk -v id="$1" '{ print "| " id " " $0 }'
}

do_logs() {
    [ $# -eq 0 ] || usage "logs"
    stage_ok
    if session_open; then say "@@RESULT session open"; else say "@@RESULT session none"; fi
    log_row session
    n=0
    if [ -d "$STAGE/logs" ] && [ ! -L "$STAGE/logs" ]; then
        for id in $(ls -1 "$STAGE/logs" 2>/dev/null | sed -n 's/^\(xnuhost-[0-9][0-9]*\)\.log$/\1/p' | sort -r); do
            [ $n -lt 5 ] || break
            log_row "$id"
            n=$((n + 1))
        done
        for id in $(ls -1 "$STAGE/logs" 2>/dev/null | sed -n 's/^\(update-[0-9][0-9]*\(-[0-9][0-9]*\)\{0,1\}\)\.log$/\1/p' | sort -r | head -n 5); do
            log_row "$id"
        done
    fi
    for id in switch return display feeder; do log_row "$id"; done
    # The Gunyah session keeps its own logs: without them a report of a black screen there says nothing.
    for id in gunyah-session gunyah-crosvm gunyah-console gunyah-bridge; do log_row "$id"; done
    say "@@OK logs"
}

# Independent of the switch process and its descriptors. Only the reader
# times out. After the header the stream is log data, never reply commands.
do_switchlog() {
    [ $# -eq 1 ] && is_dec "$1" || usage "switchlog takes a byte offset"
    stage_ok
    log_path switch
    log_plain "$F" || refuse "no plain switch.log on this phone"
    size=$(stat -c %s "$F") || die "could not read switch.log"
    is_dec "$size" && num_le "$1" "$size" || refuse "switch.log changed"
    from=$(awk -v pos="$1" 'BEGIN { printf "%.0f", pos + 1 }')
    say "@@OK switchlog"
    # A block-buffered filter can hold back every line until timeout. Read
    # complete events from the follower and emit each immediately as data.
    LC_ALL=C
    duration=300
    [ -z "$T" ] || duration=3
    timeout "$duration" tail -f -c "+$from" "$F" | {
        left=$LOG_CHUNK_MAX
        while IFS= read -r record; do
            left=$((left - ${#record} - 3))
            [ "$left" -ge 0 ] || break
            printf '| %s\n' "$record" || break
        done
    }
}

do_logfile() {
    [ $# -eq 3 ] || usage "logfile takes a log, an end and a size"
    id=$1 end=$2 max=$3
    log_path "$id"
    is_dec "$end" || usage "logfile: end '$end'"
    is_dec "$max" && num_le 1 "$max" && num_le "$max" "$LOG_CHUNK_MAX" || usage "logfile: 1 to $LOG_CHUNK_MAX bytes a call"
    stage_ok
    log_plain "$F" || refuse "there is no such log on this phone"
    size=$(stat -c %s "$F" 2>/dev/null)
    is_dec "$size" || die "could not read the size of $id"
    # The bytes [start, end): end 0, or past the file, is the file's end.
    set -- $(awk -v s="$size" -v e="$end" -v m="$max" 'BEGIN {
        if (e + 0 == 0 || s + 0 < e + 0) e = s
        b = e - m; if (b < 0) b = 0
        printf "%.0f %.0f %.0f\n", b, e, e - b }')
    start=$1 end=$2 len=$3
    # Whole lines only: a chunk that does not start the file starts after its
    # first line break, and says so in its start (the next call ends there).
    skip=0
    if [ "$start" != 0 ] && [ "$len" != 0 ]; then
        from=$(awk -v a="$start" 'BEGIN { printf "%.0f", a + 1 }')
        skip=$(timeout "$LOG_READ_LIMIT" tail -c "+$from" "$F" 2>/dev/null | head -c "$len" | head -n 1 | wc -c | tr -d ' ')
        is_dec "$skip" && [ "$skip" -lt "$len" ] || skip=0
    fi
    set -- $(awk -v a="$start" -v k="$skip" -v l="$len" 'BEGIN { printf "%.0f %.0f %.0f\n", a + k, a + k + 1, l - k }')
    start=$1 from=$2 len=$3
    say "@@RESULT chunk $id $size $start $end"
    [ "$len" = 0 ] || timeout "$LOG_READ_LIMIT" tail -c "+$from" "$F" 2>/dev/null | head -c "$len" | awk '{ print "| " $0 }'
    say "@@OK logfile $id"
}

[ -n "$T" ] || [ "$(id -u)" = 0 ] || refuse "not root"
verb=${1:-}
[ $# -gt 0 ] && shift
case "$verb" in
    status) do_status "$@" ;;
    begin) do_begin "$@" ;;
    receive) do_receive "$@" ;;
    script) do_script "$@" ;;
    kbinput) do_kbinput "$@" ;;
    kbcache) do_kbcache "$@" ;;
    kbclean) do_kbclean "$@" ;;
    finish) do_finish "$@" ;;
    restore) do_restore_kernel "$@" ;;
    repair-ikernel) do_repair_ikernel "$@" ;;
    update-ikernel) do_update_ikernel "$@" ;;
    remove-old-ios) do_remove_old_ios "$@" ;;
    prepare-macos) do_prepare_macos "$@" ;;
    gunyah-prepare) do_gunyah_prepare "$@" ;;
    gunyah-reset) do_gunyah_reset "$@" ;;
    ikernel-storage) do_ikernel_storage "$@" ;;
    storage) do_storage "$@" ;;
    switch) do_switch "$@" ;;
    return) do_return "$@" ;;
    remove) do_remove "$@" ;;
    check) do_check "$@" ;;
    uncheck) do_uncheck "$@" ;;
    checkfile) do_checkfile "$@" ;;
    logs) do_logs "$@" ;;
    switchlog) do_switchlog "$@" ;;
    logfile) do_logfile "$@" ;;
    tool) do_tool "$@" ;;
    untool) do_untool "$@" ;;
    conf) do_conf "$@" ;;
    corefp-place) do_corefp_place "$@" ;;
    patches) do_patches "$@" ;;
    addon-merge) do_addon_merge "$@" ;;
    sapd-place) do_sapd_place "$@" ;;
    sapd-kit) do_sapd_kit "$@" ;;
    corefetch) do_corefetch "$@" ;;
    *) usage "oneios_root.sh status|begin|receive|script|kbinput|kbcache|kbclean|finish|restore|repair-ikernel|update-ikernel|remove-old-ios|prepare-macos|ikernel-storage|storage|gunyah-prepare|gunyah-reset|switch|return|remove|check|uncheck|checkfile|logs|switchlog|logfile|tool|untool|conf|corefp-place|patches|addon-merge|sapd-place|sapd-kit|corefetch" ;;
esac
