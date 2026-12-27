#!/system/bin/sh
# Nobetci shell UID daemon launcher/watchdog (BYDMate start_voltflow_cmd.sh mimarisi).
# start|run|stop|status.
#  - daemon Context'siz app_process ile arka planda calisir (CLASSPATH=<apk>)
#  - watcher 30 sn'de bir pm path'i kontrol eder; APK degisince daemon'u oldurur
#    ve yeni APK'dan yeniden baslatir (yeni kod devreye girer)
#  - /storage/emulated/0/Android/data/<pkg>/files/nobetci_daemon.conf.app
#    (uygulamanin yazdigi yapilandirma) her turda /data/local/tmp/nobetci_daemon.conf'a kopyalanir
#  - tek kopya: PIDF'deki PID + /proc cmdline dogrulamasi; eski stray daemon kill
#  - olum sonrasi kanit dosyalari (.state/.pid/.log/.err) silinmez; cikis kodu/nedeni
#    ve restart sayaci .life'ta, onceki yasam .life.prev'te tutulur
#  - log 5 MB'i asinca .log.1'e rotasyon (truncate yok)

PKG="io.burkay.kesif"
CLS="io.burkay.kesif.daemon.NobetciDaemon"
NAME="nobetci_shell_daemon"
DIR="/data/local/tmp"
LOG="$DIR/nobetci_daemon.log"
LOGP="$DIR/nobetci_daemon.log.1"
ERR="$DIR/nobetci_daemon.err"
ERRP="$DIR/nobetci_daemon.err.1"
PIDF="$DIR/nobetci_daemon.pid"
PIDP="$DIR/nobetci_daemon.pid.prev"
STATE="$DIR/nobetci_daemon.state"
STATEP="$DIR/nobetci_daemon.state.prev"
STOPF="$DIR/nobetci_daemon.stop"
LIFE="$DIR/nobetci_daemon.life"
LIFEP="$DIR/nobetci_daemon.life.prev"
WRAPF="$DIR/nobetci_daemon.wrap"
CONF="$DIR/nobetci_daemon.conf"
APP_CONF="/storage/emulated/0/Android/data/$PKG/files/nobetci_daemon.conf.app"
MAX_RESTART=3
RESTART_WINDOW=1800
MAX_LOG=5242880
MAX_ERR=65536

log() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $*" >> "$LOG" 2>/dev/null
}

is_daemon_pid() {
    [ -n "$1" ] || return 1
    [ -r "/proc/$1/cmdline" ] || return 1
    tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null | grep -q "$NAME"
}

is_wrapper_pid() {
    [ -n "$1" ] || return 1
    [ -r "/proc/$1/cmdline" ] || return 1
    tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null | grep -q "nobetci_daemon.sh run"
}

read_pid() {
    [ -f "$PIDF" ] || return 0
    cat "$PIDF" 2>/dev/null | tr -d ' \r\n'
}

file_val() {
    [ -f "$1" ] || return 0
    sed -n "s/^$2=//p" "$1" 2>/dev/null | head -n 1 | tr -d '\r\n'
}

capture_state() {
    [ -f "$1" ] || return 0
    v=$(file_val "$1" hb); [ -n "$v" ] && L_HB="$v"
    v=$(file_val "$1" epoch); [ -n "$v" ] && L_HB_EPOCH="$v"
    v=$(file_val "$1" pid); [ -n "$v" ] && L_DPID="$v"
    v=$(file_val "$1" uid); [ -n "$v" ] && L_DUID="$v"
    v=$(file_val "$1" ver); [ -n "$v" ] && L_VER="$v"
}

copy_app_conf() {
    if [ -f "$APP_CONF" ]; then
        cp -f "$APP_CONF" "$CONF.tmp" 2>/dev/null && chmod 600 "$CONF.tmp" 2>/dev/null && mv -f "$CONF.tmp" "$CONF" 2>/dev/null
    fi
}

rotate_log_if_needed() {
    ls=$(wc -c < "$LOG" 2>/dev/null | tr -d ' \r\n')
    if [ -n "$ls" ] && [ "$ls" -gt "$MAX_LOG" ] 2>/dev/null; then
        mv -f "$LOG" "$LOGP" 2>/dev/null
        log "log 5MB'i asti, .log.1'e donduruldu"
    fi
}

write_life() {
    tmp="$LIFE.tmp"
    {
        echo "wrapper=$L_WRAPPER"
        echo "state=$L_STATE"
        echo "exit_code=$L_EXIT_CODE"
        echo "exit_reason=$L_EXIT_REASON"
        echo "exit_at=$L_EXIT_AT"
        echo "restarts=$L_RESTARTS"
        echo "last_hb=$L_HB"
        echo "last_hb_epoch=$L_HB_EPOCH"
        echo "last_pid=$L_DPID"
        echo "last_uid=$L_DUID"
        echo "last_ver=$L_VER"
        echo "apk=$L_APK"
        echo "started=$L_STARTED"
    } > "$tmp" 2>/dev/null && mv -f "$tmp" "$LIFE" 2>/dev/null
}

do_start() {
    old=$(read_pid)
    if is_daemon_pid "$old"; then
        echo "already running pid=$old"
        return 0
    fi
    if [ -f "$PIDF" ]; then mv -f "$PIDF" "$PIDP" 2>/dev/null; fi
    # Eski stray daemon sureclerini temizle (tek kopya).
    for p in /proc/[0-9]*; do
        pid=${p#/proc/}
        [ "$pid" = "$$" ] && continue
        if [ -r "$p/cmdline" ] && tr '\0' ' ' < "$p/cmdline" 2>/dev/null | grep -q "$NAME"; then
            kill -TERM "$pid" 2>/dev/null
        fi
    done
    rm -f "$STOPF"
    copy_app_conf
    setsid sh "$0" run >/dev/null 2>&1 </dev/null &
    sleep 1
    old=$(read_pid)
    w=$(cat "$WRAPF" 2>/dev/null | tr -d ' \r\n')
    if is_daemon_pid "$old"; then
        echo "started pid=$old wrapper=${w:-?}"
    else
        echo "start requested (wrapper=${w:-?}; pid henuz yazilmadi; status ile kontrol et)"
    fi
}

do_run() {
    umask 077
    L_WRAPPER=$$
    echo "$L_WRAPPER" > "$WRAPF" 2>/dev/null
    L_EXIT_CODE=-1
    L_EXIT_REASON=""
    L_EXIT_AT=0
    L_RESTARTS=0
    L_HB=""
    L_HB_EPOCH=""
    L_DPID=""
    L_DUID=""
    L_VER=""
    L_APK=""
    L_STARTED=$(date +%s)
    L_STATE="running"
    L_WINDOW_START=$L_STARTED

    # Android 12+ phantom process kisiti (Android 10'da zararsiz; hata olsa da devam).
    /system/bin/device_config put activity_manager max_phantom_processes 2147483647 >/dev/null 2>&1

    if [ -f "$LIFE" ]; then
        cp -f "$LIFE" "$LIFEP" 2>/dev/null
        log "onceki yasam kaydi: $(tr '\n' ' ' < "$LIFEP" 2>/dev/null | cut -c1-400)"
        if [ -f "$LIFEP" ]; then
            v=$(file_val "$LIFEP" exit_code); [ -n "$v" ] && L_EXIT_CODE="$v"
            L_EXIT_REASON=$(file_val "$LIFEP" exit_reason)
            v=$(file_val "$LIFEP" exit_at); [ -n "$v" ] && L_EXIT_AT="$v"
            v=$(file_val "$LIFEP" last_hb); [ -n "$v" ] && L_HB="$v"
            v=$(file_val "$LIFEP" last_hb_epoch); [ -n "$v" ] && L_HB_EPOCH="$v"
            v=$(file_val "$LIFEP" last_pid); [ -n "$v" ] && L_DPID="$v"
            v=$(file_val "$LIFEP" last_uid); [ -n "$v" ] && L_DUID="$v"
            v=$(file_val "$LIFEP" last_ver); [ -n "$v" ] && L_VER="$v"
            prev_state=$(file_val "$LIFEP" state)
            if [ "$prev_state" = "running" ]; then
                L_EXIT_REASON="wrapper/daemon aniden oldu (onceki life=running, cikis kaydi yok)"
                log "onceki wrapper/daemon aniden olmus (life=running); neden kaydi yok"
            fi
        fi
    fi

    if [ -f "$STATE" ]; then
        capture_state "$STATE"
        log "korunan onceki state: $(tr '\n' ' ' < "$STATE" 2>/dev/null | cut -c1-300)"
        mv -f "$STATE" "$STATEP" 2>/dev/null
    fi
    if [ -f "$PIDF" ]; then mv -f "$PIDF" "$PIDP" 2>/dev/null; fi

    while true; do
        if [ -f "$STOPF" ]; then
            L_STATE="stopped"
            L_EXIT_REASON="stop isareti"
            L_EXIT_AT=$(date +%s)
            write_life
            log "stop isareti, cikiliyor"
            exit 0
        fi
        copy_app_conf
        APK=$(pm path "$PKG" 2>/dev/null | sed -n 's/^package://p' | head -1)
        if [ -z "$APK" ]; then
            L_STATE="noapk"
            L_EXIT_CODE=1
            L_EXIT_REASON="apk bulunamadi: $PKG"
            L_EXIT_AT=$(date +%s)
            write_life
            log "$PKG kurulu degil, cikiliyor"
            exit 1
        fi
        L_APK="$APK"

        if [ -f "$PIDF" ]; then mv -f "$PIDF" "$PIDP" 2>/dev/null; fi
        if [ -f "$STATE" ]; then
            capture_state "$STATE"
            mv -f "$STATE" "$STATEP" 2>/dev/null
        fi
        es=$(wc -c < "$ERR" 2>/dev/null | tr -d ' \r\n')
        if [ -n "$es" ] && [ "$es" -gt "$MAX_ERR" ] 2>/dev/null; then
            mv -f "$ERR" "$ERRP" 2>/dev/null
        fi
        eb=$(wc -c < "$ERR" 2>/dev/null | tr -d ' \r\n')
        [ -n "$eb" ] || eb=0
        rotate_log_if_needed

        L_STATE="running"
        write_life
        log "baslatiliyor apk=$APK wrapper=$L_WRAPPER conf=$CONF release=$(getprop ro.build.version.release 2>/dev/null) sdk=$(getprop ro.build.version.sdk 2>/dev/null)"
        CLASSPATH="$APK" app_process /system/bin --nice-name="$NAME" "$CLS" --wrapper="$L_WRAPPER" --conf="$CONF" >> "$LOG" 2>> "$ERR" </dev/null &
        DAEMON_PID=$!
        L_DPID="$DAEMON_PID"
        write_life

        # Watcher: 30 sn'de bir APK degisti mi? Degistiyse daemon'u oldur (yeni APK'dan respawn).
        (
            while kill -0 "$DAEMON_PID" 2>/dev/null; do
                sleep 30
                copy_app_conf
                NOW_APK=$(pm path "$PKG" 2>/dev/null | sed -n 's/^package://p' | head -1)
                if [ -n "$NOW_APK" ] && [ "$NOW_APK" != "$APK" ]; then
                    log "APK changed, restarting daemon for new code (old=$APK new=$NOW_APK)"
                    kill -TERM "$DAEMON_PID" 2>/dev/null
                    sleep 2
                    kill -KILL "$DAEMON_PID" 2>/dev/null
                    break
                fi
                if [ -f "$STOPF" ]; then break; fi
            done
        ) &
        WATCH_PID=$!

        wait "$DAEMON_PID"
        rc=$?
        kill "$WATCH_PID" 2>/dev/null
        wait "$WATCH_PID" 2>/dev/null
        ea=$(wc -c < "$ERR" 2>/dev/null | tr -d ' \r\n')
        [ -n "$ea" ] || ea=0

        L_EXIT_AT=$(date +%s)
        L_EXIT_CODE="$rc"
        capture_state "$STATE"
        if [ "$ea" -gt "$eb" ] 2>/dev/null; then
            log "stderr son: $(tail -n 20 "$ERR" 2>/dev/null | tr '\n' ' ' | cut -c1-600)"
        fi
        if [ "$rc" -eq 0 ]; then
            reason="exit 0 (normal)"
        elif [ "$rc" -gt 128 ]; then
            reason="signal $((rc - 128)) (rc=$rc)"
        else
            reason="exit $rc"
        fi
        if [ "$rc" -ne 0 ] && [ -f "$STATE" ]; then
            reason="$reason; temizlik yok (state korundu: hard kill/cokme)"
        fi

        if [ -f "$STOPF" ]; then
            L_STATE="stopped"
            L_EXIT_REASON="stop isareti (rc=$rc)"
            write_life
            log "daemon durdu (stop isareti), cikiliyor"
            exit 0
        fi

        now=$(date +%s)
        if [ $((now - L_WINDOW_START)) -gt "$RESTART_WINDOW" ] 2>/dev/null; then
            L_WINDOW_START=$now
            L_RESTARTS=0
        fi
        L_RESTARTS=$((L_RESTARTS + 1))
        L_EXIT_REASON="$reason"
        L_STATE="restarting"
        if [ "$L_RESTARTS" -gt "$MAX_RESTART" ]; then
            L_STATE="limit"
            write_life
            log "yeniden baslatma siniri asildi (rc=$rc neden=$reason), cikiliyor"
            exit 1
        fi
        write_life
        log "daemon cikti rc=$rc neden=$reason, $L_RESTARTS/$MAX_RESTART kez 3 sn sonra yeniden denenecek"
        sleep 3
    done
}

do_stop() {
    touch "$STOPF"
    old=$(read_pid)
    if is_daemon_pid "$old"; then
        kill -TERM "$old" 2>/dev/null
        i=0
        while is_daemon_pid "$old" && [ "$i" -lt 10 ]; do
            sleep 1
            i=$((i + 1))
        done
        if is_daemon_pid "$old"; then kill -KILL "$old" 2>/dev/null; fi
    fi
    for p in /proc/[0-9]*; do
        pid=${p#/proc/}
        [ "$pid" = "$$" ] && continue
        if [ -r "$p/cmdline" ] && tr '\0' ' ' < "$p/cmdline" 2>/dev/null | grep -q "$CLS"; then
            kill -TERM "$pid" 2>/dev/null
        fi
    done
    w=$(cat "$WRAPF" 2>/dev/null | tr -d ' \r\n')
    [ -n "$w" ] || w=$(file_val "$LIFE" wrapper)
    if is_wrapper_pid "$w"; then
        kill -TERM "$w" 2>/dev/null
        sleep 1
        if is_wrapper_pid "$w"; then kill -KILL "$w" 2>/dev/null; fi
    fi
    rm -f "$PIDF"
    echo stopped
}

do_status() {
    old=$(read_pid)
    if is_daemon_pid "$old"; then
        echo "alive=1"
    else
        echo "alive=0"
    fi
    if [ -f "$STATE" ]; then cat "$STATE" 2>/dev/null; fi
    w=$(cat "$WRAPF" 2>/dev/null | tr -d ' \r\n')
    [ -n "$w" ] || w=$(file_val "$LIFE" wrapper)
    echo "wrapper_pid=$w"
    if is_wrapper_pid "$w"; then echo "wrapper_alive=1"; else echo "wrapper_alive=0"; fi
    echo "life_state=$(file_val "$LIFE" state)"
    echo "exit_code=$(file_val "$LIFE" exit_code)"
    echo "exit_reason=$(file_val "$LIFE" exit_reason)"
    echo "exit_at=$(file_val "$LIFE" exit_at)"
    echo "restarts=$(file_val "$LIFE" restarts)"
    echo "last_hb=$(file_val "$LIFE" last_hb)"
    echo "last_hb_epoch=$(file_val "$LIFE" last_hb_epoch)"
    echo "last_pid=$(file_val "$LIFE" last_pid)"
    echo "last_uid=$(file_val "$LIFE" last_uid)"
    echo "last_ver=$(file_val "$LIFE" last_ver)"
    echo "apk=$(file_val "$LIFE" apk)"
}

case "$1" in
    start) do_start ;;
    run) do_run ;;
    stop) do_stop ;;
    status) do_status ;;
    *) echo "kullanim: $0 start|run|stop|status" ;;
esac
