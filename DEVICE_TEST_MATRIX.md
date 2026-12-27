# DEVICE_TEST_MATRIX

Durum kodlari: GECTI / KALDI / NOT_TESTED. Cihaz testleri bu makineden yapilamaz
(arac ADB'si ve agi erisilebilir degil); asagidaki cihaz satirlari **NOT_TESTED**'dir.
Uygulama icinden `ADB menusu → Shell daemon (baslat + durum)` ve `Status` alanlari
(`dmAlive`, `dmPid`, `dmUid`, `dmHb`, `dmAgo`, `dmTail`, `dmWrapperPid`, `dmProcessPid`,
`dmProcessUid`, `dmLastHb`, `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`,
`dmLifeState`, `dmErrTail`, `adbWaitReason`, `adbPromptDetected`, `adbPromptApproved`,
`diagLocalComplete`, `diagAdbComplete`) kullanilir. BYDMate uyarlamasiyla eklenen
Status alanlari: `dmWakeLock`, `dmWlBackend`, `dmParkRemainingSec`, `dmSuspendedMs`,
`dmSuspendedFrozenMs`, `dmSuspendReports`, `dmAppAlive`, `dmAppBeaconAge`, `dmTakeover`,
`dmCameraState`, `dmCameraFrames`, `dmCameraFails`, `dmCameraLastBytes`,
`dmCameraLastCaptureMs`, `dmMotionTriggers`, `dmEvents`, `dmQueued`, `dmQueueSent`,
`dmNetHttp`, `dmNetWifi`, `dmNetLte`, `dmNetFails`, `dmRelaunch`, `dmHandoffs`, `dmAppCmd`.
(PWA dugmeleri: `Daemon fotoğrafı (shell)` = `dfoto`, `Daemon tanı logu` = `dlog`.)

## Asama 1 — daemon yasami (wake lock yok)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| T1.1 | Baslatma | ADB menusu → Shell daemon; `Status` | `dmAlive:true`, `dmUid:"2000"`, `dmPid>0`, `dmVer:"1"` | NOT_TESTED |
| T1.2 | Shell UID kaniti | `ps -A -o PID,UID,NAME | grep nobetci` | UID `2000 (shell)`, ad `nobetci_shell_daemon` | NOT_TESTED |
| T1.3 | 10 dk heartbeat | 10 dk bekle; `dmHb` artar, `dmAgo<15` | ~120 heartbeat, log satirlari 5 sn arayla | NOT_TESTED |
| T1.4 | `am force-stop` dayanikliligi | `am force-stop io.burkay.kesif`; `status` | Daemon yasamaya devam eder, `alive=1`, `hb` artar | NOT_TESTED |
| T1.5 | ADB kopunca devam | ADB'yi kes (WiFi/helper durunca); tekrar baglan → `status` | Ayni PID, `hb` kesintisiz artmis | NOT_TESTED |
| T1.6 | Kilit / kapanma sonrasi | Araci kilitle; uyandiktan sonra `status` | Daemon'un akibeti kaydedilir (yasadi veya AP suspend ile durdu); `dmTail` kanit | NOT_TESTED |
| T1.7 | Kontrollu stop | `Shell daemon durdur` | `alive=0`, `.pid` yok, **`.state` korunur** (son kanit), `.life` state=stopped, logda kapanis satiri | NOT_TESTED |
| T1.8 | Tek kopya | Baslatmayi iki kez cagir; `start` | `already running pid=...`; tek surec | NOT_TESTED |
| T1.9 | Log siniri | Uzun sure / buyuk log | daemon 512 KB'ta, launcher 5 MB'ta `nobetci_daemon.log.1`'e dondurur (truncate yok) | NOT_TESTED |
| T1.10 | APK tazeleme | Guncelleme + yeniden baslatma | Yeni APK yolu loga yazilir, `.life` `apk=` guncellenir, daemon yeniden baslar | NOT_TESTED |

## GOREV 1-5 — olum teshisi, ADB/RSA, yeni durum alanlari (NOT_TESTED)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| G1.1 | Wrapper/PID ayrimi | `Shell daemon`; `Status` | `dmWrapperPid`, `dmProcessPid`, `dmProcessUid:"2000"`, `dmLifeState:"running"` dolu | NOT_TESTED |
| G1.2 | Olum sonrasi kanit korunur | Daemon oldukten sonra `sh nobetci_daemon.sh status`; dosyalari oku | `.state`, `.state.prev`, `.pid.prev`, `.life`, `.err` mevcut; `.life` exit_code/exit_reason/restarts dolu | NOT_TESTED |
| G1.3 | Stderr kaybi yok | Cikis/cokme sonrasi `tail /data/local/tmp/nobetci_daemon.err` | Onceki stderr satirlari korunmus (append); 64 KB ustu `.err.1` | NOT_TESTED |
| G1.4 | Ani olum nedeni | Daemon/wrapper oldurilup status | `exit_reason="signal 9 (rc=137)..."` veya `"wrapper/daemon aniden oldu..."`; restart sayaci artar | NOT_TESTED |
| G2.1 | ADB kesilince 30 dk | ADB istemcisini kes, 30 dk bekle, `am force-stop` sonrasi heartbeat | `dmProcessPid` ayni, `dmLastHb`/`dmHbAge` ilerler; 30 dk sonunda yasam | NOT_TESTED |
| G2.2 | Force-stop dayanikliligi | `am force-stop io.burkay.kesif`; heartbeat | Daemon ayni PID ile devam eder | NOT_TESTED |
| G2.3 | Kilit sonrasi | Araci kilitle; 30 dk sonra status | Yasadiysa `dmAlive`; olduyse `dmExitCode`/`dmExitReason`/`dmRestartCount` kanit | NOT_TESTED |
| G2.4 | Wrapper restart | Daemon'u oldur (`kill -9`); 10 sn sonra status | `dmRestartCount` artar, yeni `dmProcessPid`, wrapper ayni | NOT_TESTED |
| G3.1 | uykudiag hemen | PWA → Uyku tanisi (ADB kapali/onaysiz) | `UYKU TANISI` yerel rapor 2 dk icinde gelir; ACK gecikmez | NOT_TESTED |
| G3.2 | ADB arka plan | Ayni anda `UYKU ADB` notu | `onay bekleniyor` veya `ADB tanisi alinamadi`; `diagLocalComplete:true`, `diagAdbComplete:false` | NOT_TESTED |
| G3.3 | Sonradan baglanma | ADB baglaninca | `UYKU TANISI (ADB)` + ek; `diagAdbComplete:true`, `adbWaitReason:""` | NOT_TESTED |
| G3.4 | Bloklama yok | uykudiag sirasinda PWA `stat`/`komut` | Kontrol dongusu ve watchdog cevap verir; 120 sn bekleme yok | NOT_TESTED |
| G4.1 | RSA tani satiri | RSA penceresi acik; `Status` / diag | `otoTarama: pkg= pencere= kilit= erisim=1 metin=1 secenek=.. tik=.. neden=..` | NOT_TESTED |
| G4.2 | Her zaman izin ver | RSA penceresi; OTO | `RSA 'Her zaman izin ver' tiklandi: true ...`; `adbPromptApproved:true` | NOT_TESTED |
| G4.3 | Basarisiz tiklama | Kutu tiklanamazsa | `BASARISIZ neden=ACTION_CLICK reddedildi (N/3)`; 3'ten sonra tekrar yok, `OTO` mesaji | NOT_TESTED |
| G4.4 | Kilitli ekran | RSA penceresi kilitliyken | Tiklama yok; `neden=ekran kilitli; tiklama yok` | NOT_TESTED |
| G5.1 | Yeni alanlar | `stat` JSON | `dmWrapperPid`, `dmProcessPid`, `dmProcessUid`, `dmLastHb`, `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`, `adbWaitReason`, `adbPromptDetected`, `adbPromptApproved`, `diagLocalComplete`, `diagAdbComplete` mevcut | NOT_TESTED |

## Asama 2 — guc / wake lock (Asama 1 gectikten sonra)

| ID | Test | Beklenen | Durum |
|---|---|---|---|
| T2.1 | `ServiceManager("power")` erisimi | IBinder alinir; `IPowerManager` imzasi runtime'da eslesir | NOT_TESTED |
| T2.2 | `PARTIAL_WAKE_LOCK` acquire/release 30 sn / 2 dk / 10 dk | `dumpsys power` wake lock listesinde gorunur, birakinca kaybolur | NOT_TESTED |
| T2.3 | AP suspend olcumu | `elapsedRealtime - uptimeMillis` farki sure boyunca artmaz | NOT_TESTED |
| T2.4 | Acil kapatma / sure siniri | Daemon cokse bile kilit serbest kalir | NOT_TESTED |
| T2.5 | 12V bilinmiyorsa guvenli davranis | Pil telemetrisi sifirsa "guvenli" denmez, kayit dusulur | NOT_TESTED |

## BYDMate uyarlamasi — A-J kabul testleri (wake lock + kamera + ag + bildirim)

Tumu **NOT_TESTED** (bu makineden arac ADB'si/agi yok; kullanici arac basinda uygular).
Baslatma: `ADB menusu → Shell daemon (baslat + durum)` (conf `/data/local/tmp/nobetci_daemon.conf`
uygulama ayarlarindan push edilir). Varsayilanlar: wake lock acik (30 dk park penceresi, 12V
guvenlik siniri), ag izleme acik, hareket acik, supervisor acik, WiFi keepalive kapali.

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| A.1 | Shell UID yasam | `Shell daemon`; 10 dk bekle; `Status` | `dmAlive:true`, `dmUid:"2000"`, `dmWakeLock:"1"`, `dmWlBackend` (`binder`/`sysfs`/`hata`), `dmThread` yoksa state `wake_lock=1`, `dmParkRemainingSec` bagliysa `0`, `dmHb` artar | NOT_TESTED |
| A.2 | Devir (takeover) | Uygulama acikken `dmAppAlive:"1"`, `dmAppBeaconAge<5000`; `am force-stop io.burkay.kesif` → 20 sn bekle | Beacon bayatlar; `dmAppAlive:"0"`, `dmTakeover:"1"`, `dmCameraState` `kapali`dan `acik`a gecer, `dmCameraFrames` artar | NOT_TESTED |
| A.3 | APK tazeleme | Yeni APK kur, `Shell daemon`; 30 sn bekle | Watcher eski daemon'u TERM/KILL edip yeni APK'dan respawn eder; log `apk=` yeni yol; `dmAlive:true` | NOT_TESTED |
| B.1 | Force-stop sonrasi yasam | `am force-stop io.burkay.kesif`; 5/15/30 dk sonra `Status` | Ayni `dmProcessPid`, `dmHbAge<15`, daemon `alive=1`; uygulama kapaliyken daemon kamerayi devralir | NOT_TESTED |
| B.2 | Force-stop sonrasi olay/kuyruk | Uygulama kapali, hareket tetikle; telefonda ntfy | `daemon_events` altinda `olay_<ts>/meta.txt` + kare; `dmMotionTriggers>0`, `dmEvents>0`; ntfy `DAEMON OLAY` bildirimi | NOT_TESTED |
| C.1 | ADB kesilince yasam | ADB istemcisini kes; 30 dk bekle; tekrar baglan → `status` | Ayni PID, `hb` artar; `alive=1`; uygulama `dmAlive` sorgu yasi nedeniyle false olabilir ama daemon yasar | NOT_TESTED |
| C.2 | ADB yokken komut kuyrugu | ADB kapaliyken PWA `dfoto`/`dlog` | Komut dosya uzerinden daemon'a ulasir (`nobetci_daemon.cmd`); `dfoto` → ntfy `DAEMON FOTO` yaniti (`ok foto WxH ...` veya `hata: ...`); `dlog` → `DAEMON LOG` handoff | NOT_TESTED |
| D.1 | Binder wake lock | `Status`: `dmWakeLock:"1"`, `dmWlBackend`; `dumpsys power | grep nobetci_daemon` (shell) | `PARTIAL_WAKE_LOCK 'nobetci_daemon'` listelenir; paket `com.android.shell` | NOT_TESTED |
| D.2 | 30 dk park penceresi | Araci kilitle; `dmParkRemainingSec` azalir; 30 dk sonra | Pencere bitince wake lock birakilir (`dmWakeLock:"0"`), kisa sure sonra tekrar kilitlenme yeni pencere ACAR (gozlem: pencere uzatilmaz); `dumpsys power` temiz | NOT_TESTED |
| D.3 | 12V guvenlik siniri | Pil telemetrisi okunamazsa | Daemon "guvenli" demez; logda `12V bilinmiyor`/guvenlik notu; 30 dk ust siniri asilmaz | NOT_TESTED |
| E.1 | AP suspend olcumu | Park penceresi acikken 10 dk: `/proc/uptime` ilk alan vs `elapsedRealtime` | `dmSuspendedMs` artmaz (fark ~0); `dmSuspendReports` yalniz rapor; suspend varsa gercek deger yazilir | NOT_TESTED |
| E.2 | Pencere sonrasi suspend | Pencere bittikten sonra 10 dk | `dmSuspendedMs` artar; daemon uyandiginda `dmHb` ilerler; kanit log satiri | NOT_TESTED |
| F.1 | WiFi acik ama internet yok | WiFi'yi kapat / DNS'i kitle; `dmNetWifi`, `dmNetHttp` | `dmNetWifi:"1"` ama `dmNetHttp:"hata"`; backoff 5→10→...→300 sn; her 60 sn'de gereksiz komut yok | NOT_TESTED |
| F.2 | WiFi / LTE ayrimi | WiFi kapat, LTE ver | `dmNetWifi:"0"`, `dmNetLte` `bagli`/`kapali`; `dmNetHttp:"ok"` LTE uzerinden | NOT_TESTED |
| F.3 | Gercek HTTP (ntfy) | `dfoto` veya olay tetikle; telefonda ntfy | Telefon ntfy bildirimi gelir (sahte "ok" degil gercek HTTP 2xx); `dmQueueSent` artar | NOT_TESTED |
| F.4 | WiFi keepalive opsiyonel | Ayar `daemon_wifi_keepalive` acik | En fazla 60 sn'de bir Wi-Fi keepalive; kapaliyken hic cagrilmaz; `wifi_keepalive` state alani | NOT_TESTED |
| G.1 | Shell UID kamera (kontak acik) | `dfoto` (uygulama kapali/devir) | `ok foto WxH NB sure=Nms ntfy=...`; `dmCameraState:"acik"`, `dmCameraFrames` artar, `dmCameraLastBytes>0`, `dmCameraLastCaptureMs` olculur; ntfy `DAEMON FOTO` ekli | NOT_TESTED |
| G.2 | Kamera lease (app aciksa) | Uygulama canli, `dfoto` | Uygulama AVM'yi acik tutar; `nobetci_camera_lease` yazilmaz; `DaemonBridge.cameraLeaseActive` ile `Cam.ensureOpen` cakismaz | NOT_TESTED |
| G.3 | Kamera hatasi | Kamera izinli degil / AVMCamera null | `hata: ...` result; `dmCameraFails` artar; ntfy'ye dürüst hata; uygulama cokmez | NOT_TESTED |
| H.1 | Kilitliyken kamera | Araci kilitle (kayit oncesi), `dfoto` | Kilitliyken kare alinirsa `ok foto ...`; alinamazsa `hata:` ve neden; varsayilmaz, olculur | NOT_TESTED |
| H.2 | Kilitliyken hareket+ kayit | Kilitli, hareket tetikle (kapi/el) | `olay_<ts>` klasorunde `olay.jpg` + `meta.txt`; preRing 2 + postFrames 3 kare; `dmEvents` artar | NOT_TESTED |
| I.1 | Hareket algilama | Uygulama kapali, daemon devirde; hareketli nesne | `dmMotionTriggers` artar; cooldown 60 sn icinde tekrar yok; gece adapt acikken esik uyarlanir | NOT_TESTED |
| I.2 | Bolge maskesi | PWA ayar `Motion.zoneMask` degistir; `Shell daemon` | Conf reload (`dmCfgReloads` artar); maskelenmis bolgede hareket tetiklemez | NOT_TESTED |
| J.1 | Telefon bildirimi | Hareket tetikle; telefonda ntfy/PWA | ntfy bildirimi (baslik/ek) gelir; PWA'da olay/kuyruk senkronu; `dmQueueSent` artar | NOT_TESTED |
| J.2 | Olay/kuyruk sinirlari | 200+ olay veya 64 MB asimi (simulasyon) | `trimEvents` en eski olaylari siler, en az 1 korur; kuyruk gonderilenleri temizler | NOT_TESTED (birim testleri kismi) |
| J.3 | Supervisor relaunch | Uygulama kabuktan kaldirilmis (beacon bayat); 30 sn+ | `dmRelaunch` artar (`am start -n io.burkay.kesif/.MainActivity`); cooldown 60 sn; `dmHandoffs` artar | NOT_TESTED |
| J.4 | Diag handoff | PWA `dlog` veya uygulama `requestDiag` | `diagnostics/daemon_log.request` → `daemon_log.txt` (<= 200 KB kuyruk); ntfy `DAEMON LOG`; `dmHandoffs` artar | NOT_TESTED |

## Asama 3-5 (ozet)

- Ag/WiFi: salt okunur ag erisimi testi (WiFi ayarlarina dokunulmaz) — NOT_TESTED.
- Kamera/olay/klip/bildirim/PWA: `DAEMON_ALIVE`, `AP_AWAKE`, `NETWORK_ONLINE`,
  `CAMERA_STREAMING`, `EVENT_DETECTED`, `CLIP_SAVED`, `NOTIFICATION_SENT`,
  `REMOTE_VIEW_AVAILABLE` ayri ayri olculur — NOT_TESTED.
- Kararlilik: 6 saatlik park testi (uyaniklik + kare + uctan uca olay) — NOT_TESTED.
