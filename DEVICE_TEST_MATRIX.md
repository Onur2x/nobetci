# DEVICE_TEST_MATRIX

Durum kodlari: GECTI / KALDI / NOT_TESTED. Cihaz testleri PC'den yapilamaz
(arac ADB'si ile PC arasinda baglanti yok); bulgular aractaki uygulamanin ntfy
`DURUM` / `DAEMON LOG` mesajlarindan ve uygulama ici ADB (`127.0.0.1:5555`)
ciktisindan okunur. **31.12.2026** tarihli gozlemler (build-121..124, commit
`eb8be47`..`5d62848`) islendi; `KALDI` satirlarin duzeltmesi `c5e871f` sonrasi
build ile **NOT_TESTED**'dir. `GECTI (dolayli)` = beklenen kanit dosyasi degil,
daemon log/state satiri veya ntfy yaniti goruldu.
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
| T1.1 | Baslatma | ADB menusu → Shell daemon; `Status` | `dmAlive:true`, `dmUid:"2000"`, `dmPid>0`, `dmVer:"2"` | GECTI (31.12: pid 8892/24433, uid 2000, ver=2; `dmVer` "2") |
| T1.2 | Shell UID kaniti | `ps -A -o PID,UID,NAME | grep nobetci` | UID `2000 (shell)`, ad `nobetci_shell_daemon` | GECTI (dolayli: `dmUid`/`dmProcessUid`="2000", launcher `/proc` cmdline dogrulamasi; `ps` ciktisi gorulmedi) |
| T1.3 | 10 dk heartbeat | 10 dk bekle; `dmHb` artar, `dmAgo<15` | ~120 heartbeat, log satirlari 5 sn arayla | GECTI (hb 435'e kadar ilerledi, `hb n=..` satirlari ~5 sn arayla) |
| T1.4 | `am force-stop` dayanikliligi | `am force-stop io.burkay.kesif`; `status` | Daemon yasamaya devam eder, `alive=1`, `hb` artar | NOT_TESTED (yalniz son kullanicilardan kaydirma denendi) |
| T1.5 | ADB kopunca devam | ADB'yi kes (WiFi/helper durunca); tekrar baglan → `status` | Ayni PID, `hb` kesintisiz artmis | NOT_TESTED |
| T1.6 | Kilit / kapanma sonrasi | Araci kilitle; uyandiktan sonra `status` | Daemon'un akibeti kaydedilir (yasadi veya AP suspend ile durdu); `dmTail` kanit | GECTI (dolayli: 30 dk park penceresi wake lock logu 17:03:06→17:32:22; gece boyu daemon donmus, hb sabit) |
| T1.7 | Kontrollu stop | `Shell daemon durdur` | `alive=0`, `.pid` yok, **`.state` korunur** (son kanit), `.life` state=stopped, logda kapanis satiri | GECTI (donmus daemon'u `daemonStop`→`daemonStart` ile degistirdi; logda `korunan onceki state: pid=...`; `.life` state=stopped gorulmedi) |
| T1.8 | Tek kopya | Baslatmayi iki kez cagir; `start` | `already running pid=...`; tek surec | NOT_TESTED |
| T1.9 | Log siniri | Uzun sure / buyuk log | daemon 512 KB'ta, launcher 5 MB'ta `nobetci_daemon.log.1`'e dondurur (truncate yok) | NOT_TESTED (log 463 KB goruldu, rotasyon tetiklenmedi) |
| T1.10 | APK tazeleme | Guncelleme + yeniden baslatma | Yeni APK yolu loga yazilir, `.life` `apk=` guncellenir, daemon yeniden baslar | GECTI (build-122/123/124 kurulumunda yeni daemon yeni apk yoluyla basladi) |

## GOREV 1-5 — olum teshisi, ADB/RSA, yeni durum alanlari (NOT_TESTED)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| G1.1 | Wrapper/PID ayrimi | `Shell daemon`; `Status` | `dmWrapperPid`, `dmProcessPid`, `dmProcessUid:"2000"`, `dmLifeState:"running"` dolu | GECTI (wrapper 27564/8719/756, process 27616/8892/1219/24433, uid 2000, life running) |
| G1.2 | Olum sonrasi kanit korunur | Daemon oldukten sonra `sh nobetci_daemon.sh status`; dosyalari oku | `.state`, `.state.prev`, `.pid.prev`, `.life`, `.err` mevcut; `.life` exit_code/exit_reason/restarts dolu | GECTI (dolayli: handoff `.life` ve `.err` (0 bayt) gosterdi; `exit_reason="wrapper/daemon aniden oldu (onceki life=running, cikis kaydi yok)"`; exit_code=-1) |
| G1.3 | Stderr kaybi yok | Cikis/cokme sonrasi `tail /data/local/tmp/nobetci_daemon.err` | Onceki stderr satirlari korunmus (append); 64 KB ustu `.err.1` | NOT_TESTED (`.err` 0 bayt, cokme izi yok) |
| G1.4 | Ani olum nedeni | Daemon/wrapper oldurilup status | `exit_reason="signal 9 (rc=137)..."` veya `"wrapper/daemon aniden oldu..."`; restart sayaci artar | KALDI: aciklanamayan ani olumler (pid 1219, 24433 ~2 dk sonra; 27863, 8892) `wrapper/daemon aniden oldu` + `exit_code=-1 restarts=0` yaziyor, neden (signal/kill/OOM) yok. Logda son tur/kapanis satiri yok; kok neden NOT_TESTED |
| G2.1 | ADB kesilince 30 dk | ADB istemcisini kes, 30 dk bekle, `am force-stop` sonrasi heartbeat | `dmProcessPid` ayni, `dmLastHb`/`dmHbAge` ilerler; 30 dk sonunda yasam | NOT_TESTED (ADB kopunca 45 sn'lik `ConnQuick` yeniden baglaniyor; 30 dk kesinti denenmedi) |
| G2.2 | Force-stop dayanikliligi | `am force-stop io.burkay.kesif`; heartbeat | Daemon ayni PID ile devam eder | NOT_TESTED (kaydirma ile kapatma denendi; daemon yasadi, uygulama supervisor ile geri acildi; 01.01: supervisor `am start` MainActivity/ekran aciyordu — artik `am broadcast START_BACKGROUND` arka plan baslatma yapiliyor, UI acilmamasi cihazda NOT_TESTED) |
| G2.3 | Kilit sonrasi | Araci kilitle; 30 dk sonra status | Yasadiysa `dmAlive`; olduyse `dmExitCode`/`dmExitReason`/`dmRestartCount` kanit | NOT_TESTED (gece: daemon uyandi, 30 dk pencere logu var; kilit sonrasi canli `status` gorulmedi) |
| G2.4 | Wrapper restart | Daemon'u oldur (`kill -9`); 10 sn sonra status | `dmRestartCount` artar, yeni `dmProcessPid`, wrapper ayni | NOT_TESTED (30.12'de yeniden baslama gozlendi, `dmRestartCount` 0 kaldi) |
| G3.1 | uykudiag hemen | PWA → Uyku tanisi (ADB kapali/onaysiz) | `UYKU TANISI` yerel rapor 2 dk icinde gelir; ACK gecikmez | GECTI (dolayli: `UYKU`/`UYKU TANISI` ntfy'de geldi, sure olculmedi) |
| G3.2 | ADB arka plan | Ayni anda `UYKU ADB` notu | `onay bekleniyor` veya `ADB tanisi alinamadi`; `diagLocalComplete:true`, `diagAdbComplete:false` | GECTI (dolayli: `diagLocalComplete:true`, `diagAdbComplete:false`, `adbWaitReason:"onay bekleniyor (4dk)"`) |
| G3.3 | Sonradan baglanma | ADB baglaninca | `UYKU TANISI (ADB)` + ek; `diagAdbComplete:true`, `adbWaitReason:""` | GECTI (dolayli: 16:19:47 TR RSA 'Her zaman izin ver' tiklandi, sonra `adbLast:"bagli 127.0.0.1:5555"`, `diagAdbComplete:true`; ek gelmedi) |
| G3.4 | Bloklama yok | uykudiag sirasinda PWA `stat`/`komut` | Kontrol dongusu ve watchdog cevap verir; 120 sn bekleme yok | NOT_TESTED |
| G4.1 | RSA tani satiri | RSA penceresi acik; `Status` / diag | `otoTarama: pkg= pencere= kilit= erisim=1 metin=1 secenek=.. tik=.. neden=..` | NOT_TESTED |
| G4.2 | Her zaman izin ver | RSA penceresi; OTO | `RSA 'Her zaman izin ver' tiklandi: true ...`; `adbPromptApproved:true` | GECTI (dolayli: 31.12 09:56:59 `RSA 'Izin Ver' tiklandi: true pkg=com.android.systemui pencere=Gezinme çubuğu`; `adbPromptApproved:true`) |
| G4.3 | Basarisiz tiklama | Kutu tiklanamazsa | `BASARISIZ neden=ACTION_CLICK reddedildi (N/3)`; 3'ten sonra tekrar yok, `OTO` mesaji | NOT_TESTED |
| G4.4 | Kilitli ekran | RSA penceresi kilitliyken | Tiklama yok; `neden=ekran kilitli; tiklama yok` | NOT_TESTED |
| G5.1 | Yeni alanlar | `stat` JSON | `dmWrapperPid`, `dmProcessPid`, `dmProcessUid`, `dmLastHb`, `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`, `adbWaitReason`, `adbPromptDetected`, `adbPromptApproved`, `diagLocalComplete`, `diagAdbComplete` mevcut | GECTI (DURUM JSON'da alanlar goruldu) |

## Asama 2 — guc / wake lock (Asama 1 gectikten sonra)

| ID | Test | Beklenen | Durum |
|---|---|---|---|
| T2.1 | `ServiceManager("power")` erisimi | IBinder alinir; `IPowerManager` imzasi runtime'da eslesir | GECTI: log `wakelock IPowerManager ready: android=10 sdk=29 acquire(IBinder,int,String,String,WorkSource,String) release(IBinder,int) acquire_args=6` |
| T2.2 | `PARTIAL_WAKE_LOCK` acquire/release 30 sn / 2 dk / 10 dk | `dumpsys power` wake lock listesinde gorunur, birakinca kaybolur | GECTI (dolayli: `wakelock acquire OK via IPowerManager` 17:03:06, `release OK` 17:32:22 sure=1756sn; `dumpsys power` ciktisi gorulmedi) |
| T2.3 | AP suspend olcumu | `elapsedRealtime - uptimeMillis` farki sure boyunca artmaz | NOT_TESTED (state `suspended_ms=28943122` hep ayni; suspend raporu yok) |
| T2.4 | Acil kapatma / sure siniri | Daemon cokse bile kilit serbest kalir | KALDI olabilir: build-124 daemon 18:27:45 acquire, 18:30 civari oldu, logda release yok (`wl=1` state'te kaldi). Oneri: daemon baslarken eski `nobetci_daemon` kilidini `IPowerManager.releaseWakeLock` ile birakmak; NOT_TESTED (kesin degil) |
| T2.5 | 12V bilinmiyorsa guvenli davranis | Pil telemetrisi sifirsa "guvenli" denmez, kayit dusulur | NOT_TESTED (logda 12V notu gorulmedi) |

## BYDMate uyarlamasi — A-J kabul testleri (wake lock + kamera + ag + bildirim)

Tumu **NOT_TESTED** (bu makineden arac ADB'si/agi yok; kullanici arac basinda uygular).
Baslatma: `ADB menusu → Shell daemon (baslat + durum)` (conf `/data/local/tmp/nobetci_daemon.conf`
uygulama ayarlarindan push edilir). Varsayilanlar: wake lock acik (30 dk park penceresi, 12V
guvenlik siniri), ag izleme acik, hareket acik, supervisor acik, WiFi keepalive kapali.

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| A.1 | Shell UID yasam | `Shell daemon`; 10 dk bekle; `Status` | `dmAlive:true`, `dmUid:"2000"`, `dmWakeLock:"1"`, `dmWlBackend` (`IPowerManager`), `dmParkRemainingSec` bagliysa `0`, `dmHb` artar | GECTI (dolayli: pid 8892 hb 629+, uid 2000, `dmWlBackend=IPowerManager`, `dmParkRemainingSec=0` ekran acikken; canli pencerede wl=1) |
| A.2 | Devir (takeover) | Uygulama acikken `dmAppAlive:"1"`, `dmAppBeaconAge<5000`; uygulamayi kaydirarak kapat → 20 sn bekle | Beacon bayatlar; `dmAppAlive:"0"`, `dmTakeover:"1"`, `dmCameraState` `hata`/`acik`, `dmCameraFrames` artar | KISMI: devralma calisti (18:27 TR `devralma: uygulama beacon yok ...`, takeover=1, kamera denendi, camera_fails=7) ama kare alinamadi ve kapatma isareti yazilmayinca supervisor uygulamayi `am start` ile geri acti (`relaunch=1`). Yedek `markIfTaskGone` duzeltmesi `c5e871f` sonrasi NOT_TESTED |
| A.3 | APK tazeleme | Yeni APK kur, `Shell daemon`; 30 sn bekle | Watcher eski daemon'u TERM/KILL edip yeni APK'dan respawn eder; log `apk=` yeni yol; `dmAlive:true` | GECTI (dolayli: 31.12 build-122/123/124 kurulunca yeni daemon yeni apk yoluyla basladi; watcher once eski donuk daemon'u `korunan onceki state` ile durdurdu) |
| B.1 | Force-stop sonrasi yasam | `am force-stop io.burkay.kesif`; 5/15/30 dk sonra `Status` | Ayni `dmProcessPid`, `dmHbAge<15`, daemon `alive=1`; uygulama kapaliyken daemon kamerayi devralir | NOT_TESTED (`am force-stop` denenmedi; kaydirma sonrasi pi 24433 ~2 dk sonra `aniden oldu`) |
| B.2 | Force-stop sonrasi olay/kuyruk | Uygulama kapali, hareket tetikle; telefonda ntfy | `daemon_events` altinda `olay_<ts>/meta.txt` + kare; `dmMotionTriggers>0`, `dmEvents>0`; ntfy `DAEMON OLAY` bildirimi | NOT_TESTED (kare alinamadigi icin hareket tetiklenmedi; `On hareket` ntfy mesajlari uygulama kaynakli) |
| C.1 | ADB kesilince yasam | ADB istemcisini kes; 30 dk bekle; tekrar baglan → `status` | Ayni PID, `hb` artar; `alive=1` | NOT_TESTED (gece ADB yoktu, daemon donmus/olmus; ayirt edilemedi) |
| C.2 | ADB yokken komut kuyrugu | ADB kapaliyken PWA `dfoto`/`dlog` | Komut dosya uzerinden daemon'a ulasir (`nobetci_daemon.cmd`); `dfoto` → ntfy `DAEMON FOTO` (`hata: uygulama canli ...` veya `ok foto ...`); `dlog` → `DAEMON LOG` duz mesaj parcalari | GECTI (dolayli: `dfoto`→`hata: uygulama canli (kamera uygulamada)`; `dlog`→9 parca duz mesaj; ancak `dfoto` ACK'si `ok:false FAILED why yanit yok` diyor (res.contains("ok") kusuru) — duzeltilmedi) |
| D.1 | Binder wake lock | `Status`: `dmWakeLock:"1"`, `dmWlBackend`; log `wakelock acquire OK` | `IPowerManager` PARTIAL_WAKE_LOCK, paket `com.android.shell`, args=6, token sabit | GECTI (log `wakelock acquire OK via IPowerManager: token=... flags=PARTIAL_WAKE_LOCK(0x1) tag=nobetci_daemon pkg=com.android.shell args=6`; `dumpsys power` gorulmedi) |
| D.2 | 30 dk park penceresi | Araci kilitle; `dmParkRemainingSec` azalir; 30 dk sonra | Pencere bitince wake lock birakilir (`dmWakeLock:"0"`), `pencere bitti` logu; uzatilmaz | GECTI (dolayli: 16:59:57→375sn, 17:03:06→17:32:22 1756sn `pencere bitti` ile birakildi; `dmParkRemainingSec` canli gozlenmedi) |
| D.3 | 12V guvenlik siniri | Pil telemetrisi okunamazsa | Daemon "guvenli" demez; logda `12V bilinmiyor`/guvenlik notu; 30 dk ust siniri asilmaz | NOT_TESTED (logda 12V notu gorulmedi) |
| E.1 | AP suspend olcumu | Park penceresi acikken 10 dk: `/proc/uptime` ilk alan vs `elapsedRealtime` | `dmSuspendedMs` artmaz (fark ~0); `dmSuspendReports` yalniz rapor | NOT_TESTED (`dmSuspendedMs` hep `28943122`, `dmSuspendReports=0` — olcum degismedi) |
| E.2 | Pencere sonrasi suspend | Pencere bittikten sonra 10 dk | `dmSuspendedMs` artar; daemon uyandiginda `dmHb` ilerler; kanit log satiri | NOT_TESTED |
| F.1 | WiFi acik ama internet yok | WiFi'yi kapat / DNS'i kitle; `dmNetWifi`, `dmNetHttp` | `dmNetWifi:"1"` ama `dmNetHttp:"hata"`; backoff 5→10→...→300 sn | GECTI (dolayli: WiFi=1 iken erken saatlerde `UnknownHostException`/hata goruldu; `dmNetFails` 199'a cikti; backoff logu gorulmedi) |
| F.2 | WiFi / LTE ayrimi | WiFi kapat, LTE ver | `dmNetWifi:"0"`, `dmNetLte` `bagli`/`kapali`; `dmNetHttp:"ok"` LTE uzerinden | KISMI: WiFi kapaliyken `dmNetHttp=ok(200)` goruldu (LTE `bagli`), ama sonra `lte=kapali` + `UnknownHostException` — LTE uzerinden HTTP calistigi kanitlanmadi. NOT_TESTED |
| F.3 | Gercek HTTP (ntfy) | `dfoto` veya olay tetikle; telefonda ntfy | Telefon ntfy bildirimi gelir (sahte "ok" degil gercek HTTP 2xx); `dmQueueSent` artar | GECTI (daemon `DaemonNtfy.sendMessage` `DAEMON OLAY`/`DAEMON FOTO` mesajlari telefona ulasti; log `ag: http=ok(200)`; `DAEMON LOG` uygulama uzerinden; kuyruk `dmQueueSent` 0 kaldi) |
| F.4 | WiFi keepalive opsiyonel | Ayar `daemon_wifi_keepalive` acik | En fazla 60 sn'de bir Wi-Fi keepalive; kapaliyken hic cagrilmaz; `wifi_keepalive` state alani | NOT_TESTED (varsayilan kapali) |
| G.1 | Shell UID kamera (kontak acik) | `dfoto` (uygulama kapali/devir) | `ok foto WxH NB sure=Nms ntfy=...`; `dmCameraState:"acik"`, `dmCameraFrames` artar, `dmCameraLastBytes>0`, `dmCameraLastCaptureMs` olculur; ntfy `DAEMON FOTO` ekli | KALDI: 16:53:42 `kamera istisna: StackOverflowError: stack size 8192KB`; 18:27 TR devralmada `camera_fails=7`, `camera_frames=0`, `events=0`; StackOverflow tani fix `1429092` build-123'te. 01.01 build-130: `camera direct: BmmCameraInfo pano bulunamadi -> id=1` + `startPreview failed (camera id=1)` (cikis SurfaceTexture yok). Yoldas yolu (addTexture + AvmEglOkuyucu, `AvmCameraGrabber` yeniden yazildi) build-133'te — cihazda NOT_TESTED, beklenen log `camera direct: camera id=.. 640x480 slot=.. egl -> jpeg ...` |
| G.2 | Kamera lease (app aciksa) | Uygulama canli, `dfoto` | Uygulama AVM'yi acik tutar; `nobetci_camera_lease` yazilmaz; `DaemonBridge.cameraLeaseActive` ile `Cam.ensureOpen` cakismaz | GECTI (dolayli: `dfoto` uygulama canliyken `hata: uygulama canli (kamera uygulamada)` dondu, uygulama kamerasi etkilenmedi) |
| G.3 | Kamera hatasi | Kamera izinli degil / AVMCamera null | `hata: ...` result; `dmCameraFails` artar; ntfy'ye dürüst hata; uygulama cokmez | GECTI (dolayli: `dmCameraFails` 745→7, uygulama cokmedi; daemon `StackOverflowError` sonrasi ilk istisnada tur devam etti, `kare yok`/istisna logu) |
| H.1 | Kilitliyken kamera | Araci kilitle (kayit oncesi), `dfoto` | Kilitliyken kare alinirsa `ok foto ...`; alinamazsa `hata:` ve neden | NOT_TESTED |
| H.2 | Kilitliyken hareket+ kayit | Kilitli, hareket tetikle | `olay_<ts>` klasorunde `olay.jpg` + `meta.txt`; preRing 2 + postFrames 3 kare; `dmEvents` artar | NOT_TESTED (kare alinamadi) |
| I.1 | Hareket algilama | Uygulama kapali, daemon devirde; hareketli nesne | `dmMotionTriggers` artar; cooldown 60 sn; gece adapt | NOT_TESTED |
| I.2 | Bolge maskesi | PWA ayar `Motion.zoneMask` degistir; `Shell daemon` | Conf reload (`dmCfgReloads` artar); maskelenmis bolgede hareket tetiklemez | NOT_TESTED (conf reload calisti: `yapilandirma yeniden yuklendi`, `cfg_reloads=114`'e cikti; maske etkisi olculmedi) |
| J.1 | Telefon bildirimi | Hareket tetikle; telefonda ntfy/PWA | ntfy bildirimi (baslik/ek) gelir; `dmQueueSent` artar | NOT_TESTED (daemon olayi tetiklenmedi; `On/Sag/Arka/Sol hareket` ve `... videosu` bildirimleri uygulamadan geliyor) |
| J.2 | Olay/kuyruk sinirlari | 200+ olay veya 64 MB asimi | `trimEvents` en eski olaylari siler, en az 1 korur; kuyruk gonderilenleri temizler | NOT_TESTED (birim testleri kismi) |
| J.3 | Supervisor relaunch | Uygulama kabuktan kaldirilmis (beacon bayat); 30 sn+ | `dmRelaunch` artar (`am start -n io.burkay.kesif/.MainActivity`); cooldown 60 sn | GECTI (dolayli: 31.12 18:29:28 TR `relaunch: service stale (beacon age 131s)`, uygulama `am start` ile 18:29:29'da geri geldi; 30.12'de `not running` + `Can't find service: activity` hatasi `AppSupervisor` taze-beacon duzeltmesiyle giderildi, relaunch=0) — ANCAK kullanici kaydirarak kapatinca relaunch ISTENMEZ; yedek tespit `c5e871f` sonrasi NOT_TESTED |
| J.4 | Diag handoff | PWA `dlog` veya uygulama `requestDiag` | `diagnostics/daemon_log.request` → `daemon_log.txt` (<= 6000 bayt); ntfy `DAEMON LOG` duz mesaj parcalari; `dmHandoffs` artar | GECTI (dolayli: `dlog` 2-9 parca duz mesaj, `dmHandoffs` 1→3, ACK `tani gonderildi (2 parca)`; otomatik gonderim eklendi, 429 kapisi `9187279`) |

## build-134 — uygulama kapaliyken daemon kontrol konusu (NOT_TESTED)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| K.1 | Uygulama kapali `stat` | Uygulamayi kapat (UserClose); PWA `stat` | DURUM (`daemonOnly:true`, `t:"st"`, `dmPid` daemon pid) + ACK COMPLETED | NOT_TESTED |
| K.2 | Uygulama kapali `dlog` | PWA `dlog` | ACK EXECUTING → `DAEMON LOG` parcalari (3500 B) → ACK COMPLETED | NOT_TESTED |
| K.3 | Uygulama kapali `dfoto` | PWA `dfoto` | ACK EXECUTING → `DAEMON FOTO` (`ok foto ...` veya dürüst `hata:`) → ACK COMPLETED/FAILED | NOT_TESTED |
| K.4 | Uygulama acikken cift cevap yok | Uygulama acik; PWA `stat` | Yalniz uygulama cevap verir; daemon sessiz kalir | NOT_TESTED |
| K.5 | Imzasiz/sahte komut | Kontrol konusuna imzasiz JSON | Reddedilir (FAILED ACK), komut calismaz | NOT_TESTED |
| K.6 | Ayni komut yeniden teslim | Stream kesilip yeniden baglanir | Ikinci ACK/ikinci DURUM yok (gorulen nonce) | NOT_TESTED |

## Asama 3-5 (ozet)

- Ag/WiFi: salt okunur ag erisimi testi (WiFi ayarlarina dokunulmaz) — NOT_TESTED.
- Kamera/olay/klip/bildirim/PWA: `DAEMON_ALIVE`, `AP_AWAKE`, `NETWORK_ONLINE`,
  `CAMERA_STREAMING`, `EVENT_DETECTED`, `CLIP_SAVED`, `NOTIFICATION_SENT`,
  `REMOTE_VIEW_AVAILABLE` ayri ayri olculur — NOT_TESTED.
- Kararlilik: 6 saatlik park testi (uyaniklik + kare + uctan uca olay) — NOT_TESTED.
