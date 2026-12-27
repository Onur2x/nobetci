# SHELL_DAEMON_IMPLEMENTATION

## Asama 1 — yasam testi (wake lock YOK)

### Dosyalar

- `app/src/main/java/io/burkay/kesif/daemon/NobetciDaemon.java` — saf Java (android.*
  kullanmaz), hem `app_process` icinde hem JVM'de calisir.
  - `VERSION = "1"`, `NAME = "nobetci_shell_daemon"`, `HEARTBEAT_MS = 5000`,
    `MAX_LOG_BYTES = 512 KB`, `ROTATE_EVERY = 120` heartbeat (~10 dk).
  - Baslangicta: dizin olusturma, tek kopya (PID dosyasi + `/proc/<pid>/cmdline` dogrulamasi;
    dogrulanmayan/bayat PID silinir), `nobetci_daemon.stop` temizligi, PID yazimi, log acma.
  - Dongu: 5 sn uyku → stop dosyasi kontrolu → heartbeat (`state` atomik yazim + log satiri)
    → her 120 heartbeat'te log > 512 KB ise `.1`'e dondurme.
  - Kapanis: SIGTERM shutdown hook veya stop dosyasi → kapanis logu, yalniz kendi PID'ine ait
    PID dosyasini ve state dosyasini siler.
  - Durum bicimi (`nobetci_daemon.state`): `pid= uid= ver= hb= epoch= started= up=`.
  - Atomik yazim: `.tmp` + rename; olmazsa dogrudan yazma.
- `tools/nobetci_daemon.sh` (ve APK icin kopyasi `app/src/main/assets/nobetci_daemon.sh`):
  - `start`: mevcut gecerli daemon varsa `already running pid=...`; yoksa
    `setsid sh "$0" run >/dev/null 2>&1 </dev/null &`.
  - `run`: `pm path io.burkay.kesif` → APK yolu; `CLASSPATH="$APK" app_process /system/bin
    --nice-name=nobetci_shell_daemon io.burkay.kesif.daemon.NobetciDaemon`; cikista stderr
    son 20 satir loga; 30 dk pencerede en fazla 3 yeniden baslatma; stop isareti gorulurse
    yeniden baslatmaz.
  - `stop`: stop isareti + SIGTERM (10 sn), gerekirse SIGKILL; PID dosyasi kaybolsa cmdline
    taramasiyla sonlandirma; PID/state dosyalarini temizler.
  - `status`: `alive=1/0` (PID dosyasi + `/proc/<pid>/cmdline` dogrulamasi) + state icerigi.
- Uygulama tarafi (`AdbHelper.java`):
  - `DAEMON_SCRIPT = /data/local/tmp/nobetci_daemon.sh`, `DAEMON_LOG = .../nobetci_daemon.log`.
  - `daemonDeploy(c, cl)` assets'ten cache'e cikarip `cl.push` + `chmod 755`.
  - `daemonStart(c, cl)` deploy + `setsid sh ... start`.
  - `daemonStop(cl)` `sh ... stop`.
  - `daemonQuery(c, cl)` `status` + `tail -n 3` log → prefs `ayar`: `dm_alive`, `dm_pid`,
    `dm_uid`, `dm_ver`, `dm_hb`, `dm_epoch_ms`, `dm_query_ms`, `dm_tail`; insan okur ozet.
  - `daemonEnsure(c, cl)` calismiyorsa baslatir, 1.5 sn bekler, `daemonQuery`.
  - `setup()` icinde `daemonEnsure` cagrilir; basari metnine daemon satiri eklenir.
- `AdbHelperService`: yeni ADB baglantisinda ve her 10 dk pencerede `daemonEnsure`.
- `Status.json()`: `dmAlive` (epoch < 60 sn ise), `dmPid`, `dmUid`, `dmVer`, `dmHb`, `dmAgo`,
  `dmTail`; `diag()` metnine `shellDaemon: CALISIYOR/KAPALI pid=... uid=... hb=... ago=...sn
  ver=...` satiri.
- `MainActivity` ADB menusu: `Shell daemon (baslat + durum)` ve `Shell daemon durdur`.

### Guvenlik / sinirlar

- Daemon yalniz `app_process` icinde, ADB shell UID'siyle calisir; gizli anahtar/parola
  tasimaz, ag/kamera/guc cagrisi yapmaz (Asama 1).
- Sonsuz yeniden baslatma yok (30 dk'da en fazla 3).
- Log boyutu sinirli (512 KB, tek eski kopya).
- Stop: kontrollu (dosya + SIGTERM, gerekirse SIGKILL).

### Dogrulama

- Masaustu JVM testi: `NobetciDaemon --dir=... --pid=4242 --uid=2000` → 1 heartbeat yazildi,
  state alanlari dogru, stop dosyasiyla `exit=0`, PID/state dosyalari temizlendi.
- Unit test: `NobetciDaemonTest` (state bicimi, negatif uptime clamp, sahte PID reddi,
  sabitler). `:app:testDebugUnitTest` + `:app:assembleDebug` BUILD SUCCESSFUL.
- **Cihaz testleri (Asama 1 kabul kriteri) YAPILMADI / NOT_TESTED**: bu makinede arac ADB'si
  yok. `DEVICE_TEST_MATRIX.md` T1.x satirlari cihazda doldurulacak; Asama 1 gecmeden Asama 2
  baslamaz.
