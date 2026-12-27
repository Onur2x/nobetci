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
