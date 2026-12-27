#!/system/bin/sh
# Nobetci shell daemon launcher (Asama 1: yasam testi, wake lock YOK).
#
# Uygulama APK'sinin icindeki io.burkay.kesif.daemon.NobetciDaemon sinifini ADB shell
# UID'siyle app_process altinda calistirir. Amac: uygulama paketinden bagimsiz yasam.
# Baska bir sey yapmaz; kamera/internet/guc cagrisi yoktur.
#
# Kullanim:
#   sh /data/local/tmp/nobetci_daemon.sh start    # tek kopya, arka planda baslat
#   sh /data/local/tmp/nobetci_daemon.sh status   # alive=0/1 + state alanlari
#   sh /data/local/tmp/nobetci_daemon.sh stop     # kontrollu durdur
#
# Dosyalar (/data/local/tmp):
#   nobetci_daemon.log / .log.1   daemon logu (512 KB'ta .1'e doner)
#   nobetci_daemon.pid            calisan daemon PID (dogrulanarak kullanilir)
#   nobetci_daemon.state          pid/uid/ver/hb/epoch/started/up
#   nobetci_daemon.stop           durdurma isareti (start siler)
#   nobetci_daemon.err            son baslatmanin stderr'i (crash izi)

PKG="io.burkay.kesif"
CLS="io.burkay.kesif.daemon.NobetciDaemon"
NAME="nobetci_shell_daemon"
DIR="/data/local/tmp"
LOG="$DIR/nobetci_daemon.log"
ERR="$DIR/nobetci_daemon.err"
PIDF="$DIR/nobetci_daemon.pid"
STOPF="$DIR/nobetci_daemon.stop"
STATE="$DIR/nobetci_daemon.state"
MAX_RESTART=3
RESTART_WINDOW=1800

# PID gercekten beklenen daemon surecine mi ait? Bozuk/bayat PID'e guvenmeyiz.
is_daemon_pid() {
  p="$1"
  [ -n "$p" ] || return 1
  [ -r "/proc/$p/cmdline" ] || return 1
  tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null | grep -q "$NAME"
}

read_pid() {
  [ -f "$PIDF" ] || return 1
  cat "$PIDF" 2>/dev/null | tr -d ' \r\n'
}

cleanup_pidfile() {
  [ -f "$PIDF" ] && rm -f "$PIDF" 2>/dev/null
}

do_start() {
  old=$(read_pid)
  if [ -n "$old" ] && is_daemon_pid "$old"; then
    echo "already running pid=$old"
    return 0
  fi
  cleanup_pidfile
  rm -f "$STOPF" 2>/dev/null
  # setsid: ADB oturumu/terminal kapansa da yasamaya devam eder.
  setsid sh "$0" run >/dev/null 2>&1 </dev/null &
  sleep 1
  old=$(read_pid)
  if [ -n "$old" ] && is_daemon_pid "$old"; then
    echo "started pid=$old"
  else
    echo "start requested (pid henuz yazilmadi; status ile kontrol et)"
  fi
}

do_run() {
  restarts=0
  window_start=$(date +%s 2>/dev/null || echo 0)
  while true; do
    if [ -f "$STOPF" ]; then
      echo "[$(date)] stop isareti, cikiliyor" >> "$LOG"
      exit 0
    fi
    APK=$(pm path "$PKG" 2>/dev/null | sed -n 's/^package://p' | head -1)
    if [ -z "$APK" ]; then
      echo "[$(date)] $PKG kurulu degil, cikiliyor" >> "$LOG"
      exit 1
    fi
    echo "[$(date)] baslatiliyor apk=$APK release=$(getprop ro.build.version.release) sdk=$(getprop ro.build.version.sdk)" >> "$LOG"
    CLASSPATH="$APK" app_process /system/bin --nice-name="$NAME" "$CLS" >> "$LOG" 2> "$ERR"
    rc=$?
    if [ -s "$ERR" ]; then
      echo "[$(date)] stderr:" >> "$LOG"
      tail -n 20 "$ERR" >> "$LOG" 2>/dev/null
    fi
    if [ -f "$STOPF" ]; then
      echo "[$(date)] daemon durdu (stop isareti), cikiliyor" >> "$LOG"
      exit 0
    fi
    # Sinirli yeniden baslatma: 30 dk icinde en fazla 3 kez; sonsuz dongu yok.
    now=$(date +%s 2>/dev/null || echo 0)
    if [ "$now" -gt 0 ] && [ "$window_start" -gt 0 ] && [ $((now - window_start)) -gt "$RESTART_WINDOW" ]; then
      restarts=0
      window_start=$now
    fi
    restarts=$((restarts + 1))
    if [ "$restarts" -gt "$MAX_RESTART" ]; then
      echo "[$(date)] yeniden baslatma siniri asildi (rc=$rc), cikiliyor" >> "$LOG"
      exit 1
    fi
    echo "[$(date)] daemon cikti rc=$rc, $restarts/$MAX_RESTART kez 5 sn sonra yeniden denenecek" >> "$LOG"
    sleep 5
  done
}

do_stop() {
  touch "$STOPF" 2>/dev/null
  old=$(read_pid)
  if [ -n "$old" ] && is_daemon_pid "$old"; then
    kill -TERM "$old" 2>/dev/null
    i=0
    while [ $i -lt 10 ] && is_daemon_pid "$old"; do
      sleep 1
      i=$((i + 1))
    done
    if is_daemon_pid "$old"; then
      kill -KILL "$old" 2>/dev/null
    fi
  fi
  # PID dosyasi kaybolmus olabilir: adla tara (bu script kendini eslemez, cmdline'da CLS yok).
  for d in /proc/[0-9]*; do
    p=${d#/proc/}
    [ "$p" = "$$" ] && continue
    if [ -r "$d/cmdline" ] && tr '\0' ' ' < "$d/cmdline" 2>/dev/null | grep -q "$CLS"; then
      kill -TERM "$p" 2>/dev/null
    fi
  done
  cleanup_pidfile
  rm -f "$STATE" 2>/dev/null
  echo "stopped"
}

do_status() {
  old=$(read_pid)
  if [ -n "$old" ] && is_daemon_pid "$old"; then
    echo "alive=1"
  else
    echo "alive=0"
  fi
  if [ -f "$STATE" ]; then
    cat "$STATE" 2>/dev/null
  fi
}

case "$1" in
  start) do_start ;;
  run) do_run ;;
  stop) do_stop ;;
  status) do_status ;;
  *) echo "kullanim: $0 start|run|stop|status" ;;
esac
