#!/system/bin/sh
# OneOS: the in-guest agent (12-20, docs/guest-live-spec.md). guest_prepare.sh starts it as root in init's mount
# namespace, next to the Bring apps watcher, with the stage and its busybox: $1 $STAGE, $2 $BB. It is a staged
# file (files.sha256, checked at every start like the other scripts), so a OneOS fix can change it later.
#
# Share logs from inside a running guest, with no return to One UI. The guest's OneOS app writes logs.req
# ("short", "full" or "prev") in /data/oneos_guest_agent, a folder only that app can write to (its uid once the
# guest's package list names it, as for Bring apps). Then:
# - short / full: the installed OneOS APK's own log collector runs headless (OneOSLive logs, app_process with the
#   APK that session/host_apk names, copied into the stage's root-only live folder and hashed again before every
#   run). It redacts every line before it writes it and builds oneos-logs-<session>-L<n>.zip in the stage's
#   tmp/guest_agent, which only root can enter and the guest never sees.
# - prev: the last session's zip, already redacted, copied from the OneOS app's own logs on One UI's side.
# The zip becomes the guest app's (chown, 0600) while it is still in the root-only folder, and only then is
# renamed into the app's folder, with mv -T: a link or folder the app put under that name is replaced, never
# followed (root here is One UI's root, so a write through a link would land in One UI's files). The app copies
# the zip into its own cache and shares it to the reports group.
# The guest's /data is system's (0771, no sticky bit), so any guest uid 1000 process can rename the request and
# answer folders and put a link to One UI's files in their place. Every step in them is therefore done from inside
# the folder, after pwd -P showed it is still the real one (in_dir), and nothing root-only lives there.
# Answers go to /data/oneos_bootui/agent, root's folder: agent.info (what this agent offers; the app shows Share
# logs only while it is there) and logs.status ("collecting N/M", "done <name> <bytes>", "failed: <reason>":
# names, sizes and fixed reasons only, never a log line).
# Live fixes (fix.req, docs/guest-live-spec.md 3.3-3.5 and 6; the request and answer files are listed there):
# the app downloads a signed OneOS fix and the files of it that may apply now (in-envelope, in-<sha256>), then asks
# for "plan". The installed OneOS APK checks it (OneOSLive ingest: copies into the stage's host-only live folder,
# no link followed, hashed; OneOSLive plan: the signature with the APK's own keys, its version, serial, rollout,
# profile and set, and what each changed file is in this session). "apply" checks it again and applies it here:
# each file as a bind over the one OneOS bound (in init's namespace, and in the guest's zygote and system_server
# when an app or SystemUI restart is enough) or as a rename over one of the per-start copies, every step written
# first to the journal ($STAGE/live/journal, host-only). Then one restart (apps force-stopped, SystemUI, or the
# system's own soft restart through the watcher) and a health watch; a failed watch takes the fix off again (one
# rescue soft restart for a soft fix) and marks it bad ($STAGE/live/state.json, which the OneOS app reads after the
# return so One UI's side turns it off too). "undo" takes it off. An apply the agent did not finish is rolled back
# on its way out (TERM, INT, HUP, while the system runs) or, after a kill it could not see, when it starts again.
# agent.info apply=1 only while all of this can run here; LIVE_ENGINE
# below (a guest_agent.sh fix) or ONEOS_GUEST_LIVE_FIX=0 turns it off, and so does "Use built-in files only".
#
# One request at a time, one a minute at most, 10 a session, and a collection not below 15 % battery unless
# charging. It ends itself when the guest's root filesystem is unmounted (the return), and ends a collection
# still running then. Processes are stopped by pid only: a pkill -f of a helper's name once ended the session's
# watcher too (A36 stuck in the guest, 12-07).
STAGE=$1; BB=$2
case "$STAGE" in /*) ;; *) exit 1 ;; esac
[ -d "$STAGE" ] && [ ! -L "$STAGE" ] && [ -d "$STAGE/tmp" ] || exit 1
umask 077
cd / || exit 1
GAPP=com.fahadali.oneos.guest
AGQ="$STAGE/data/oneos_guest_agent"
AGS="$STAGE/data/oneos_bootui/agent"
AGT="$STAGE/tmp/guest_agent"
LIVE="$STAGE/live"
LOG="$STAGE/guest_agent.log"
PIDF="$STAGE/tmp/guest_agent.pid"
CLIOUT="$STAGE/tmp/guest_agent.out"
CLIRC="$STAGE/tmp/guest_agent.rc"
LIVE_CLASS=com.fahadali.oneos.live.OneOSLive
# While the session runs, /data/app and /data/data in this namespace are the guest's (bridges.sh). One UI's own
# are read through the switch's read-only view of them (guest_prepare.sh, ONEOS_BRING_LIVE_VIEW), which the
# guest never sees.
OUV=/mnt/oneos_oneui
HOSTLOGS="$OUV/data/com.fahadali.oneos/files/logs"
# The reports bot takes 200 MiB (tgbot.py MAX_BYTES); 190 MiB leaves it room.
MAXZIP=199229440

say() { echo "$(date +%T) $*" >> "$LOG"; }
# Where the guest's /data really is (the stage is root's, so this cannot change under the agent), and the real
# paths its two folders must have.
SDATA=$(cd "$STAGE/data" 2>/dev/null && pwd -P)
case "$SDATA" in /*) ;; *) exit 1 ;; esac
AGQ_REAL="$SDATA/oneos_guest_agent"
AGS_REAL="$SDATA/oneos_bootui/agent"
# Runs "$@" from inside folder $1 when it really is $2, in a subshell: the work is pinned to that folder, so a
# rename and a link put in its place afterwards change nothing (relative paths only inside).
in_dir() { # <folder> <real path> <command...>
    (
        cd "$1" 2>/dev/null || exit 1
        [ "$(pwd -P)" = "$2" ] || exit 1
        shift 2
        "$@"
    )
}
alive() { grep -q " $STAGE/rootfs " /proc/mounts; }
# A process that is there and not a zombie (kill -0 also answers for a zombie).
running() {
    [ -n "$1" ] || return 1
    rs=$(sed 's/.*) //' "/proc/$1/stat" 2>/dev/null | cut -d' ' -f1)
    [ -n "$rs" ] && [ "$rs" != Z ]
}
# $1 and every process under it (its children's children too), from each process's parent in /proc/<pid>/stat.
tree() {
    cat /proc/[0-9]*/stat 2>/dev/null | awk -v root="$1" '
        { p = $1; r = $0; sub(/.*\) /, "", r); split(r, f, " "); par[p] = f[2] }
        END {
            want[root] = 1; more = 1
            while (more) { more = 0; for (p in par) if (!(p in want) && (par[p] in want)) { want[p] = 1; more = 1 } }
            for (p in want) print p
        }'
}
# Stops the collection started as $1 (a child of this agent) with everything it started: all of them are
# frozen first, so none starts another one or is left behind as an orphan, then killed. By pid only.
stop_tree() {
    running "$1" || return 0
    st_all=""
    for st_round in 1 2 3; do
        st_pids=$(tree "$1" | grep -vx "$$")
        [ -n "$st_pids" ] && kill -STOP $st_pids 2>/dev/null
        st_all="$st_all $st_pids"
    done
    kill -9 $st_all 2>/dev/null
    wait "$1" 2>/dev/null
}
# An answer for the app: written aside and renamed, so the app never reads half of one.
status_here() { printf '%s\n' "$2" > "./.$1.new" && chmod 0644 "./.$1.new" && mv -f "./.$1.new" "./$1"; }
status() { # <file> <text>
    in_dir "$AGS" "$AGS_REAL" status_here "$1" "$2"
}
# The first bytes of the app's request $1, and the request gone. It is first renamed into the root-only folder
# (a rename moves a link or a FIFO itself, never what it points to), and read only there, only when it is a
# plain file, so the app cannot swap it between the check and the read.
take_here() {
    [ -e "./$1" ] || [ -L "./$1" ] || return 1
    rm -rf "$AGT/req"
    mv "./$1" "$AGT/req" 2>/dev/null || { rm -f "./$1"; return 1; }
    tk=""
    [ -f "$AGT/req" ] && [ ! -L "$AGT/req" ] && tk=$(head -c 8 "$AGT/req" 2>/dev/null | tr -cd 'a-z')
    rm -rf "$AGT/req"
    printf '%s\n' "$tk"
}
take() { # <name>
    # Nothing there (most of the 2 s rounds): no subshell.
    [ -e "$AGQ/$1" ] || [ -L "$AGQ/$1" ] || return 1
    in_dir "$AGQ" "$AGQ_REAL" take_here "$1"
}
valid_name() { # oneos-logs-<id>.zip, the names the reports bot reads (tgbot.py: [A-Za-z0-9-]{4,40})
    case "$1" in oneos-logs-*.zip) ;; *) return 1 ;; esac
    vn=${1#oneos-logs-}; vn=${vn%.zip}
    case "$vn" in ''|*[!A-Za-z0-9-]*) return 1 ;; esac
    [ ${#vn} -le 40 ]
}
size_ok() { awk -v s="$1" -v m="$MAXZIP" 'BEGIN { exit !(s ~ /^[0-9]+$/ && s + 0 > 0 && s + 0 <= m) }'; }
battery_ok() {
    bt=/sys/class/power_supply/battery
    bcap=$(cat "$bt/capacity" 2>/dev/null); bst=$(cat "$bt/status" 2>/dev/null)
    case "$bcap" in ''|*[!0-9]*) return 0 ;; esac
    [ "$bcap" -ge 15 ] || [ "$bst" = Charging ] || [ "$bst" = Full ]
}
# At least $1 MiB free on /data, where the collection writes (the stage's data folder).
free_ok() {
    set -- "$1" $(stat -f -c '%a %S' "$STAGE/data" 2>/dev/null)
    [ $# -eq 3 ] || return 0
    awk -v m="$1" -v a="$2" -v s="$3" 'BEGIN { exit !(a * s >= m * 1048576) }'
}
save_counts() { echo "$JOBS $K $LAST_END" > "$LIVE/agent.count"; }

# An agent an earlier start left running (an in-place return and a new session) ends first, and is waited
# for, so it cannot remove this one's agent.info on its way out.
old=$(cat "$PIDF" 2>/dev/null)
ended=""
case "$old" in
    ''|*[!0-9]*) ;;
    *) if [ "$old" != $$ ] && tr '\0' ' ' < "/proc/$old/cmdline" 2>/dev/null | grep -q "guest_agent.sh"; then
           kill "$old" 2>/dev/null
           n=0; while [ $n -lt 10 ] && [ -d "/proc/$old" ]; do sleep 1; n=$((n + 1)); done
           [ -d "/proc/$old" ] && kill -9 "$old" 2>/dev/null
           ended=$old
       fi ;;
esac
echo $$ > "$PIDF"
: > "$LOG"
[ -z "$ended" ] || say "ended an earlier agent (pid $ended)"

CPID=""
OWNED=""
cleanup() {
    [ -n "$CPID" ] && stop_tree "$CPID"
    CPID=""
    rm -rf "$AGT/out" "$AGT/req" "$AGT/.mvt"
    in_dir "$AGS" "$AGS_REAL" rm -f ./agent.info
    rm -f "$CLIOUT" "$CLIRC"
    [ "$(cat "$PIDF" 2>/dev/null)" = "$$" ] && rm -f "$PIDF"
}
# Stopped (TERM, INT, HUP) while the system still runs: an apply it had begun comes off first (rollback_open below,
# once it is defined), so no half of a fix stays for the rest of the session with no watch. A stop at the return
# (the system closed) leaves the journal as it is: the OneOS app judges it from there.
on_stop() {
    trap '' TERM INT HUP
    if [ -n "$JOURNAL" ] && [ -f "$JOURNAL" ] && [ ! -L "$JOURNAL" ] && type rollback_open >/dev/null 2>&1 && alive; then
        rollback_open "the agent was stopped during the apply" "$AGT/jstate.stop"
    fi
    cleanup; say "stopped"; exit 0
}
JOURNAL=""
trap on_stop TERM INT HUP

# guest_prepare.sh made these root's: the request folder (0700 until the app's uid is known), the answers'
# folder (0755) and the work folder in the stage's tmp (0700).
for d in "$AGQ" "$AGS" "$AGT"; do
    if [ ! -d "$d" ] || [ -L "$d" ]; then say "$d is not a folder; not started"; cleanup; exit 1; fi
done
if [ "$(stat -c %u "$AGT" 2>/dev/null)" != 0 ]; then say "$AGT is not root's; not started"; cleanup; exit 1; fi
chmod 0700 "$AGT"
if ! in_dir "$AGQ" "$AGQ_REAL" true || ! in_dir "$AGS" "$AGS_REAL" true; then
    say "the request or answer folder is not where it should be; not started"; cleanup; exit 1
fi
if [ -L "$LIVE" ] || { [ -e "$LIVE" ] && [ ! -d "$LIVE" ]; }; then say "$LIVE is not a folder; not started"; cleanup; exit 1; fi
mkdir -p "$LIVE" && chown 0:0 "$LIVE" && chmod 0700 "$LIVE" || { say "could not make $LIVE; not started"; cleanup; exit 1; }
rm -rf "$AGT/out" "$AGT/req" "$AGT/.mvt"
in_dir "$AGS" "$AGS_REAL" rm -f ./agent.info ./logs.status ./fix.status ./fix.plan ./fix.live ./.agent.info.new ./.logs.status.new \
    ./.fix.status.new ./.fix.plan.new ./.fix.live.new

# The rename that hands a zip over must refuse to move it into a folder of that name, so mv -T: the phone's
# own mv, or busybox's, whichever does exactly that here.
MVBB=""
mv_ok() { # [bb]
    rm -rf "$AGT/.mvt"; mkdir "$AGT/.mvt" || return 1
    echo a > "$AGT/.mvt/a"; echo c > "$AGT/.mvt/c"; echo b > "$AGT/.mvt/b"; mkdir "$AGT/.mvt/d"
    if [ "$1" = bb ]; then "$BB" mv -T "$AGT/.mvt/a" "$AGT/.mvt/c" 2>/dev/null; "$BB" mv -T "$AGT/.mvt/b" "$AGT/.mvt/d" 2>/dev/null
    else mv -T "$AGT/.mvt/a" "$AGT/.mvt/c" 2>/dev/null; mv -T "$AGT/.mvt/b" "$AGT/.mvt/d" 2>/dev/null; fi
    mo=1
    [ ! -e "$AGT/.mvt/a" ] && [ "$(cat "$AGT/.mvt/c" 2>/dev/null)" = a ] && [ -f "$AGT/.mvt/b" ] && [ ! -e "$AGT/.mvt/d/b" ] && mo=0
    rm -rf "$AGT/.mvt"
    return $mo
}
if mv_ok; then MVBB=0
elif [ -n "$BB" ] && [ -x "$BB" ] && mv_ok bb; then MVBB=1
else say "neither mv nor busybox mv refuses a folder as the target (mv -T): Share logs off"; cleanup; exit 1
fi
mv_t() { if [ "$MVBB" = 1 ]; then "$BB" mv -T "$1" "$2"; else mv -T "$1" "$2"; fi; }

# This launch (session/current.json, the root script's).
jval() { sed -n 's/^ *"'"$1"'": *"\{0,1\}\([A-Za-z0-9._-]*\)"\{0,1\},\{0,1\} *$/\1/p' "$STAGE/session/current.json" 2>/dev/null | head -n 1; }
SID=$(jval session); VC=$(jval versionCode); SET=$(jval set); PROFILE=$(jval profile)
case "$SID" in *[!0-9a-f]*) SID="" ;; esac
[ ${#SID} -eq 16 ] || SID=""
case "$VC" in ''|*[!0-9]*) VC=0 ;; esac
case "$SET" in ''|*[!a-z0-9-]*) SET=- ;; esac
case "$PROFILE" in ''|*[!a-z0-9-]*) PROFILE=- ;; esac

# The app's fix state for this launch (session/hotfix.env, launch's 14th argument):
# 1:<s|t>:<bucket>:<highest>:<staged serial|0>:<bad csv|->:<opt-out 0|1>.
FIX=off; FIX_CH=-; FIX_STAGED=0
fs=$(head -n 1 "$STAGE/session/hotfix.env" 2>/dev/null)
case "$fs" in
    *[!0-9a-z:,-]*) ;;
    1:[st]:*)
        oifs=$IFS; IFS=:; set -f; set -- $fs; set +f; IFS=$oifs
        if [ $# -eq 7 ]; then
            case "$2" in s) FIX_CH=stable ;; t) FIX_CH=testing ;; esac
            case "$5" in ''|*[!0-9]*) ;; *) FIX_STAGED=$5 ;; esac
            [ "$7" = 0 ] && FIX=on
        fi ;;
esac

# The installed OneOS APK ("<path> <sha256>", session/host_apk, root's) the collector runs from.
HAPK=""; HSUM=""; APK=""
if [ -f "$STAGE/session/host_apk" ] && [ ! -L "$STAGE/session/host_apk" ] && [ "$(stat -c %u "$STAGE/session/host_apk" 2>/dev/null)" = 0 ]; then
    read -r HAPK HSUM < "$STAGE/session/host_apk"
fi
case "$HSUM" in *[!0-9a-f]*) HSUM="" ;; esac
[ ${#HSUM} -eq 64 ] || HAPK=""
case "$HAPK" in /data/app/*.apk) ;; *) HAPK="" ;; esac
case "$HAPK" in *[!A-Za-z0-9._~=+/-]*|*..*) HAPK="" ;; esac
# The file with exactly the hash the launch read, run from a copy in $LIVE (root's, 0700, never in the guest's
# view). Taken from One UI's read-only view only: this namespace's /data/app is the guest's while the session runs
# (system's, so the guest could put the public APK there and swap it after the hash). app_process and the
# collector open the APK again by path, so the copy is what is hashed and what they open.
HOSTAPK="$LIVE/host.apk"
apk_ok() {
    APK=""
    [ -n "$HAPK" ] || return 1
    if [ -f "$HOSTAPK" ] && [ ! -L "$HOSTAPK" ] && [ "$(sha256sum "$HOSTAPK" 2>/dev/null | cut -d' ' -f1)" = "$HSUM" ]; then
        APK=$HOSTAPK; return 0
    fi
    rm -f "$HOSTAPK" "$HOSTAPK.new"
    a="$OUV/app/${HAPK#/data/app/}"
    [ -f "$a" ] && [ ! -L "$a" ] || return 1
    cp "$a" "$HOSTAPK.new" 2>/dev/null && chmod 0600 "$HOSTAPK.new" || { rm -f "$HOSTAPK.new"; return 1; }
    if [ "$(sha256sum "$HOSTAPK.new" 2>/dev/null | cut -d' ' -f1)" = "$HSUM" ] && mv -f "$HOSTAPK.new" "$HOSTAPK"; then
        APK=$HOSTAPK; return 0
    fi
    rm -f "$HOSTAPK.new"
    return 1
}
APP_PROCESS=/system/bin/app_process64
[ -x "$APP_PROCESS" ] || APP_PROCESS=/system/bin/app_process
NICE=""; [ -x /system/bin/nice ] && NICE=/system/bin/nice
TIMEOUT=""; [ -x /system/bin/timeout ] && TIMEOUT=/system/bin/timeout
LOGS_OK=0
if [ -z "$SID" ]; then say "no session in session/current.json: Short and Everything off"
elif [ ! -x "$APP_PROCESS" ]; then say "no app_process: Short and Everything off"
elif ! apk_ok; then say "the OneOS APK of this launch is not there or changed (session/host_apk): Short and Everything off"
else LOGS_OK=1; say "collector: $LIVE_CLASS from $APK"
fi
# The newest saved zip in the OneOS app on One UI's side (LogJob keeps only the newest).
newest_prev() { ls -t "$HOSTLOGS"/oneos-logs-*.zip 2>/dev/null | head -n 1; }
PREV_OK=0
pv=$(newest_prev)
[ -n "$pv" ] && [ -f "$pv" ] && [ ! -L "$pv" ] && valid_name "${pv##*/}" && PREV_OK=1

# This session's counts (an agent started again in the same session goes on from them; $LIVE is emptied at
# every switch): requests served, collections run (the n of -L<n>, so every share is its own report), and when
# the last one ended.
JOBS=0; K=0; LAST_END=0
if [ -f "$LIVE/agent.count" ] && [ ! -L "$LIVE/agent.count" ]; then
    read -r c1 c2 c3 < "$LIVE/agent.count"
    case "$c1:$c2:$c3" in *[!0-9:]*|:*|*::*|*:) ;; *) JOBS=$c1; K=$c2; LAST_END=$c3 ;; esac
fi

info_lines() {
    echo "v=1"
    echo "sid=${SID:--}"
    echo "vc=$VC"
    echo "set=$SET"
    echo "profile=$PROFILE"
    echo "channel=$FIX_CH"
    echo "staged=$FIX_STAGED"
    echo "live=${ACTIVE:-0}"
    echo "logs=$LOGS_OK"
    echo "prev=$PREV_OK"
    echo "fix=$FIX"
    echo "apply=${APPLY_OK:-0}"
    if soft_ok; then echo "soft=1"; else echo "soft=0"; fi
}
# Only once the requests folder is the app's: before, it could not write a request (agent.info is the app's sign).
write_info() { [ -n "$OWNED" ] || return 0; in_dir "$AGS" "$AGS_REAL" status_here agent.info "$(info_lines)"; }

# The request folder to the app's uid $1, from inside it (chown and chmod by path would follow a link put there).
own_here() { chown "$1:$1" . && chmod 0700 .; }
# The zip $1 (in the root-only folder) to the guest app as $2: its owner first, then renamed into its folder.
# Zips handed over earlier this session go first (the app has copied them by now: a minute between shares).
hand_here() { # <zip> <name>, from inside the app's folder
    # The same SELinux label as the folder the app writes in, which it can read (best effort: it is that already).
    lbl=$(stat -c %C . 2>/dev/null)
    [ -n "$lbl" ] && chcon "$lbl" "$1" 2>/dev/null
    for o in ./oneos-logs-*.zip; do
        if [ -f "$o" ] || [ -L "$o" ]; then rm -f "$o"; fi
    done
    mv_t "$1" "./$2"
}
hand() {
    chown "$OWNED:$OWNED" "$1" && chmod 0600 "$1" || return 1
    in_dir "$AGQ" "$AGQ_REAL" hand_here "$1" "$2"
}

run_logs() { # short|full
    lm=$1
    if [ "$LOGS_OK" != 1 ] || ! apk_ok; then
        say "logs $lm: the collector cannot run here (see above, or the OneOS APK changed)"
        status logs.status "failed: logs will be collected after you go back"
        return
    fi
    if ! battery_ok; then status logs.status "failed: battery below 15 %, charge the phone first"; say "logs $lm: refused, battery low"; return; fi
    lneed=1024; [ "$lm" = full ] && lneed=2048
    if ! free_ok "$lneed"; then status logs.status "failed: not enough free space (${lneed} MB needed)"; say "logs $lm: refused, less than $lneed MiB free"; return; fi
    JOBS=$((JOBS + 1)); K=$((K + 1)); save_counts
    log -t OneOS "=== logs requested in the guest ===" 2>/dev/null
    say "logs $lm #$K: requested in the guest"
    status logs.status "collecting 0/1"
    rm -rf "$AGT/out"
    if ! mkdir "$AGT/out"; then status logs.status "failed: logs will be collected after you go back"; return; fi
    rm -f "$CLIOUT" "$CLIRC"
    (
        cd / || exit 1
        umask 077
        # ART's cache: this namespace's /data/dalvik-cache is the guest's (system's), and ART prefers an oat there
        # for an APK in a folder it cannot write, so a planted one would run as root here. A root-only one instead.
        mkdir -p "$LIVE/art/dalvik-cache" || exit 1
        export ANDROID_DATA="$LIVE/art"
        set -- "$APP_PROCESS" /system/bin "$LIVE_CLASS" logs "$lm" "$K" "$AGT/out"
        [ -n "$TIMEOUT" ] && set -- "$TIMEOUT" 900 "$@"
        [ -n "$NICE" ] && set -- "$NICE" -n 10 "$@"
        CLASSPATH="$APK" "$@"
        echo $? > "$CLIRC"
    ) </dev/null >"$CLIOUT" 2>&1 &
    CPID=$!
    lt0=$(date +%s); lshown=""
    while running "$CPID"; do
        sleep 2
        lp=$(grep '^@@P ' "$CLIOUT" 2>/dev/null | tail -n 1 | sed -n 's/^@@P[^0-9]*\([0-9]\{1,6\}\)[^0-9]\{1,3\}\([0-9]\{1,6\}\).*/\1\/\2/p')
        if [ -n "$lp" ] && [ "$lp" != "$lshown" ]; then status logs.status "collecting $lp"; lshown=$lp; fi
        # One at a time: a request made meanwhile is dropped (the app shows this one's progress).
        take logs.req >/dev/null && say "logs #$K: another request during the collection, dropped"
        if ! alive; then
            say "logs #$K: the system closed during the collection; stopped"
            stop_tree "$CPID"; CPID=""
            rm -rf "$AGT/out"
            return
        fi
        # The collector's own limit is 900 s (timeout); this one also ends what it started.
        if [ $(($(date +%s) - lt0)) -ge 960 ]; then
            say "logs #$K: still running after 16 minutes; stopped"
            stop_tree "$CPID"
            break
        fi
    done
    wait "$CPID" 2>/dev/null
    CPID=""
    LAST_END=$(date +%s); save_counts
    lrc=$(cat "$CLIRC" 2>/dev/null)
    grep '^@@' "$CLIOUT" 2>/dev/null | tail -n 6 | cut -c1-200 | sed 's/^/  collector: /' >> "$LOG"
    if [ "$lrc" != 0 ] || ! grep -q '^@@OK' "$CLIOUT" 2>/dev/null; then
        grep -v '^@@' "$CLIOUT" 2>/dev/null | tail -n 4 | cut -c1-200 | sed 's/^/  collector: /' >> "$LOG"
        say "logs $lm #$K: failed (exit ${lrc:-none}, $(($(date +%s) - lt0)) s)"
        # The collector's own size refusals are the user's to act on; any other reason stays in this log.
        case "$(grep '^@@ERR ' "$CLIOUT" 2>/dev/null | tail -n 1 | sed 's/^@@ERR [a-z]* //')" in
            "too big, use Short") status logs.status "failed: too big, use Short" ;;
            "too big") status logs.status "failed: too big, logs will be collected after you go back" ;;
            *) status logs.status "failed: logs will be collected after you go back" ;;
        esac
        rm -rf "$AGT/out" "$CLIOUT" "$CLIRC"
        return
    fi
    rm -f "$CLIOUT" "$CLIRC"
    lname="oneos-logs-$SID-L$K.zip"
    lzip="$AGT/out/$lname"
    if [ ! -f "$lzip" ] || [ -L "$lzip" ]; then
        # The collector named it: its one zip, under a name the reports bot reads.
        set -- "$AGT/out"/oneos-logs-*.zip
        lzip=""
        if [ $# -eq 1 ] && [ -f "$1" ] && [ ! -L "$1" ]; then lzip=$1; lname=${1##*/}; fi
    fi
    if [ -z "$lzip" ] || ! valid_name "$lname"; then
        say "logs $lm #$K: the collector said done but left no share zip"
        status logs.status "failed: logs will be collected after you go back"
        rm -rf "$AGT/out"
        return
    fi
    lsize=$(stat -c %s "$lzip" 2>/dev/null)
    if ! size_ok "$lsize"; then
        say "logs $lm #$K: $lname is ${lsize:-?} bytes, over 190 MiB"
        if [ "$lm" = full ]; then status logs.status "failed: too big, use Short"
        else status logs.status "failed: too big, logs will be collected after you go back"; fi
        rm -rf "$AGT/out"
        return
    fi
    if hand "$lzip" "$lname"; then
        status logs.status "done $lname $lsize"
        say "logs $lm #$K: $lname ($lsize bytes, $(($(date +%s) - lt0)) s) handed to the guest app"
    else
        say "logs $lm #$K: could not hand $lname to the guest app"
        status logs.status "failed: logs will be collected after you go back"
    fi
    rm -rf "$AGT/out"
}

run_prev() {
    pv=$(newest_prev)
    pname=${pv##*/}
    if [ -z "$pv" ] || [ ! -f "$pv" ] || [ -L "$pv" ] || ! valid_name "$pname"; then
        say "prev: no saved logs in the OneOS app"
        status logs.status "failed: no logs saved from an earlier session"
        return
    fi
    psize=$(stat -c %s "$pv" 2>/dev/null)
    if ! size_ok "$psize"; then
        say "prev: $pname is ${psize:-?} bytes, over 190 MiB"
        status logs.status "failed: too big to send from here, send it from One UI"
        return
    fi
    JOBS=$((JOBS + 1)); save_counts
    say "prev: $pname ($psize bytes) requested in the guest"
    status logs.status "collecting 0/1"
    rm -rf "$AGT/out"
    if mkdir "$AGT/out" && cp "$pv" "$AGT/out/$pname" && [ "$(stat -c %s "$AGT/out/$pname" 2>/dev/null)" = "$psize" ] &&
       hand "$AGT/out/$pname" "$pname"; then
        status logs.status "done $pname $psize"
        say "prev: $pname handed to the guest app"
    else
        say "prev: could not copy $pname to the guest app"
        status logs.status "failed: could not copy the saved logs"
    fi
    rm -rf "$AGT/out"
    LAST_END=$(date +%s); save_counts
}

request() {
    case "$1" in
        short|full|prev) ;;
        *) say "ignored a request '$1'"; return ;;
    esac
    if [ "$JOBS" -ge 10 ]; then
        status logs.status "failed: 10 shares this session already, the next after you go back"
        say "$1: refused, 10 this session"
        return
    fi
    if [ $(($(date +%s) - LAST_END)) -lt 60 ]; then
        status logs.status "failed: wait a minute between two shares"
        say "$1: refused, less than a minute after the last one"
        return
    fi
    if [ "$1" = prev ]; then run_prev; else run_logs "$1"; fi
}

# ---------------------------------------------------------------- live fixes (docs/guest-live-spec.md 3.3-3.5)
# Off here (a guest_agent.sh fix): every fix waits for the next start from One UI, and agent.info says apply=0.
LIVE_ENGINE=1
JOURNAL="$LIVE/journal"
# The checked bytes: $LFILES/<sha256> (host-only) is what init's namespace binds, and its hard link in the guest's
# /data/oneos_live (root's 0700) is what the guest's own namespaces bind: a bind's source is looked up in the
# namespace it is made in, where the stage is not visible (spec 3.4).
LFILES="$LIVE/files"
LIN="$LIVE/in"
LPLAN="$LIVE/plan"
LODEX="$LIVE/odex"
BADF="$LIVE/bad.txt"
APPF="$LIVE/applied.txt"
GLIVE="$STAGE/data/oneos_live"
GLIVE_REAL="$SDATA/oneos_live"
SREAL=$(cd "$STAGE" 2>/dev/null && pwd -P)
# The stage as mountinfo's root field shows it (a path inside /data's filesystem), so layers are found by source.
SROOT=${SREAL#/data}
SELF_NS=$(readlink "/proc/$$/ns/mnt" 2>/dev/null)
# This agent's busybox as any other namespace sees it (the return does the same).
NSBB="/proc/$$/root$BB"
GDATA=$(stat -Lc %d:%i "$STAGE/data" 2>/dev/null)
SUI=com.android.systemui
FIXJOBS=0
ACTIVE=""; ACTIVE_SCOPE=""
# The plan being applied: its serial, its own restart, and the restart this apply needs (with a fix it replaces).
SERIAL=""; PSERIAL=""; PSCOPE=""; PNLIVE=0; PNNEXT=0; SCOPE=""; WHY=""; UNDO_WANTED=0; AO_PLACED=""

jr() { echo "$*" >> "$JOURNAL"; sync; }
fix_status() { status fix.status "$1"; }
tmo() { tm_s=$1; shift; if [ -n "$TIMEOUT" ]; then "$TIMEOUT" "$tm_s" "$@"; else "$@"; fi; }
# A guest process: its /data is the stage's (fold8_coloros.sh's rule; guest_mntns holds a namespace, not a pid).
is_guest() { [ -n "$GDATA" ] && [ "$(stat -Lc %d:%i "/proc/$1/root/data" 2>/dev/null)" = "$GDATA" ]; }
gpids() { for gp in $(pidof "$1" 2>/dev/null); do is_guest "$gp" && echo "$gp"; done; }
gpid() { gpids "$1" | head -n 1; }
# A command in the guest's system_server namespace with the guest's class path (guest_start.sh's oneos_genv.sh).
G() {
    gs=$(gpid system_server)
    [ -n "$gs" ] || return 1
    tmo 20 "$BB" nsenter -t "$gs" -m -- /system/bin/sh /data/oneos_genv.sh "$@"
}
awake() { G /system/bin/dumpsys power 2>/dev/null | grep -q 'mWakefulness=Awake'; }
battery_min() { # <percent>: at least that, or charging, or no battery figure
    bt=/sys/class/power_supply/battery
    bcap=$(cat "$bt/capacity" 2>/dev/null); bst=$(cat "$bt/status" 2>/dev/null)
    case "$bcap" in ''|*[!0-9]*) return 0 ;; esac
    [ "$bcap" -ge "$1" ] || [ "$bst" = Charging ] || [ "$bst" = Full ]
}
soft_ok() { [ -f "$STAGE/tmp/guest_softreboot.sh" ] && [ ! -L "$STAGE/tmp/guest_softreboot.sh" ]; }
gen_now() { g=$(cat "$STAGE/tmp/softreboot.gen" 2>/dev/null); case "$g" in ''|*[!0-9]*) g=0 ;; esac; echo "$g"; }
homes() { h=$(grep -c 'Home activated' /data/local/tmp/ui_activator.log 2>/dev/null); case "$h" in ''|*[!0-9]*) h=0 ;; esac; echo "$h"; }
# The restart order: none < app < systemui < soft; anything else is the next start's.
srank() { case "$1" in none) echo 0 ;; app:*) echo 1 ;; systemui) echo 2 ;; soft) echo 3 ;; *) echo 4 ;; esac; }
smax() { # the higher of two scopes; two app scopes restart the packages of both
    case "$1:$2" in
        app:*:app:*) echo "app:$(printf '%s,%s\n' "${1#app:}" "${2#app:}" | tr ',' '\n' | sort -u | awk 'NF { printf "%s%s", (n++ ? "," : ""), $0 }')" ;;
        *) if [ "$(srank "$1")" -ge "$(srank "$2")" ]; then echo "$1"; else echo "$2"; fi ;;
    esac
}
# The first pid of every mount namespace, as <pid>@<namespace> (one ls for all of them, as the return does; at most
# 10 s, as guest_softreboot.sh's: a process stuck in the kernel must not hold the agent).
ns_list() {
    tmo 10 "$BB" ls -l /proc/[0-9]*/ns/mnt 2>/dev/null |
        awk '{ split($(NF - 2), a, "/"); if (a[3] != "" && !($NF in s)) { s[$NF] = 1; print a[3] "@" $NF } }'
}
# The top layer at mount point $2 in pid $1's namespace has root $3 (the last mountinfo line for it).
on_top() { [ "$(awk -v m="$2" '$5 == m { r = $4 } END { print r }' "/proc/$1/mountinfo" 2>/dev/null)" = "$3" ]; }
# Every layer made from the checked file $1 comes off (spec 3.4.5), found by its source like the return does: in
# init's namespace only ($2 = init), or in every namespace ($2 = all: apps forked after the apply hold it in their
# own copies). A layer is taken only while it is the top one at its mount point, so a mount someone put above it is
# never popped by mistake. Every umount in another namespace has 10 s (a hang there is a namespace left over).
# Prints how many namespaces still hold one.
pop_sha() { # <sha> <all|init>
    ps_a="$SROOT/live/files/$1"; ps_b="$SROOT/data/oneos_live/$1"
    if [ "$2" = init ]; then ps_list="$$@$SELF_NS"; else ps_list=$(ns_list); fi
    ps_left=0
    set -f
    for pn in $ps_list; do
        ps_p=${pn%%@*}; ps_n=${pn#*@}
        ps_r=0
        while [ $ps_r -lt 4 ]; do
            ps_mps=$(awk -v a="$ps_a" -v b="$ps_b" '{ top[$5] = $4 } END { for (m in top) if (top[m] == a || top[m] == b) print m }' "/proc/$ps_p/mountinfo" 2>/dev/null)
            [ -n "$ps_mps" ] || break
            for mp in $ps_mps; do
                if [ "$ps_n" = "$SELF_NS" ]; then "$BB" umount -l "$mp" 2>/dev/null
                else tmo 10 "$BB" nsenter -t "$ps_p" -m -- "$NSBB" umount -l "$mp" 2>/dev/null; fi
            done
            ps_r=$((ps_r + 1))
        done
        awk -v a="$ps_a" -v b="$ps_b" '$4 == a || $4 == b { f = 1 } END { exit !f }' "/proc/$ps_p/mountinfo" 2>/dev/null && ps_left=$((ps_left + 1))
    done
    set +f
    echo "$ps_left"
}
# The guest's zygote64, zygote and system_server, one pid per namespace: apps copy zygote's namespace when they are
# forked, so a bind there reaches every app started after it (spec 3.4.3).
guest_core() {
    gc_seen=" "
    for gc_n in zygote64 zygote system_server; do
        for gc_p in $(gpids "$gc_n"); do
            gc_ns=$(readlink "/proc/$gc_p/ns/mnt" 2>/dev/null)
            [ -n "$gc_ns" ] && [ "$gc_ns" != "$SELF_NS" ] || continue
            case "$gc_seen" in *" $gc_ns "*) continue ;; esac
            gc_seen="$gc_seen$gc_ns "
            echo "$gc_p"
        done
    done
}
# Only into the real /data/oneos_live (root's 0700, made by guest_prepare.sh): a folder a guest system process
# made under that name after renaming the real one away is its own, and a link there would hand it the checked
# bytes' inode. The bind in the guest's namespaces is checked by inode afterwards anyway (apply_one).
link_here() { [ "$(stat -c %u:%a . 2>/dev/null)" = 0:700 ] || return 1; rm -f "./$2"; ln "$1" "./$2"; }
# The checked bytes of $1 in $LFILES, hashed again, with the owner, mode and SELinux label of the file they replace
# ($2, in init's namespace), and their hard link in the guest's /data/oneos_live.
place() { # <sha> <target>
    pl_f="$LFILES/$1"
    if [ ! -f "$pl_f" ] || [ -L "$pl_f" ] || [ "$(sha256sum "$pl_f" 2>/dev/null | cut -c1-64)" != "$1" ]; then
        rm -f "${pl_f:?}" "${pl_f:?}.new"
        if ! cp "$LIN/$1" "$pl_f.new" 2>/dev/null || [ "$(sha256sum "$pl_f.new" 2>/dev/null | cut -c1-64)" != "$1" ] || ! mv -f "$pl_f.new" "$pl_f"; then
            rm -f "${pl_f:?}.new"; return 1
        fi
    fi
    set -- "$1" "$2" $(stat -c '%u %g %a' "$2" 2>/dev/null)
    [ $# -eq 5 ] || return 1
    pl_l=$(stat -c %C "$2" 2>/dev/null)
    chown "$3:$4" "$pl_f" && chmod "$5" "$pl_f" || return 1
    [ -n "$pl_l" ] && chcon "$pl_l" "$pl_f" 2>/dev/null
    in_dir "$GLIVE" "$GLIVE_REAL" link_here "$pl_f" "$1"
}
# The copy at $1 (one of spec 3.3's per-start copies, in init's namespace) replaced by the bytes in $2: made in the
# root-only work folder with the old copy's owner, mode and label, then renamed over it from inside its folder
# (the guest's /data is system's, so a link put there is replaced, never followed).
replace_copy() { # <path> <new bytes>
    rc_d=${1%/*}; rc_b=${1##*/}; rc_rel=${rc_d#"$STAGE"/}
    set -- "$1" "$2" $(stat -c '%u %g %a' "$1" 2>/dev/null)
    [ $# -eq 5 ] || return 1
    rc_l=$(stat -c %C "$1" 2>/dev/null)
    rm -f "$AGT/cp.new"
    cp "$2" "$AGT/cp.new" && chown "$3:$4" "$AGT/cp.new" && chmod "$5" "$AGT/cp.new" || { rm -f "$AGT/cp.new"; return 1; }
    [ -n "$rc_l" ] && chcon "$rc_l" "$AGT/cp.new" 2>/dev/null
    in_dir "$rc_d" "$SREAL/$rc_rel" mv_t "$AGT/cp.new" "./$rc_b" || { rm -f "$AGT/cp.new"; return 1; }
}
# The copy put back: the staged file it is made from at every start, checked against files.sha256 first.
restore_copy() { # <path in the stage> <staged name>
    rs_sum=$(awk -v n="$2" '$2 == n { print $1 }' "$STAGE/files.sha256" 2>/dev/null)
    rm -f "$AGT/cp.src"
    cp "$STAGE/$2" "$AGT/cp.src" 2>/dev/null && [ -n "$rs_sum" ] && [ "$(sha256sum "$AGT/cp.src" | cut -c1-64)" = "$rs_sum" ] &&
        replace_copy "$STAGE/$1" "$AGT/cp.src"
    rs_rc=$?
    rm -f "$AGT/cp.src"
    return $rs_rc
}
# ART's compiled code of an APK the fix replaces (the guest's /data/dalvik-cache/<isa>/<path with @>@classes.*):
# moved aside into the host-only folder, so the restarted app does not run code compiled for the old file.
odex_out_here() { # <serial> <isa> <flat name>
    for f in ./"$3"@*; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        jr "S $1 odex $2 ${f#./}"
        mv "$f" "$LODEX/$1/$2@${f#./}"
    done
}
odex_back_here() { # <serial> <isa> <file>
    ob_f="${LODEX:?}/$1/$2@$3"
    [ -f "$ob_f" ] || return 0
    if [ -e "./$3" ] || [ -L "./$3" ]; then rm -f "$ob_f"; else mv_t "$ob_f" "./$3"; fi
}
odex_aside() { # <serial> <guest path of an APK>
    oa_flat=$(printf '%s' "${2#/}" | tr / @)
    for oa_isa in arm64 arm x86_64 x86; do
        oa_d="$STAGE/data/dalvik-cache/$oa_isa"
        [ -d "$oa_d" ] && [ ! -L "$oa_d" ] || continue
        mkdir -p "$LODEX/$1" || return 1
        in_dir "$oa_d" "$SDATA/dalvik-cache/$oa_isa" odex_out_here "$1" "$oa_isa" "$oa_flat"
    done
    return 0
}
# Every step of fix $1 undone, newest first, from the journal: its layers ($2: init or all namespaces), its copies
# and its compiled code. 1 when something could not be undone (the return still cleans every layer).
undo_steps() { # <serial> <all|init>
    us_rc=0; us_popped=" "
    awk -v s="$1" '$1 == "S" && $2 == s { l[++n] = $0 } END { for (i = n; i > 0; i--) print l[i] }' "$JOURNAL" > "$AGT/undo" 2>/dev/null
    while read -r _ _ us_k us_a us_b; do
        case "$us_k" in
            bind)
                # pop_sha takes every place's layers of the file (found by source): once per file is enough.
                case "$us_popped" in *" $us_a "*) continue ;; esac
                us_popped="$us_popped$us_a "
                us_left=$(pop_sha "$us_a" "$2" </dev/null)
                [ "$us_left" = 0 ] || { us_rc=1; say "fix $1: $us_left namespace(s) still hold layer $us_a"; } ;;
            copy)
                restore_copy "$us_a" "$us_b" </dev/null || { us_rc=1; say "fix $1: could not put $us_a back"; } ;;
            odex)
                in_dir "$STAGE/data/dalvik-cache/$us_a" "$SDATA/dalvik-cache/$us_a" odex_back_here "$1" "$us_a" "$us_b" </dev/null ;;
        esac
    done < "$AGT/undo"
    rm -f "$AGT/undo"
    return $us_rc
}
# The layers of fix $1 left in any namespace (after a soft restart took the old namespaces away, or a rescue).
# [$2]: the fix applied now, which replaced $1: a file it binds with the same bytes stays, since pop_sha finds
# layers by their source and would take its fresh layers off too (only its latest run counts, from its B line).
sweep() { # <serial> [serial of the applied fix]
    awk -v s="$1" -v k="$2" '
        $1 == "B" && $2 == k { split("", keep); next }
        $1 == "S" && $3 == "bind" { if ($2 == k) keep[$4] = 1; else if ($2 == s) want[$4] = 1 }
        END { for (x in want) if (!(x in keep)) print x }' "$JOURNAL" 2>/dev/null | sort -u | while read -r sw; do
        pop_sha "$sw" all </dev/null >/dev/null
    done
}
# $LIVE/state.json from bad.txt and applied.txt: what the OneOS app imports after the return (HotfixStore.importLive):
# the serials turned off here and what was applied. Words only (reasons are cut to plain characters).
state_json() {
    {
        printf '{"v": 1, "bad": ['
        awk 'NF >= 1 && $1 ~ /^[0-9]+$/ { r = $0; sub(/^[0-9]+ */, "", r); printf "%s{\"serial\": %s, \"reason\": \"%s\"}", (n++ ? ", " : ""), $1, r }' "$BADF" 2>/dev/null
        printf '], "applied": ['
        awk 'NF >= 3 && $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
                printf "%s{\"serial\": %s, \"at\": %s, \"scope\": \"%s\", \"names\": [", (n++ ? ", " : ""), $1, $2, $3
                off = ""; k = 0
                for (i = 4; i <= NF; i++) {
                    if ($i ~ /^off=[0-9]+$/) { off = substr($i, 5); continue }
                    printf "%s\"%s\"", (k++ ? ", " : ""), $i
                }
                printf "]%s}", (off != "" ? ", \"off\": " off : "") }' "$APPF" 2>/dev/null
        printf ']}\n'
    } > "$LIVE/state.json.new" && mv -f "$LIVE/state.json.new" "$LIVE/state.json"
}
# A fix applied earlier came off (undone, or replaced by a newer one): its applied.txt line (the last one for that
# serial still on) gets off=<epoch>, so state.json does not keep it as if it stayed on.
applied_off() { # <serial>
    [ -f "$APPF" ] || return 0
    awk -v s="$1" -v t="$(date +%s)" '{ l[NR] = $0; if ($1 == s && $0 !~ / off=[0-9]+/) last = NR }
        END { for (i = 1; i <= NR; i++) print (i == last ? l[i] " off=" t : l[i]) }' "$APPF" > "$APPF.new" &&
        mv -f "$APPF.new" "$APPF"
    state_json
}
plain() { printf '%s' "$1" | tr -cd 'A-Za-z0-9 :.,()_%/+-' | cut -c1-160; }
mark_bad() { # <serial> <reason>
    grep -q "^$1 " "$BADF" 2>/dev/null || echo "$1 $(plain "$2")" >> "$BADF"
    state_json
    say "fix $1: marked bad for this phone ($2)"
}
live_file() { # [state]: fix.live for the app, or none
    if [ -n "$ACTIVE" ]; then status fix.live "serial=$ACTIVE scope=$ACTIVE_SCOPE at=$(date +%s) state=${1:-ok}"
    else in_dir "$AGS" "$AGS_REAL" rm -f ./fix.live; fi
    write_info
}
# The journal's open apply (a B with no C or U: the agent was stopped in the middle) and the fix applied now.
journal_state() {
    awk '
        $1 == "B" { st[$2] = "open"; sc[$2] = "none"; ord[++n] = $2 }
        $1 == "R" { sc[$2] = $4 }
        $1 == "C" { st[$2] = "ok"; own[$2] = (NF >= 4 ? $4 : sc[$2]) }
        $1 == "U" { st[$2] = "off" }
        END {
            for (s in st) if (st[s] == "open") print "open " s " " sc[s]
            for (i = n; i > 0; i--) if (st[ord[i]] == "ok") { print "active " ord[i] " " own[ord[i]]; break }
        }' "$JOURNAL" 2>/dev/null
}
cli_err() { grep '^@@ERR ' "$CLIOUT" 2>/dev/null | tail -n 1 | cut -d' ' -f3- | tr -cd 'A-Za-z0-9 :.,()%/_+-' | cut -c1-200; }
# The OneOS APK's CLI (OneOSLive <verb> ...) from the hashed copy, waited for (at most $1 s; the system's end stops
# it). Its output is in $CLIOUT; its exit code is returned.
cli() { # <seconds> <verb> <args...>
    cl_max=$1; shift
    rm -f "$CLIOUT" "$CLIRC"
    if ! apk_ok; then echo "@@ERR $1 the OneOS APK of this launch changed" > "$CLIOUT"; return 1; fi
    (
        cd / || exit 1
        umask 077
        mkdir -p "$LIVE/art/dalvik-cache" || exit 1
        export ANDROID_DATA="$LIVE/art"
        set -- "$APP_PROCESS" /system/bin "$LIVE_CLASS" "$@"
        [ -n "$TIMEOUT" ] && set -- "$TIMEOUT" "$cl_max" "$@"
        CLASSPATH="$APK" "$@"
        echo $? > "$CLIRC"
    ) </dev/null >"$CLIOUT" 2>&1 &
    CPID=$!
    cl_t0=$(date +%s)
    while running "$CPID"; do
        sleep 1
        if ! alive || [ $(($(date +%s) - cl_t0)) -gt $((cl_max + 30)) ]; then stop_tree "$CPID"; break; fi
    done
    wait "$CPID" 2>/dev/null
    CPID=""
    cl_rc=$(cat "$CLIRC" 2>/dev/null)
    case "$cl_rc" in ''|*[!0-9]*) cl_rc=124 ;; esac
    return "$cl_rc"
}
# The CLI's plan as the agent applies it: exactly one S and one A line, F lines of the agreed form (a bind under the
# guest's root, a copy only at the copies table's paths), N and O lines; anything else and nothing applies.
# A file bound in several places comes as one F line per place: a name may repeat only as a bind, with the same
# list, sha and scope, at most 4 times; no path is named twice. A's live count is the number of files (names).
plan_ok() {
    awk -v st="$STAGE/" '
        $1 == "S" { s++; if (NF < 3 || $2 !~ /^[1-9][0-9]*$/ || length($2) > 16) bad = 1; next }
        $1 == "A" { a++; live = $3; if (NF != 4 || $3 !~ /^[0-9]+$/ || $4 !~ /^[0-9]+$/) bad = 1; next }
        $1 == "F" {
            if (NF != 7 || $2 !~ /^[a-z0-9][a-z0-9-]*$/ || $3 !~ /^[A-Za-z0-9_][A-Za-z0-9._+-]*$/ || length($4) != 64 || $4 ~ /[^0-9a-f]/ ||
                $5 !~ /^(app:[A-Za-z0-9_.,]+|systemui|soft)$/ || $7 !~ /^\/[A-Za-z0-9._\/+@-]+$/ || $7 ~ /\/\.\.?(\/|$)/) { bad = 1; next }
            if ($7 in path) { bad = 1; next }
            path[$7] = 1
            if ($3 in first) {
                if (first[$3] != $2 " " $4 " " $5 " " $6 || $6 != "bind" || ++pts[$3] > 4) { bad = 1; next }
            } else { first[$3] = $2 " " $4 " " $5 " " $6; pts[$3] = 1; files++ }
            r = substr($7, length(st) + 1)
            if (index($7, st) != 1) bad = 1
            else if ($6 == "bind") { if (index(r, "rootfs/") != 1) bad = 1 }
            else if ($6 == "copy") {
                if (r != "data/guest_start.sh" && r != "data/zygote_exec" && r != "data/oneos_runtime.sh" &&
                    r != "data/oneos_bootui/boot_status.sh" && r != "oem/app/OneOSGuest/OneOSGuest.apk") bad = 1
            } else bad = 1
            next
        }
        $1 == "N" || $1 == "O" { next }
        { bad = 1 }
        END { exit !(s == 1 && a == 1 && !bad && live == files + 0) }' "$1" 2>/dev/null
}
rm_in_here() { for f in ./in-*; do if [ -f "$f" ] || [ -L "$f" ]; then rm -f "$f"; fi; done; }
# Why a fix cannot apply (or come off: $2 = undo, which a low battery or a recent restart does not stop) now with
# restart $1, or nothing (spec 3.6's refusals).
refuse_why() { # <scope> [undo]
    if [ "$2" != undo ] && ! battery_min 20; then echo "battery below 20 %, charge the phone first"; return; fi
    if [ -n "$(getprop oneos.guest.powerctl 2>/dev/null)" ]; then echo "the system is restarting or going back"; return; fi
    rw_m=$(stat -c %Y "$STAGE/tmp/softreboot.gen" 2>/dev/null)
    case "$2:$rw_m" in undo:*|*:|*:*[!0-9]*) ;; *)
        if [ $(($(date +%s) - rw_m)) -lt 60 ]; then echo "the system restarted less than a minute ago, try again in a minute"; return; fi ;;
    esac
    if [ -z "$(gpid system_server)" ]; then echo "the system is not running"; return; fi
    case "$1" in
        soft) soft_ok || { echo "this session cannot restart the system in place, the fix applies at your next start"; return; } ;;
    esac
    case "$1" in
        systemui|soft) awake || { echo "turn the screen on first"; return; } ;;
    esac
}

# fix.req "plan" (and the first half of "apply"): the app's downloads copied into the host-only folder (OneOSLive
# ingest), then the signed fix checked (OneOSLive plan). $LPLAN keeps the CLI's lines; the app gets them without
# hashes and paths in fix.plan, and "planned <serial> <live files> <next files> <scope>" in fix.status: the scope is
# the one restart "Apply now" needs, with the fix applied now (it comes off first) folded in.
# [keep]: check the fix copied before again (apply) when there is one. Then no "planned" is written: it is a
# finished answer for the app, and the apply goes on ("checking" stays until "staging").
do_plan() { # [keep]
    fix_status "checking"
    if [ "$1" != keep ] || [ ! -f "$LIN/envelope.json" ]; then
        if ! cli 600 ingest "$AGQ" "$LIN" || ! grep -q '^@@OK ingest' "$CLIOUT" 2>/dev/null; then
            say "fix: the downloads could not be read: $(cli_err)"
            fix_status "failed: the downloaded fix could not be read"
            return 1
        fi
        say "fix: $(grep '^@@OK ingest' "$CLIOUT" | cut -c1-80), $(grep -c '^@@P ingest refused' "$CLIOUT") refused"
        grep '^@@P ingest refused' "$CLIOUT" | head -n 5 | cut -c1-160 | sed 's/^/  /' >> "$LOG"
        in_dir "$AGQ" "$AGQ_REAL" rm_in_here
        if [ ! -f "$LIN/envelope.json" ]; then fix_status "failed: no fix was downloaded"; return 1; fi
    fi
    if ! cli 300 plan "$LIN/envelope.json" "$LIN" || ! grep -q '^@@OK plan' "$CLIOUT" 2>/dev/null; then
        dp_e=$(cli_err)
        say "fix: refused: ${dp_e:-the check did not run}"
        fix_status "failed: ${dp_e:-the fix could not be checked here, it applies at your next start}"
        rm -f "$LPLAN"
        return 1
    fi
    grep -v '^@@' "$CLIOUT" > "$LPLAN.new"
    if ! plan_ok "$LPLAN.new"; then
        say "fix: the check's answer did not read"; fix_status "failed: the fix could not be checked here"
        rm -f "$LPLAN.new" "$LPLAN"; return 1
    fi
    mv -f "$LPLAN.new" "$LPLAN"
    set -- $(grep '^S ' "$LPLAN"); PSERIAL=$2
    set -- $(grep '^A ' "$LPLAN"); PSCOPE=$2; PNLIVE=$3; PNNEXT=$4
    say "fix $PSERIAL: checked, $PNLIVE file(s) now with restart $PSCOPE, $PNNEXT at the next start"
    grep '^[FN] ' "$LPLAN" | cut -c1-200 | sed 's/^/  /' >> "$LOG"
    # One F line per file for the app (a file bound in several places has one line per place in $LPLAN).
    in_dir "$AGS" "$AGS_REAL" status_here fix.plan "$(awk '$1 == "S" || $1 == "A" || $1 == "N" { print; next }
        $1 == "F" { if (!($3 in f)) print "F", $2, $3, $5; f[$3] = 1; next } $1 == "O" { print "O", $2, $3 }' "$LPLAN")"
    if [ -n "$ACTIVE" ] && [ "$PSERIAL" = "$ACTIVE" ]; then fix_status "failed: fix $PSERIAL is already applied"; return 1; fi
    if [ -n "$ACTIVE" ] && [ "$PSERIAL" -lt "$ACTIVE" ]; then fix_status "failed: fix $PSERIAL is older than fix $ACTIVE, applied now"; return 1; fi
    [ "$1" = keep ] && return 0
    dp_s=$PSCOPE; [ -n "$ACTIVE" ] && dp_s=$(smax "$PSCOPE" "$ACTIVE_SCOPE")
    fix_status "planned $PSERIAL $PNLIVE $PNNEXT $dp_s"
    write_info
    return 0
}

# One F line of the plan in place (spec 3.4): a bind, written to the journal before it is made, in init's namespace
# (under the guest's root, so a later soft restart keeps it) and, unless the restart is the soft one, in the
# guest's zygote and system_server; or a copy renamed. The new layer must be the top one where it was made.
# A file bound in several places comes once per place (one S line each); its bytes are placed and linked once per
# apply (AO_PLACED), and each place gets its own layers, checks and compiled-code move.
apply_one() { # <list> <name> <sha> <scope> <kind> <path>
    case " $AO_PLACED " in
        *" $3 "*) ;;
        *)  if ! place "$3" "$6"; then WHY="$2 could not be put in place"; return 1; fi
            AO_PLACED="$AO_PLACED $3" ;;
    esac
    if [ "$5" = copy ]; then ao_g="/${6#"$STAGE"/}"; else ao_g=${6#"$STAGE/rootfs"}; fi
    case "$5" in
        bind)
            jr "S $SERIAL bind $3 $6"
            if ! "$BB" mount --bind "$LFILES/$3" "$6"; then WHY="$2 could not be bound"; return 1; fi
            # With the source named: busybox looks a lone target up in fstab/mtab and leaves a file bind rw.
            "$BB" mount -o remount,bind,ro "$LFILES/$3" "$6" 2>/dev/null
            if ! on_top $$ "$6" "$SROOT/live/files/$3"; then WHY="$2 did not take effect"; return 1; fi
            if [ "$SCOPE" != soft ]; then
                # The source is looked up in the guest's namespace, where it is a path in the guest's /data: system's
                # 0771 with no sticky bit, so a guest system process can rename /data/oneos_live away and put its
                # own file under the same name between the link and the mount. A bind from the host-only copy
                # (/proc/<agent>/root/...) is refused by the kernel (a source in another mount namespace), so the
                # new layer is checked by inode instead: it must be the checked file itself (the hard link shares
                # its inode), else it comes off at once and nothing of the fix stays.
                ao_id=$(stat -c %d:%i "$LFILES/$3" 2>/dev/null)
                [ -n "$ao_id" ] || { WHY="$2 could not be put in place"; return 1; }
                ao_n=0
                for ao_p in $(guest_core); do
                    ao_c=$(cat "/proc/$ao_p/comm" 2>/dev/null)
                    if ! tmo 10 "$BB" nsenter -t "$ao_p" -m -- "$NSBB" mount --bind "/data/oneos_live/$3" "$ao_g"; then
                        WHY="$2 could not be bound in the system ($ao_c)"; return 1
                    fi
                    if [ "$(stat -Lc %d:%i "/proc/$ao_p/root$ao_g" 2>/dev/null)" != "$ao_id" ]; then
                        tmo 10 "$BB" nsenter -t "$ao_p" -m -- "$NSBB" umount -l "$ao_g" 2>/dev/null
                        say "fix $SERIAL: the layer over $ao_g in $ao_c is not the checked file; taken off"
                        WHY="$2 could not be bound in the system ($ao_c)"; return 1
                    fi
                    if ! on_top "$ao_p" "$ao_g" "$SROOT/data/oneos_live/$3"; then
                        WHY="$2 could not be bound in the system ($ao_c)"; return 1
                    fi
                    tmo 10 "$BB" nsenter -t "$ao_p" -m -- "$NSBB" mount -o remount,bind,ro "/data/oneos_live/$3" "$ao_g" 2>/dev/null
                    ao_n=$((ao_n + 1))
                done
                if [ $ao_n -lt 1 ]; then WHY="the system's zygote and system_server are not running"; return 1; fi
            fi ;;
        copy)
            jr "S $SERIAL copy ${6#"$STAGE"/} $2"
            if ! replace_copy "$6" "$LFILES/$3"; then WHY="$2 could not be replaced"; return 1; fi ;;
        *) WHY="$2: unknown kind"; return 1 ;;
    esac
    case "$ao_g:$SCOPE" in *.apk:app:*|*.apk:systemui) odex_aside "$SERIAL" "$ao_g" ;; esac
    return 0
}

# The restarts (spec 3.4.7); the guest's SurfaceFlinger, zygote and system_server are never killed.
force_stop() { # <pkg,pkg,...>
    for fs_p in $(echo "$1" | tr ',' ' '); do
        case "$fs_p" in ''|*[!A-Za-z0-9_.]*) continue ;; esac
        G /system/bin/am force-stop "$fs_p" >/dev/null 2>&1
    done
}
home_pkg() {
    G /system/bin/cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null |
        tail -n 1 | sed -n 's|^\([A-Za-z][A-Za-z0-9_.]*\)/.*|\1|p'
}
# SystemUI (and the home screen) start again: SystemUI is killed by pid while the screen is on, and a new one must
# come within 10 s (its pid in SUI_PID). 1 when it does not.
restart_systemui() {
    rs_old=$(gpid $SUI)
    rs_home=$(home_pkg)
    [ -n "$rs_old" ] && kill -TERM "$rs_old" 2>/dev/null
    [ -n "$rs_home" ] && force_stop "$rs_home"
    rs_w=0; SUI_PID=""
    while [ $rs_w -lt 10 ]; do
        sleep 1; rs_w=$((rs_w + 1))
        [ $rs_w = 5 ] && [ -n "$rs_old" ] && [ -d "/proc/$rs_old" ] && kill -9 "$rs_old" 2>/dev/null
        SUI_PID=$(gpid $SUI)
        [ -n "$SUI_PID" ] && [ "$SUI_PID" != "$rs_old" ] && return 0
    done
    return 1
}
# The system's own soft restart, through the switch's watcher (it runs guest_softreboot.sh and starts its timers
# again). Not when a request is already there: the watcher would take it as a return.
soft_restart() {
    [ -z "$(getprop oneos.guest.powerctl 2>/dev/null)" ] && soft_ok || return 1
    SOFT_GEN=$(gen_now); SOFT_HOME=$(homes)
    setprop oneos.guest.powerctl ksud:soft-reboot
}
# A Java or native crash of one of the packages $2 since $1 (logcat time) / $3 (epoch): the crash buffer (host and
# guest share logd) and the guest's tombstones.
crashed() { # <logcat time> <pkg,pkg> <epoch>
    cr_alt=$(echo "$2" | tr ',' '|' | sed 's/\./\\./g')
    logcat -d -b crash -v threadtime -T "$1" 2>/dev/null | grep -qE "Process: ($cr_alt)(,| |\$)|>>> ($cr_alt) <<<" && return 0
    for f in "$STAGE"/data/tombstones/tombstone_[0-9]*; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        [ "$(stat -c %Y "$f" 2>/dev/null)" -ge "$3" ] 2>/dev/null || continue
        head -c 8192 "$f" 2>/dev/null | grep -aqE ">>> ($cr_alt) <<<" && return 0
    done
    return 1
}
# Requests while a fix applies: logs wait (answered busy); "undo" ends the watch (return 1, and UNDO_WANTED for a
# restart that cannot stop halfway).
side_requests() {
    take logs.req >/dev/null && status logs.status "failed: a OneOS fix is being applied, try again in a minute"
    if sr=$(take fix.req); then
        if [ "$sr" = undo ]; then UNDO_WANTED=1; return 1; fi
        say "fix: '$sr' while fix $SERIAL applies, dropped"
    fi
    [ "$UNDO_WANTED" != 1 ]
}
# The health watch (spec 3.5): 0 healthy; 1 failed (WHY); 2 the user's Undo; 3 the system closed.
watch_app() { # <pkgs> <logcat time> <epoch>
    wa_end=$(($(date +%s) + 60))
    while :; do
        wa_left=$((wa_end - $(date +%s)))
        [ $wa_left -gt 0 ] || break
        fix_status "watching $wa_left $SCOPE"
        alive || return 3
        side_requests || return 2
        if crashed "$2" "$1" "$3"; then WHY="the app stopped after the fix"; return 1; fi
        sleep 3
    done
    return 0
}
watch_systemui() { # <logcat time> <epoch>
    ws_end=$(($(date +%s) + 45))
    while :; do
        ws_left=$((ws_end - $(date +%s)))
        [ $ws_left -gt 0 ] || break
        fix_status "watching $ws_left $SCOPE"
        alive || return 3
        side_requests || return 2
        ws_p=$(gpid $SUI)
        if [ "$ws_p" != "$SUI_PID" ]; then WHY="SystemUI stopped after the fix"; return 1; fi
        if crashed "$1" "$SUI" "$2"; then WHY="SystemUI crashed after the fix"; return 1; fi
        sleep 3
    done
    ws_n=0
    while [ $ws_n -lt 8 ]; do
        G /system/bin/dumpsys window 2>/dev/null | grep -q 'mStatusBar' && return 0
        ws_n=$((ws_n + 1)); sleep 1
    done
    WHY="no status bar after the fix"
    return 1
}
# After soft_restart: the watcher's restart (softreboot.gen bumps), then the home screen within 120 s (the
# activator's 'Home activated' count rises, the watcher's own signal). 0 up; 1 failed (WHY); 3 the system closed.
soft_up() {
    su_t=$(date +%s)
    while [ "$(gen_now)" = "$SOFT_GEN" ]; do
        alive || return 3
        side_requests >/dev/null
        if [ $(($(date +%s) - su_t)) -ge 180 ]; then WHY="the system did not restart"; return 1; fi
        fix_status "restarting soft"
        sleep 2
    done
    su_t=$(date +%s); su_gone=""
    while [ "$(homes)" -le "$SOFT_HOME" ]; do
        alive || return 3
        side_requests >/dev/null
        su_now=$(date +%s)
        if [ -z "$(gpid zygote64)" ] && [ -z "$(gpid system_server)" ]; then
            [ -n "$su_gone" ] || su_gone=$su_now
            if [ $((su_now - su_gone)) -ge 8 ]; then WHY="the system did not come back"; return 1; fi
        else
            su_gone=""
        fi
        if [ $((su_now - su_t)) -ge 120 ]; then WHY="no home screen after the restart"; return 1; fi
        fix_status "restarting soft"
        sleep 2
    done
    return 0
}
# The soft watch itself, after soft_up showed the system back.
watch_soft() {
    wf_ss=$(gpid system_server)
    wf_end=$(($(date +%s) + 60))
    while :; do
        wf_left=$((wf_end - $(date +%s)))
        [ $wf_left -gt 0 ] || break
        fix_status "watching $wf_left soft"
        alive || return 3
        side_requests || return 2
        if [ "$(gpid system_server)" != "$wf_ss" ]; then WHY="the system restarted by itself after the fix"; return 1; fi
        sleep 3
    done
    # Each layer from init's namespace is the top one in the new system (spec 5: a bind in the wrong namespace).
    wf_z=$(gpid zygote64); [ -n "$wf_z" ] || wf_z=$wf_ss
    for wf_l in $(awk '$1 == "F" && $6 == "bind" { print $4 "@" $7 }' "$LPLAN"); do
        wf_sha=${wf_l%%@*}; wf_p=${wf_l#*@}
        on_top "$wf_z" "${wf_p#"$STAGE/rootfs"}" "$SROOT/live/files/$wf_sha" || { WHY="the fix did not take effect"; return 1; }
    done
    return 0
}
# The restart for scope $1 (after the layers came off, or went on): 1 when it did not come back.
restart_scope() { # <scope>
    case "$1" in
        app:*) force_stop "${1#app:}"; return 0 ;;
        systemui) restart_systemui ;;
        soft) soft_restart && soft_up ;;
        *) return 0 ;;
    esac
}
# The restart this apply needs (SCOPE, already begun for soft: soft_restart ran), then its health watch: 0 healthy;
# 1 failed (WHY); 2 the user's Undo; 3 the system closed. [again]: the watch only, from its start (an Undo during
# it was refused, so the fix stays and is watched again; the restart already ran).
restart_watch() { # [again]
    case "$SCOPE" in
        app:*)
            [ "$1" = again ] || force_stop "${SCOPE#app:}"
            watch_app "${SCOPE#app:}" "$da_lt" "$da_t0" ;;
        systemui)
            if [ "$1" != again ] && ! restart_systemui; then WHY="SystemUI did not come back"; return 1; fi
            watch_systemui "$da_lt" "$da_t0" ;;
        soft)
            if [ "$1" != again ]; then
                soft_up || return $?
                [ "$UNDO_WANTED" = 1 ] && return 2
            fi
            watch_soft ;;
        *) return 0 ;;
    esac
}
# A soft fix's health watch failed: its layers come off in init's namespace and its copies go back, then one more
# soft restart (spec 3.5's rescue, inside the watcher's grace). A second failure is the watcher's (a return). The
# layers the running system still holds come off afterwards either way: a restart that did not happen leaves the
# old namespaces (the guest's own init forks a crashed zygote again from them), and a fix marked bad must not
# stay in them.
rescue() {
    say "fix $SERIAL: $WHY; rescue: the fix off, one more soft restart"
    undo_steps "$SERIAL" init
    rq_why=$WHY
    jr "R $SERIAL $(date +%s) soft"
    if soft_restart && soft_up; then
        say "fix $SERIAL: rescue restart came back"
    else
        say "fix $SERIAL: rescue restart failed too ($WHY): the watcher decides"
    fi
    sweep "$SERIAL"
    WHY=$rq_why
}
# The apply could not finish before its restart (WHY): everything it did comes off in every namespace, the journal
# closes it as undone and it is not marked bad (the fix was never tried). A fix it replaced already came off: the
# restart brings the built-in files back; when that restart is a soft one, the replaced fix's layers in the running
# system come off too (the restart may not have run).
apply_failed() {
    say "fix $SERIAL: $WHY; what was done is taken off again"
    undo_steps "$SERIAL" all
    jr "U $SERIAL undone: $(plain "$WHY")"
    if [ -n "$da_was" ]; then
        af_why=$WHY
        restart_scope "$SCOPE"
        [ "$SCOPE" = soft ] && sweep "$da_was"
        WHY=$af_why
    fi
    fix_status "failed: $WHY"
    live_file
}

# fix.req "apply": the fix checked again, then applied with one restart and its health watch.
do_apply() {
    if [ $FIXJOBS -ge 10 ]; then fix_status "failed: 10 fixes this session already, the next applies at your next start"; return 0; fi
    da_pre=$(refuse_why none)
    if [ -n "$da_pre" ]; then fix_status "failed: $da_pre"; say "fix: apply refused: $da_pre"; return 0; fi
    do_plan keep || return 0
    SERIAL=$PSERIAL; SCOPE=$PSCOPE
    [ -n "$ACTIVE" ] && SCOPE=$(smax "$PSCOPE" "$ACTIVE_SCOPE")
    if [ "$PNLIVE" = 0 ] && [ -z "$ACTIVE" ]; then
        fix_status "failed: nothing in fix $SERIAL can apply now, it applies at your next start"; return 0
    fi
    da_pre=$(refuse_why "$SCOPE")
    if [ -n "$da_pre" ]; then fix_status "failed: $da_pre"; say "fix $SERIAL: apply refused: $da_pre"; return 0; fi
    FIXJOBS=$((FIXJOBS + 1)); UNDO_WANTED=0
    fix_status "staging"
    da_t0=$(date +%s); da_lt=$(date +'%m-%d %H:%M:%S.000')
    jr "B $SERIAL $da_t0 $(sha256sum "$LPLAN" | cut -c1-64)"
    say "fix $SERIAL: applying with restart $SCOPE${ACTIVE:+ (replaces fix $ACTIVE)}"
    da_mode=all; [ "$SCOPE" = soft ] && da_mode=init
    da_was=""
    if [ -n "$ACTIVE" ]; then
        da_was=$ACTIVE
        undo_steps "$ACTIVE" "$da_mode" || say "fix $ACTIVE: not all of it came off"
        jr "U $ACTIVE undone: replaced by fix $SERIAL"
        applied_off "$ACTIVE"
        ACTIVE=""; ACTIVE_SCOPE=""
    fi
    # The F lines (one per place a file is used); k/n counts files, as the A line does.
    da_n=0; da_names=""; WHY=""; AO_PLACED=""
    awk '$1 == "F" { print $2, $3, $4, $5, $6, $7 }' "$LPLAN" > "$AGT/plan.f"
    while read -r f_list f_name f_sha f_scope f_kind f_path; do
        case " $da_names " in
            *" $f_name "*) ;;
            *)  da_n=$((da_n + 1)); da_names="$da_names $f_name"
                fix_status "applying $da_n/$PNLIVE" ;;
        esac
        if ! apply_one "$f_list" "$f_name" "$f_sha" "$f_scope" "$f_kind" "$f_path" </dev/null; then
            [ -n "$WHY" ] || WHY="$f_name could not be applied"
            break
        fi
        WHY=""
    done < "$AGT/plan.f"
    rm -f "$AGT/plan.f"
    if [ -n "$WHY" ]; then apply_failed; return 0; fi
    # The soft restart before anything is written as restarted: when it cannot begin (a watcher request came after
    # the check, or guest_softreboot.sh went), nothing restarted and the fix was never tried, so it is not bad.
    if [ "$SCOPE" = soft ] && ! soft_restart; then
        WHY="the system could not restart in place now, try again in a minute"
        apply_failed
        return 0
    fi
    fix_status "restarting $SCOPE"
    jr "R $SERIAL $(date +%s) $SCOPE"
    jr "W $SERIAL $(date +%s)"
    ACTIVE=$SERIAL; ACTIVE_SCOPE=$PSCOPE
    live_file watching
    da_again=""
    while :; do
        restart_watch $da_again; da_w=$?
        [ $da_w = 2 ] || break
        say "fix $SERIAL: undo asked during its watch"
        undo_live "you took the fix off" && break
        # Refused (the screen went off, the system is going back, ...): the fix stays applied and the journal must
        # not keep its watch open (the OneOS app would take that for a failure), so it is watched again in full.
        say "fix $SERIAL: the undo was refused; its watch starts again"
        UNDO_WANTED=0; da_again=again
    done
    case $da_w in
        0)
            jr "C $SERIAL ok $PSCOPE"
            echo "$SERIAL $(date +%s) $PSCOPE$da_names" >> "$APPF"
            state_json
            live_file ok
            fix_status "done $SERIAL $SCOPE"
            say "fix $SERIAL: applied ($SCOPE), healthy after its watch" ;;
        3)
            say "fix $SERIAL: the system closed during its watch (the OneOS app marks it bad from the journal)"
            return 3 ;;
        2)
            say "fix $SERIAL: undone by the user during its watch" ;;
        *)
            ACTIVE=""; ACTIVE_SCOPE=""
            if [ "$SCOPE" = soft ]; then
                rescue
            else
                say "fix $SERIAL: $WHY; taken off again"
                undo_steps "$SERIAL" all
                restart_scope "$SCOPE"
            fi
            jr "U $SERIAL undone: $(plain "$WHY")"
            mark_bad "$SERIAL" "$WHY"
            live_file
            fix_status "undone: $WHY" ;;
    esac
    # A soft apply took the fix it replaced off in init's namespace only: whatever the running system still holds
    # of it comes off now (after a soft restart, nothing is left; after one that did not happen, its layers). While
    # this fix stays applied (ACTIVE), a file it carries with the replaced fix's bytes keeps its layers.
    [ "$SCOPE" = soft ] && [ -n "$da_was" ] && sweep "$da_was" "$ACTIVE"
    return 0
}

# fix.req "undo" (and Undo during a watch): the fix applied now comes off, with its own restart. A fix that is
# still in its watch is closed in the journal as undone (U), so the OneOS app does not take it for a failure.
# 0 taken off; 1 refused (nothing changed, the fix stays).
undo_live() { # <reason>
    if [ -z "$ACTIVE" ]; then fix_status "failed: no fix is applied in this session"; return 1; fi
    ul_s=$ACTIVE; ul_scope=$ACTIVE_SCOPE
    ul_pre=$(refuse_why "$ul_scope" undo)
    if [ -n "$ul_pre" ]; then fix_status "failed: $ul_pre"; say "fix $ul_s: undo refused: $ul_pre"; return 1; fi
    fix_status "restarting $ul_scope"
    say "fix $ul_s: undo ($1)"
    ul_mode=all; [ "$ul_scope" = soft ] && ul_mode=init
    undo_steps "$ul_s" "$ul_mode" || say "fix $ul_s: not all of it came off"
    jr "U $ul_s undone: $(plain "$1")"
    applied_off "$ul_s"
    ACTIVE=""; ACTIVE_SCOPE=""
    live_file
    if restart_scope "$ul_scope"; then ul_ok=1; else ul_ok=0; fi
    # A soft fix came off in init's namespace only: the soft restart dropped the namespaces that held it, and when
    # it did not happen, its layers in the running system come off here (only those still on top).
    [ "$ul_scope" = soft ] && sweep "$ul_s"
    if [ $ul_ok = 1 ]; then fix_status "undone: $1"
    else fix_status "undone: $1 (the restart did not finish: ${WHY:-see the log})"; fi
    return 0
}

fix_request() { # <word>; 3 when the system closed meanwhile
    # Undo of a fix applied earlier in this session always goes through (an agent started again may say apply=0).
    if [ "$APPLY_OK" != 1 ] && { [ "$1" != undo ] || [ -z "$ACTIVE" ]; }; then
        fix_status "failed: $APPLY_WHY, fixes apply at your next start"
        say "fix: '$1' answered '$APPLY_WHY'"
        return 0
    fi
    case "$1" in
        plan) do_plan; return 0 ;;
        apply) do_apply ;;
        undo) undo_live "you took the fix off" ;;
        *) say "fix: ignored a request '$1'"; return 0 ;;
    esac
}

# Whether this agent can apply fixes here, and why not.
APPLY_OK=0; APPLY_WHY=""
if [ "$LIVE_ENGINE" != 1 ] || [ "${ONEOS_GUEST_LIVE_FIX:-1}" != 1 ]; then APPLY_WHY="applying fixes while the system runs is off"
elif [ "$FIX" != on ]; then APPLY_WHY="OneOS fixes are off on this phone"
elif [ "$LOGS_OK" != 1 ]; then APPLY_WHY="the OneOS app cannot check fixes here"
elif [ "$STAGE" != /data/local/tmp/oneos ] || [ "$SREAL" != "$STAGE" ] || [ "$SDATA" != "$STAGE/data" ]; then APPLY_WHY="the stage is not where fixes expect it"
elif [ -z "$BB" ] || [ ! -x "$BB" ] || ! "$BB" --list 2>/dev/null | grep -qx nsenter || [ ! -x "$NSBB" ]; then APPLY_WHY="no busybox nsenter here"
elif [ -z "$GDATA" ] || [ -z "$SELF_NS" ]; then APPLY_WHY="the system's data folder cannot be told apart"
elif [ ! -d "$GLIVE" ] || [ -L "$GLIVE" ] || ! in_dir "$GLIVE" "$GLIVE_REAL" true || [ "$(stat -c %u "$GLIVE" 2>/dev/null)" != 0 ]; then
    APPLY_WHY="the live fix folder is not there"
elif ! mkdir -p "$LFILES" "$LODEX" || ! chmod 0700 "$LFILES" "$LODEX"; then APPLY_WHY="the live fix folder could not be made"
else APPLY_OK=1
fi

# An apply that was not finished (the journal's B with no C or U): everything it did comes off again in every
# namespace, and what it restarted is restarted again (a soft restart's is left to the next one). Closed with U and
# not marked bad: a stopped agent is not the fix's fault. $2: the journal state's work file.
rollback_open() { # <reason> <work file>
    journal_state > "$2"
    while read -r js_k js_s js_scope; do
        [ "$js_k" = open ] || continue
        say "fix $js_s: an apply was not finished ($1); taking it off"
        undo_steps "$js_s" all </dev/null || say "fix $js_s: not all of it came off"
        jr "U $js_s undone: $1"
        fix_status "undone: the apply was interrupted, nothing of fix $js_s is left"
        case "$js_scope" in
            app:*) force_stop "${js_scope#app:}" </dev/null ;;
            systemui) awake </dev/null && restart_systemui </dev/null ;;
        esac
    done < "$2"
    rm -f "$2"
}
# An apply this agent's earlier run did not finish (it was killed: a TERM rolls back on its own way out); then the
# fix applied now, if any.
if [ -f "$JOURNAL" ] && [ ! -L "$JOURNAL" ]; then
    rollback_open "the agent stopped during the apply" "$AGT/jstate.start"
    journal_state > "$AGT/jstate"
    while read -r js_k js_s js_scope; do
        [ "$js_k" = active ] || continue
        ACTIVE=$js_s; ACTIVE_SCOPE=$js_scope
    done < "$AGT/jstate"
    rm -f "$AGT/jstate"
    [ -n "$ACTIVE" ] && say "fix $ACTIVE: applied earlier in this session ($ACTIVE_SCOPE)"
    live_file
fi
if [ -f "$BADF" ] || [ -f "$APPF" ]; then state_json; fi

say "started (pid $$): requests in $AGQ, answers in $AGS; logs=$LOGS_OK prev=$PREV_OK fix=$FIX apply=$APPLY_OK${APPLY_WHY:+ ($APPLY_WHY)}"
while alive; do
    # The folder becomes the guest app's once its uid is known (the guest's package list), and agent.info
    # appears then: before, the app could not write a request.
    if [ -z "$OWNED" ]; then
        uid=$(awk -v p="$GAPP" '$1 == p { print $2 }' "$STAGE/data/system/packages.list" 2>/dev/null)
        case "$uid" in ''|*[!0-9]*) ;; *)
            if [ "$uid" -ge 10000 ] && in_dir "$AGQ" "$AGQ_REAL" own_here "$uid"; then
                OWNED=$uid
                write_info
                say "requests folder: the guest app's (uid $uid)"
            fi ;;
        esac
    fi
    if [ -n "$OWNED" ]; then
        if r=$(take fix.req); then
            fix_request "$r" || { [ $? = 3 ] && break; }
        fi
        if r=$(take logs.req); then request "$r"; fi
    fi
    sleep 2
done
say "the system closed; done"
cleanup
