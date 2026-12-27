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
    PID dosyasini siler; **state dosyasi artik silinmez** (son heartbeat / olum kaniti kalir).
  - Durum bicimi (`nobetci_daemon.state`): `pid= uid= ver= hb= epoch= started= up= wrapper=`
    (wrapper PID'si `--wrapper=` ile gelir; yoksa `wrapper=` satiri eklenmez).
  - Atomik yazim: `.tmp` + rename; olmazsa dogrudan yazma.
- `tools/nobetci_daemon.sh` (ve APK icin kopyasi `app/src/main/assets/nobetci_daemon.sh`):
  - Dosyalar (`/data/local/tmp`): `.log` / `.log.1` (512 KB), `.err` (append) / `.err.1` (64 KB
    ustunde tasinir), `.pid` / `.pid.prev`, `.state` / `.state.prev`, `.stop`, `.wrap`
    (wrapper PID), `.life` / `.life.prev` (wrapper yasami: `wrapper= state= exit_code=
    exit_reason= exit_at= restarts= last_hb= last_hb_epoch= last_pid= last_uid= last_ver=
    apk= started=`).
  - `start`: mevcut gecerli daemon varsa `already running pid=...`; yoksa eski `.pid`
    `.pid.prev`'e tasinir, `.stop` silinir, `setsid sh "$0" run >/dev/null 2>&1 </dev/null &`.
  - `run`: wrapper PID `$$` → `.wrap`; onceki `.life` → `.life.prev` (devralinir; onceki
    `state=running` ise `exit_reason="wrapper/daemon aniden oldu ..."`); korunmus `.state`
    `.state.prev`'e alinir; dongude `pm path io.burkay.kesif` → APK yolu; `CLASSPATH="$APK"
    app_process /system/bin --nice-name=nobetci_shell_daemon io.burkay.kesif.daemon.NobetciDaemon
    --wrapper=<pid> >> log 2>> err`; cikista rc/exit reason (`exit 0`, `signal N (rc=..)`,
    `exit rc`, state kaldiysa `; temizlik yok (state korundu: hard kill/cokme)`), son
    heartbeat/PID/UID state'ten `.life`'a yazilir; 30 dk pencerede en fazla 3 yeniden
    baslatma; stop isareti gorulurse `state=stopped` ve cikis.
  - `stop`: stop isareti + daemon'a SIGTERM (10 sn, gerekirse SIGKILL); PID dosyasi kaybolsa
    cmdline taramasiyla sonlandirma; wrapper PID'ine de TERM/KILL; `.pid` silinir, `.state`
    bilincli olarak **silinmez**.
  - `status`: `alive=1/0` (PID dosyasi + `/proc/<pid>/cmdline` dogrulamasi) + state icerigi +
    `wrapper_pid=`, `wrapper_alive=`, `life_state=`, `exit_code=`, `exit_reason=`, `exit_at=`,
    `restarts=`, `last_hb=`, `last_hb_epoch=`, `last_pid=`, `last_uid=`, `last_ver=`, `apk=`.
- Uygulama tarafi (`AdbHelper.java`):
  - `DAEMON_SCRIPT = /data/local/tmp/nobetci_daemon.sh`, `DAEMON_LOG = .../nobetci_daemon.log`,
    `DAEMON_ERR = .../nobetci_daemon.err`.
  - `daemonDeploy(c, cl)` assets'ten cache'e cikarip `cl.push` + `chmod 755`.
  - `daemonStart(c, cl)` deploy + `setsid sh ... start`.
  - `daemonStop(cl)` `sh ... stop`.
  - `daemonQuery(c, cl)` `status` + `tail -n 3` log + `tail -n 4` err → prefs `ayar`:
    `dm_alive`, `dm_pid`, `dm_uid`, `dm_ver`, `dm_hb`, `dm_epoch_ms`, `dm_query_ms`, `dm_tail`,
    `dm_wrapper_pid`, `dm_process_pid`, `dm_process_uid`, `dm_exit_code`, `dm_exit_reason`,
    `dm_restart_count`, `dm_life_state`, `dm_apk`, `dm_exit_at`, `dm_err_tail`; insan okur ozet
    (calisiyorsa `wrapper=`, kapaliysa `son cikis rc= neden= restart= life=` + son stderr).
  - `daemonEnsure(c, cl)` calismiyorsa baslatir, 1.5 sn bekler, `daemonQuery`.
  - `setup()` icinde `daemonEnsure` cagrilir; basari metnine daemon satiri eklenir.
- `AdbHelperService`: her 45 sn turda `daemonEnsure`; yeni baglantida tekrar cagrilmaz.
- `Status.json()`: `dmAlive` (sorgu yasi < 120 sn), `dmPid`, `dmUid`, `dmVer`, `dmHb`, `dmAgo`,
  `dmQAge`, `dmTail` + yeni `dmWrapperPid`, `dmProcessPid`, `dmProcessUid`, `dmLastHb`,
  `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`, `dmLifeState`, `dmErrTail`;
  `diag()` metnine `shellDaemon: ... wrapper=... exit=... neden=... restart=... life=...` ve
  varsa `shellDaemonStderr:` satiri.
- `MainActivity` ADB menusu: `Shell daemon (baslat + durum)` ve `Shell daemon durdur`.

### Guvenlik / sinirlar

- Daemon yalniz `app_process` icinde, ADB shell UID'siyle calisir; gizli anahtar/parola
  tasimaz, ag/kamera/guc cagrisi yapmaz (Asama 1).
- Sonsuz yeniden baslatma yok (30 dk'da en fazla 3).
- Log boyutu sinirli (512 KB, tek eski kopya).
- Stop: kontrollu (dosya + SIGTERM, gerekirse SIGKILL).

### Dogrulama

- Masaustu JVM testi (onceki): `NobetciDaemon --dir=... --pid=4242 --uid=2000` → 1 heartbeat
  yazildi, stop dosyasiyla `exit=0`. Bu davranis degismedi; tek fark state dosyasi artik
  kapanista silinmez.
- Unit test: `NobetciDaemonTest` (state bicimi, negatif uptime clamp, sahte PID reddi,
  sabitler, `wrapper=` satiri var/yok). `:app:testDebugUnitTest` + `:app:assembleDebug`
  BUILD SUCCESSFUL.
- **Cihaz testleri (Asama 1 kabul kriteri) YAPILMADI / NOT_TESTED**: bu makinede arac ADB'si
  yok. `DEVICE_TEST_MATRIX.md` T1.x satirlari cihazda doldurulacak; Asama 1 gecmeden Asama 2
  baslamaz.

## Olum teshisi + ADB/RSA duzeltmeleri (GOREV 1-5)

### Onceki olum bulgusu (cihaz kaniti, 27.12)

- `nobetci_daemon.state` `hb=22`'de kalmis ve dosya duruyordu; eski daemon `cleanup()` state'i
  silerdi → shutdown hook calismamis (hard kill/cokme). Log `hb n=22`'de kesilmis; wrapper'in
  `daemon cikti rc=...` satiri yok → wrapper da ayni anda olmus olabilir (dogrulanmadi).
- `nobetci_daemon.err` her baslatmada truncate ediliyordu; olum aninda ustune yazilabiliyordu.
  Artik `.err` append edilir, 64 KB'ta `.err.1`'e tasinir.
- Eski `stop` state'i siliyordu; artik bilincli durdurma disinda da state korunur; yeni
  deneme baslamadan once `.state`/`.pid` `.state.prev`/`.pid.prev`'e alinir.
- Wrapper kendi PID'sini bilmiyordu; artik `.wrap` + `.life` + daemon `--wrapper=` + state
  `wrapper=` satiri ile wrapper PID'si, app_process PID'si, UID, son heartbeat, cikis kodu,
  cikis nedeni ve restart sayaci ayri izlenir.
- `AdbHelperService` 45 sn dongude `daemonEnsure` her turda calisir (onceki 7364de2 duzeltmesi;
  yeni baglantidaki cift cagri kaldirildi).

### Uyku tanisi ADB/RSA beklemesi (GOREV 3)

- `AdbClient.connect(key, host, port, timeoutMs, approvalWaitMs)`: RSA AUTH_TOKEN'da pubkey
  gonderildikten sonra `approvalWaitMs <= 0` ise soket kapatilir ve `status="onay bekleniyor
  (aracta izin ver)"` ile hemen doner; aksi halde `SoTimeout = approvalWaitMs`.
- `AdbHelper.conn(c)` etkilesimli kullanim icin 120 sn bekler (`APPROVAL_WAIT_MS`);
  `AdbHelper.connQuick(c)` arka plan icin 2500 ms (`APPROVAL_WAIT_QUICK_MS`).
- PWA `uykudiag`: once `sleepDiagLocal(c)` (ADB'siz yerel rapor hemen ntfy `UYKU TANISI` +
  `UYKU RAPORU` eki, `diag_local_complete`), sonra `sleepDiagAdbInBackground(c)`:
  - `onHold` ise `UYKU ADB` notu `"ADB tanisi bekliyor: onay bekleniyor (Ndk) ..."`;
  - `connQuick` basarisizsa `UYKU ADB` notu `"ADB tanisi alinamadi: <neden> (ADB baglaninca
    ek rapor otomatik gonderilir)"`, onay/izin nedeni `adbPromptDetected=true` yapar;
  - baglanirsa `UYKU TANISI (ADB)` + `UYKU RAPORU (ADB)` ekini gonderir, `diag_adb_complete`.
- ADB sonradan baglanirsa (`tryConnect` basarisi) `maybeAdbDiagOnConnect(c)` bekleyen arka plan
  ADB tanisini otomatik tamamlar (`diag_adb_pending` + `diag_adb_start_ms` > 15 sn).
- `AdbHelperService` `connQuick` kullanir; servis/watchdog/kontrol dongusu RSA onayi icin
  2 dk bloke olmaz.
- `saveAndSendSleep` basliklari parametre alir (`UYKU TANISI`/`UYKU RAPORU` ve
  `... (ADB)`). Etkilesimli `AdbHelper.sleepDiag(c)` (uygulama ici dugme) once `connQuick`
  dener, baglanamazsa yerel raporu gonderir.

### RSA otomasyonu teshisi (GOREV 4)

- `KeepAccessibility`: olay gelmese de 2 sn'de bir periyodik tarama (`Handler` ana looper;
  `onDestroy`'da kaldirilir); `collect()` pencere basligi/pane title + ilk self olmayan paket
  adini toplar.
- Her RSA denemesinde `oto_scan` prefs satiri + Trace (degisimde/10 sn):
  `HH:mm:ss pkg= pencere= kilit=0/1 erisim=0/1 metin=0/1 secenek=0/1 tik=-/0/1 neden=...`.
- RSA kaliplari Turkce/Ingilizce/Cince genisletildi; RSA olabilecek pencere kaliplara
  uymazsa `neden="RSA kaliplari eslesmedi"`.
- Ilk algilamada `adbPromptDetected=true`, `adbPromptApproved=false`, bekleme nedeni
  `"RSA penceresi acik (KeepAccessibility)"`; `noteNow` ile `OTO` ntfy mesaji (ayni mesaj
  30 sn dedupe).
- Ekran kilitliyse tiklama yok (`neden="ekran kilitli; tiklama yok"`).
- Onay kutusu ("Her zaman izin ver") en fazla 3 deneme; `ACTION_CLICK` reddedilirse
  `BASARISIZ neden=ACTION_CLICK reddedildi (N/3)`; 3'te tekrar denenmez.
- "Izin Ver" dugmesi en fazla 3 deneme; basarida `adbPromptApproved=true` ve pencere basina
  bir kez tiklama (`onay tiklandi, pencere kapanmasi bekleniyor`), sonra `scheduleSetup`.
- `noteNow` 15 sn ntfy throttle'ini atlar (Trace + `oto_last` her zaman).

### Yeni durum alanlari (GOREV 5)

- `Status.json()`: `dmWrapperPid`, `dmProcessPid`, `dmProcessUid`, `dmLastHb`, `dmHbAge`,
  `dmExitCode`, `dmExitReason`, `dmRestartCount`, `dmLifeState`, `dmErrTail`, `adbWaitReason`,
  `adbPromptDetected`, `adbPromptApproved`, `diagLocalComplete`, `diagAdbComplete`.
- `Status.diag()`: `shellDaemon:` satirina `wrapper= exit= neden= restart= life=`;
  `shellDaemonStderr:` (varsa); `adbBekleme: <neden> prompt=0/1 onay=0/1 taniYerel=0/1
  taniAdb=0/1`; `otoTarama: <oto_scan>` (varsa).
- prefs anahtarlari (`ayar`): `adb_wait_reason`, `adb_prompt_detected`, `adb_prompt_approved`,
  `adb_prompt_pending`, `diag_local_complete`, `diag_adb_complete`, `diag_adb_pending`,
  `diag_adb_start_ms`, `oto_scan`, `dm_*` (yukarida).

### AndroidManifest incelemesi (GOREV 1)

- `AdbHelperService`: `exported=false`, `process=":adb"`, `stopWithTask=false`,
  `foregroundServiceType=dataSync`; `FOREGROUND_SERVICE_DATA_SYNC` + `FOREGROUND_SERVICE`
  izinleri mevcut; `START_STICKY`. Manifest'te daemon'u engelleyen bir kisit yok
  (daemon uygulama sureci degil, `app_process` shell UID).
- Servis/izinler: `KeepAccessibility` `BIND_ACCESSIBILITY_SERVICE` + `erisim_servisi` xml;
  `WRITE_SECURE_SETTINGS`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`,
  `RECEIVE_BOOT_COMPLETED`; `WatchdogReceiver`, `ServiceWatchdog`, `BootReceiver`
  `exported=true`. `allowBackup=false`. `ApkProvider`/`DiagProvider` exported=false.
- APK guncellemesi (`pm install -r`): eski `app_process` sureci eski APK yolunu (`/data/app/
  .../base.apk` eski inode) kullanmaya devam eder; yeni build'e gecis ancak wrapper'in
  daemon'u yeniden baslatmasiyla olur. Wrapper her baslatmada `pm path` tekrar okur; bu
  nedenle `apk=` alani `.life`'a her turda yazilir ve guncelleme sonrasi surec durumu
  `last_ver`/`apk`/`restarts` ile izlenir. Eski APK'nin silinmesi `app_process`'u
  etkilemez (dosya acik kalmis olabilir), ancak yeni sinifa gecis icin yeniden baslatma
  gerekir; `AdbHelperService`/`daemonEnsure` yalniz `alive` bakmaz, APK yolu degisimini
  `daemonQuery` sonrasi `dm_apk` ile gorunur kilar.

### Cihaz adimlari (NOT_TESTED; arac basinda kullanici)

1. PWA → Guncelle → Kur (yeni build). ADB bagliysa `Shell daemon (baslat + durum)`.
2. `Status` / `stat` JSON: `dmAlive:true`, `dmWrapperPid>0`, `dmProcessPid>0`,
   `dmProcessUid:"2000"`, `dmLastHb>0`, `dmHbAge<15`, `dmExitCode:-1`, `dmLifeState:"running"`.
3. ADB istemcisini kes; 10 dk sonra `Status` (uygulama hala acikken veya PWA stat):
   `dmHbAge` artar ama `dmProcessPid` degismeden kalir mi (arac ekraninda `ps -A -o
   PID,PPID,USER,NAME,ARGS | grep nobetci`).
4. `am force-stop io.burkay.kesif`; 5/15/30 dk heartbeat kontrolu.
5. Araci kilitle; 30 dk sonra ADB/status: `dmAlive`, `dmExitCode`, `dmExitReason`,
   `dmRestartCount`, `dmLifeState`, `dmErrTail` ve `/data/local/tmp/nobetci_daemon.life`,
   `.life.prev`, `.state`, `.state.prev`, `.err` icerigi. Basari: daemon 30 dk yasadi;
   olduyse `exit_reason` (signal 9 vb.) ve wrapper'in yeniden baslatmasi kanitlanir.
6. PWA `uykudiag`: ACK hemen gelsin; `UYKU TANISI` yerel rapor 2 dk icinde (ADB yokken bile)
   gelsin; ardindan `UYKU ADB` notu (onay bekleniyor / alinamadi); ADB baglaninca
   `UYKU TANISI (ADB)` + ek raporu olsun. `Status`: `diagLocalComplete:true`,
   `diagAdbComplete` uygun deger, `adbWaitReason`, `adbPromptDetected`.
7. RSA penceresi acikken `Status.diag` icinde `otoTarama:` satiri; `adbPromptDetected:true`,
   `adbPromptApproved` tiklama sonucu; basarisizsa `OTO` ntfy mesajinda neden.

## BYDMate uyarlamasi — wake lock, devir, kamera, ag, olay/kuyruk, komut koprusu

Referans: `scroodge/BYDMate-own` (`CommandDaemon.kt`, `AppSupervisor.kt`, `DiagnosticsHandoff.kt`,
`start_voltflow_cmd.sh`, `BmmCameraGrabber.kt`, `NvFrame.kt`, `CameraSnapshotUpload.kt`,
`DaemonDurableIngress.kt`). Yalniz Nöbetçi'ye uygun bilesenler alindi; bilinmeyen API argumanlari
tahmin edilmedi. **Tumu NOT_TESTED** — cihaz testleri `DEVICE_TEST_MATRIX.md` A–J satirlarinda.

### Daemon cekirdegi (`app/src/main/java/io/burkay/kesif/daemon/`)

- `DaemonConfig` — conf dosyasi (`key=value`, `#` yorum). Varsayilanlar: `park_wake_window_ms`
  1800000 (30 dk), `net_interval_ms` 60000, `http_timeout_ms` 5000, `backoff_base_ms` 5000,
  `backoff_max_ms` 300000, `wifi_keepalive` 0 (acilirsa en fazla 60 sn'de bir), `camera_interval_ms`
  4000, `motion_cooldown_ms` 60000, `motion_sens` 25, `zone_mask` 511, `night_adapt` 1,
  `pre_frames` 2, `post_frames` 3, `event_max` 200, `event_max_bytes` 64 MB, `jpeg_quality` 85,
  `camera_timeout_ms` 6000, `supervisor_interval_ms` 30000, `supervisor_cooldown_ms` 60000,
  `app_alive_ttl_ms` 20000, `app_live_ttl_ms` 5000, `app_stale_ttl_ms` 120000, `app_pkg`
  `io.burkay.kesif`, `handoff_dir` `.../files/diagnostics`, ntfy server/topic. `load()` degerleri
  guvenli araliklara kirpar; bilinmeyen anahtarlar yok sayilir. Degisiklikte `cfg_reloads` artar.
- `ParkWakePolicy` — sınırsız wake lock YOK: park penceresi (en fazla 30 dk) yalnizca guc
  kapanma gozleminde bir kez acilir, ekran acilinca sifirlanir; `shouldHoldWakeLock(now, power,
  interactive, parkedUntil)`; 12V guvenlik siniri; `deepSleepMs`, `backoffMs` (5 sn → 300 sn
  ust sinir), `suspendedSinceLast` (elapsedRealtime - uptimeMillis farki = gercek suspend olcumu),
  `shouldRefreshWifiKeepalive` (opt-in + >= 60 sn).
- `PowerWakeLock` — `ServiceManager.getService("power")` → `IPowerManager$Stub.asInterface` →
  reflection `acquireWakeLock` (>= 6 arguman: IBinder, int PARTIAL_WAKE_LOCK=0x1, tag
  `nobetci_daemon`, pkg `com.android.shell`, null, null, ...) / `releaseWakeLock(token, 0)`;
  olmazsa sysfs fallback (`/sys/power/wake_lock`); `release()` her yolda (shutdown hook, cokme
  olsa bile `finally`/hook) cagrilir. API basarisi AP uyanikligi kaniti degildir; asil kanit
  `interactive` + `suspended_ms` olcumudur. Tanilama `wl_diag` state satirina yazilir.
- `AppBeacon` — uygulamanin yazdigi `nobetci_heartbeat` epoch ms dosyasinin yasi; `isFresh`.
  `NobetciBeacon` (uygulama) 1 sn'de bir tmp+rename ile yazar; uygulama sureci yoksa dosya
  bayatlar → daemon devralir (`takeover=1`).
- `AppSupervisor` — 30 sn'de bir `pidof io.burkay.kesif`; uygulama yoksa veya beacon
  `app_stale_ttl_ms` (120 sn) eskimisse `am start -n io.burkay.kesif/.MainActivity`; 60 sn
  cooldown; `relaunch`, `relaunch_last`.
- `MotionDetector` — 3x3 bolge (zone_mask, 511 = tum bolgeler), parlaklik farki, gece faktoru
  (`night_adapt`), `motion_cooldown_ms` (60 sn) cooldown. `NvFrame` — BYDMate 5120x960 surround
  strip → 2x2 grid 2560x1920 (NV21) + 48x36 luma thumbnail; `stripToGrid`, `lumaThumbGrid`,
  `isSurroundStrip`, `gridWidth/Height`, `nv21Size`.
- `AvmCameraGrabber` / `CameraSource` / `DaemonFrame` — `bmmcamera.jar` PathClassLoader;
  `AVMCamera.open(id)` fallback (bu araçta null olabiliyor; `open()` id=1 yolu); preview
  Proxy ile `enablePreviewCallback(0)` + `startPreview`; strip → grid → `YuvImage` JPEG
  (`jpeg_quality`); `finally` cleanup. Kamera lease: kare alinirken `nobetci_camera_lease`
  epoch ms yazilir; uygulama `Cam.ensureOpen` bu 15 sn TTL icinde kamerayi acmaz (ayni kamerayi
  iki surec acmaz).
- `EventStore` — `events/olay_<ts>/` (`meta.txt` + `olay.jpg`), preRing 2 + postFrames 3 kare,
  `event_max` 200 / `event_max_bytes` 64 MB trim (en az 1 korunur), kuyruk (`queue/`),
  `markSent`; atomik yazim.
- `DaemonNtfy` — gercek HTTP POST/PUT ntfy (`https://ntfy.adminforge.de`, topic
  `nobetci-brky-8k3v7q`), istek zaman asimi `http_timeout_ms`; `NetMonitor` — HTTP
  `/v1/health` erisim testi, `wifiOn` (`settings get global wifi_on`), `cellState`
  (`mDataConnectionState`), WiFi acik ≠ internet; WiFi/LTE ayri; 60 sn aralik + backoff.
- `Shell` — `sh -c` zaman asimli calistirma; `DiagHandoff` — `daemon_log.request` →
  `daemon_log.txt` (son ~200 KB kuyruk), `requestDiag`/`readDiag`.
- `NobetciDaemon` dongusu (5 sn heartbeat): state/log/wakelock, conf reload, suspend olcumu,
  park penceresi + wake lock, beacon + devir, supervisor, DiagHandoff, WiFi keepalive, ag izleme,
  kamera + hareket, preRing/post arsiv, `drainQueue`, `handleAppCommand`. Ek state alanlari:
  `wake_lock`, `wl_backend`, `wl_acquired_ms`, `wl_held_total_ms`, `park_until`,
  `park_remaining_sec`, `interactive`, `suspended_ms`, `suspended_frozen_ms`, `suspend_reports`,
  `app_beacon_age`, `app_alive`, `takeover`, `camera`, `camera_frames`, `camera_fails`,
  `camera_last_bytes`, `camera_last_ms`, `camera_last_capture_ms`, `motion_triggers`, `events`,
  `queued`, `queue_sent`, `queue_last_bytes`, `net_http`, `net_wifi`, `net_lte`, `net_fails`,
  `net_next_ms`, `wifi_keepalive`, `wifi_keepalive_last_ms`, `relaunch`, `relaunch_last`,
  `supervisor`, `handoffs`, `cfg_reloads`, `wl_diag`, `app_cmd`, `app_cmd_count`.
- Komut koprusu: `/storage/emulated/0/Android/data/io.burkay.kesif/files/nobetci_daemon.cmd`
  (`komut\n<epochMs>\n`; `durum`/`foto`) → daemon `nobetci_daemon.result`
  (`<stamp>\n<res>\n`; `ok durum alindi` / `ok foto WxH NB sure=Nms ntfy=...` / `hata: ...`).
  `foto` alinirken lease yazilir, ntfy'ye kare gonderilir, kuyruk/olay deposuna eklenir.

### Launcher (`tools/nobetci_daemon.sh` + asset kopyasi, birebir ayni, LF)

- `app_process ... --conf=$CONF --wrapper=$WRAPPER &` arka plan; watcher subshell 30 sn'de bir
  `pm path` APK degisimi → TERM/KILL → yeni APK'dan respawn (`apk=` guncellenir).
- `copy_app_conf`: her turda + watcher'da
  `/storage/emulated/0/Android/data/io.burkay.kesif/files/nobetci_daemon.conf.app` →
  `/data/local/tmp/nobetci_daemon.conf` (sahiplik/izin uygulama yazdiysa okunur; okunamazsa
  eski conf kalir).
- Log > 5 MB → `.log.1` (truncate yok); daemon ici rotasyon 512 KB (eski davranis korunur).
- Restart 3 sn / 30 dk'da 3; `device_config put activity_manager max_phantom_processes
  2147483647`; stray daemon kill; `status` onceki alanlar + yeni state alanlari.

### Uygulama tarafi

- `NobetciApp.onCreate`: `Cam.init(app)` + `NobetciBeacon.start(app)` (uygulama canli sinyali).
- `DaemonBridge`: `CONF_APP`, `CONF` (`/data/local/tmp/nobetci_daemon.conf`), `CMD_FILE`,
  `RESULT_FILE`, `LEASE_FILE` (`nobetci_camera_lease`), `DIAG_DIR`, `buildConf` (prefs `ayar`:
  `daemon_wake_lock`, `daemon_net`, `daemon_wifi_keepalive`, `daemon_motion`, `daemon_supervisor`,
  `daemon_park_dk` 1..30, `daemon_cam_ms` >= 1000, `sens`, `Motion.zoneMask`, `night_adapt`,
  ntfy prefs; pre=2 post=3 sabit), `writeConf`, `requestDiag`, `readDiag`, `sendCommand`,
  `readResult`, `cameraLeaseActive` (15 sn TTL), `summary`.
- `Cam.ensureOpen`: `DaemonBridge.cameraLeaseActive(appContext)` ise AVM acmaz; `BydAvm.init()`
  bir kez; `ready()` + `openFirst()`.
- `AdbHelper.daemonDeploy`: script push + chmod sonrasi `DaemonBridge.writeConf(c)` ve conf
  dosyasini `/data/local/tmp/nobetci_daemon.conf` yoluna push + `chmod 600`.
  `daemonQuery`: `daemonKvAny` ile tum yeni state alanlari prefs `dm_*`; ozet metne `Guc:` satiri.
- `Status.json()`: 25 yeni `dm*` alani (matriste listeli); `Status.diag()` `shellDaemonGuc:` satiri.
- `ControlLoop`: `dfoto` (daemon `foto` → 14 sn result polling → ntfy `DAEMON FOTO` +
  `finishAsync`) ve `dlog` (`requestDiag` → 8x800 ms `readDiag` → ntfy `DAEMON LOG` +
  `finishAsync`); `accepted()` ile EXECUTING.
- `docs/index.html`: Sistem panelinde `daemonFotoBtn` ve `daemonLogBtn` (+ `daemonHint`);
  `docs/sw.js` CACHE `nobetci-v31` (eski ID/JS korundu).

### Test ve durum

- Yerel: `:app:testDebugUnitTest` (93 test: `NobetciDaemonTest` + `DaemonCoreTest` 13 test) ve
  `:app:assembleDebug` **BUILD SUCCESSFUL**; `ci_guard` gecti.
- **Cihaz testleri YAPILMADI / NOT_TESTED** — bu makinede arac ADB'si/agi yok. A–J satirlari
  `DEVICE_TEST_MATRIX.md`'de; hiçbir davranis (wake lock, suspend, kilitliyken kamera, LTE,
  bildirim) cihazda dogrulanmis sayilmaz.
