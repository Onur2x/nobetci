# CHANGELOG

## 2027-01-01 — Uygulama kapaliyken daemon kontrol konusunu dinler (stat/dlog/dfoto)

- Yeni `daemon/NobetciKontrol`: daemon icinde ayri thread `<ntfy_topic>-c` konusunu
  `DaemonNtfy.stream` (GET `/<topic>/json?since=..`, 75 sn okuma zaman asimi, 429'da 180 sn,
  hata backoff 5..30 sn) ile dinler. Uygulama canliyken (beacon taze) komut islemez; cevabi
  `ControlLoop` verir, cift cevap olmaz. Kullanici uygulamayi kapatinca (UserClose) beklemeden
  devralir.
- Guvenlik: `CmdAuth.verifyPure` (HMAC-SHA256, 300 sn pencere, tek kullanimlik nonce).
  Nonce defteri shell UID'nin yazabildigi `/data/local/tmp/nobetci_daemon.nonces` dosyasinda;
  stream yeniden baglandiginda ayni mesaj icin ikinci ACK gitmez (gorulen nonce LRU 200).
- Anahtar `DaemonBridge.buildConf` -> `cmd_key=` (ve `app_ver=`) conf satirlariyla daemon'a
  gider; anahtar yok/zayifse daemon kontrol konusuna baglanmaz, imzasiz komut kabul etmez.
- Komutlar: `stat` -> `DURUM` (t=st, `daemonOnly:true`, state+extraState alanlari `dm*`);
  `dlog` -> `DAEMON LOG` (DiagHandoff.build, 3500 bayt parca, 1300 ms ara) + `ACK`;
  `dfoto` -> `DAEMON FOTO` + `ACK`. Diger komutlar `FAILED` ACK "uygulama kapali; daemon
  yalnizca stat/dlog/dfoto destekler". Hatali imza/suresi gecmis komut `FAILED`/`EXPIRED`.
- `DiagHandoff.build` saf fonksiyona cikarildi (dosya yazmadan test edilebilir).
- Birim test: `KontrolKomutTest` (satir ayristirma, DURUM/ACK JSON, nonce replay/restart,
  handoff, conf anahtarlari). Cihaz testi NOT_TESTED (build-134).

## 2027-01-01 — Yoldas kamera yolu: AVMCamera.addTexture + SurfaceTexture/EGL okuyucu

- Yoldas PanoramaKamera/KareYakalayici bytecode'undan cikarildi: `AVMCamera.startPreview()`
  once `addTexture(SurfaceTexture, slot)` (veya merkez id 5 icin `addPreviewSurface`) ile
  bir cikis ister; eski setPreviewCallback yolunda cikis olmadigi icin `startPreview failed`
  aliniyordu.
- Yeni `AvmEglOkuyucu`: GL thread'de (HandlerThread "nobetci-egl") EGL14 pbuffer 640x480 +
  GL_TEXTURE_EXTERNAL_OES doku + shader + `SurfaceTexture(1280x960)`; OnFrameAvailable ->
  `updateTexImage` + `getTransformMatrix` + draw + `glReadPixels` RGBA; `kapat()` tum EGL
  kaynaklarini birakir.
- `AvmCameraGrabber.captureLocked` yeniden yazildi: `getCameraId("pano_h")` (statik) -> `open(id)`
  -> `addTexture(st, slot)` (slot 1,0,2..6 sirayla TRUE olani, log) -> `setEventCallback(null)`
  -> `startPreview()` -> kare bekle -> RGBA (dikey cevrilmis) -> 48x36 luma grid + JPEG
  (640x480) -> `DaemonFrame`. Eski setPreviewCallback/IPreviewCallback/NvFrame kaldirildi;
  `rgbaLumaThumb` static + testi (`AvmCameraGrabberBriefTest`).
- Cihaz testi NOT_TESTED: daemon devralmasinda `camera direct: camera id=.. 640x480 slot=..
  egl -> jpeg ...` ve `camera_frames>0` bekleniyor.

## 2027-01-01 — ADB surekli onay penceresi: arka plan baglantisi 120 sn bekler, hold 30 dk

- `AdbHelperService` arka plan dongusu `connQuick` (2.5 sn) yerine `conn` (120 sn)
  kullaniyor: RSA onay penceresi soket kapanmadan acik kalir, kullanici/bilgisayar
  "Her zaman izin ver"i tiklayabilir; onay gelmezse baglanti kurulamaz ve hold devreye
  girer. Eskiden 2.5 sn'de kapanan pencere her 45 sn..15 dk'lik denemede tekrar
  aciliyordu.
- `AdbHelper.HOLD_RETRY_MS` 10 dk -> 30 dk (onay penceresi algilandiktan sonra arka plan
  ADB denemeleri 30 dk duraklar; kullanici menuden baglan deyince hold temizlenir).

## 2027-01-01 — "Kendiliginden aciliyor" duzeltmesi: supervisor/ADB arka plan baslatma + uygulama Trace tani

- `AppSupervisor.activityCommand` artik `am start -n <pkg>/.MainActivity` degil
  `am broadcast -a io.burkay.kesif.action.START_BACKGROUND -n <pkg>/.DaemonStartReceiver`;
  daemon relaunch'i MainActivity'yi ve ekrani (`FLAG_TURN_SCREEN_ON`) acmaz.
- Yeni `DaemonStartReceiver` (manifest exported=true): UserClose isareti varsa hicbir sey
  yapmaz; yoksa WatchdogReceiver + KeepAliveService + ControlLoop'u baslatir, Trace'e
  "supervisor arka plan baslatma" yazar.
- `AdbHelper.startApp` da ayni arka plan yayinini kullanir (eskiden `am start` + ekran
  uyandirma; ADB bekcisi 45 sn'de bir calistirinca UI/ekran aciyordu).
- `DiagHandoff.appTraceSources`: uygulama Trace loglari (`kayit/park/log.txt`,
  `log_eski.txt`; appFilesDir ve `/storage/*/Android/data/<pkg>/files` altinda aranir)
  `daemon_log.txt` handoff'una eklendi; surec neden oldu (crash/watchdog/bellek) artik
  `DAEMON LOG` parcalarinda gorunur.
- Testler: `DaemonCoreTest` supervisor komutu UI acmamali + appTraceSources bulma testleri.

## 2027-01-01 — Yoldas "Gece Nobeti" modu: NobetAyarlari + NobetMotoru (Faz 2/3 iskeleti)

- `NobetAyarlari` (saf Java): `nobet/acik` (varsayilan false — acik degilse hicbir yeni yol
  calismaz), `maske` (0..15 bolge listesi; bos = tumu), `nesne` (kisi/arac/hayvan/sessiz),
  `hassasiyet` 0..100, `isik`, `kaynak` (avm:5|sl7:mozaik|kamera), `izleme_dk` 3..60,
  `kare_ms` 200..5000, `islem_ms` 100..5000. Gecersiz degerler varsayilana duser ve
  `notlar`a yazilir; `nobet_` / `nobet.` onekleri de kabul edilir. `DaemonConfig` icine
  `nobet` alani olarak baglandi.
- `NobetMotoru`: Yoldas durum adlariyla (kapali/bekliyor/veriYok/izliyor/mesgul/ogreniyor/
  hata/algilama/kareYok/geri/modelYok/maskeYok/yuk) on eleme (4x4 bolge luma farki, maske,
  isik/parlaklik engeli) + yalniz tetikte ve `kare_ms` gectiyse model. Tetikte olay
  (`OLAY_ARALIK_MS` 60 sn) ve `durumJson` (durum, kareMs, islemMs, kaynak, sonOlayMs,
  sonYon, model, sha256, olay, tespit).
- `NobetMotoru.TfliteTespit`: EfficientDet-lite0 (320x320 UINT8 giris, 4 cikti) TFLite
  Interpreter'a reflection ile erisir; model `<daemon dir>/nobet/efficientdet-lite0-v1.tflite`
  yoksa `modelYok`. Shell UID `app_process` icinde native TFLite kutuphanesi yuklenemezse
  durum `hata` doner (NOT_TESTED; APK icindeki .so app_process'e extract edilmez).
- `NobetciDaemon`: baslangicta `nobet: kapali/ACIK` logu; `reloadConfigIfChanged` ayarlari
  motora gecirir; basarili kamera karesinden sonra `nobet/acik=true` ise `nobetTick`:
  on eleme -> model -> tetikte `nobet.tespit:` logu, `EkranNobeti.gorev(pid, 32hex kimlik,
  izlemeDk*60000+12000)` ile ekran gorevi, olay deposuna `nobet` kaydi (sessiz modda kuyruga
  girmez) ve `nobet.olay:` logu. State'e `nobet`, `nobet_durum`, `nobet_kaynak`,
  `nobet_tespit`, `nobet_olay`, `nobet_kare_ms`, `nobet_islem_ms`, `nobet_son_yon`,
  `nobet_son_olay_ms`, `nobet_model`, `nobet_durum_json` eklendi.
- `AdbHelper`/`Status`: DURUM'a `nobet*` alanlari (nobet, nobetDurum, nobetKaynak,
  nobetTespit, nobetOlay, nobetKareMs, nobetIslemMs, nobetSonYon, nobetModel,
  nobetDurumJson).
- Testler: `NobetAyarlariTest` (6), `NobetMotoruTest` (9; stub model ile on eleme, isik
  engeli, maske, cooldown, modelYok, yon). Cihazda test edilmedi (NOT_TESTED). Gozlem:
  daemon kare araligi hala `camera_interval_ms` (4 sn); `nobet/kare_ms` yalniz model
  cagrisini sinirlar.

## 2027-01-01 — Kamera kok nedeni: log sink sonsuz ozyinelemesi (StackOverflowError)

- Cihaz kaniti (build-128, daemon 13748): devralmada `kamera: kare yok (timeout/izin/kamera
  kapali)` yazildi ama `AvmCameraGrabber`'in `camera direct:` satirlarindan hicbiri loga
  dusmedi. Kok neden: `NobetciDaemon` constructor'inda `AvmCameraGrabber`'a verilen anonim
  `LogSink.log(String msg)` govdesi ciplak `log(msg)` dedigi icin kendini cagiriyordu
  (sonsuz ozyineleme -> StackOverflowError); `AvmCameraGrabber.logNote` bunu `catch(Throwable)`
  ile yuttugu icin tanı satirlari hic yazilmiyordu (31.12 build-122'de captureTick'in yakaladigi
  `StackOverflowError` de buradan).
- Duzeltme: `NobetciDaemon.this.logLine(msg)` (dis sinifin synchronized log metodu). Davranis
  degismedi; artik `kamera direct: ...` satirlari loga yazilir ve gercek kamera hatasi gorunur.
  Cihazda test edilmedi (NOT_TESTED).

## 2027-01-01 — Faz 1 iskeleti: EkranNobeti (probe, kira dosyasi, parktaKapali saf Java)

- Yoldas plani Faz 1 (`nobet/acik=false` iken hicbir davranis degismez):
  `daemon/EkranNobeti.java`: saf Java yardimcilar (kira `pid:bitisElapsedRealtime`, sure karari,
  `parktaKapaliKarari` = guc 0 && vites auto 1.0 && hiz 0, karartti damgasi 1sa yenile/24sa sil,
  probe JSON, uyari `am start` komutu/karari) + reflection tabanli `probe()` (PowerManager /
  IPowerManager `TurnBacklightOn/TurnBacklightOff/wakeUp/TurnBacklightOnWithLock`, `accanimation`
  servisi, `services.jar` sha256) + `gorev()` (flock kilidi, kira yazma/tazeleme 500 ms, sure+13 sn
  sonra birakma, 64 KB log) + `ekranAc/ekranKapat` (yalniz dogrulanmis imza ile reflection).
- Daemon baslarken `probe()` bir kez calisir; state `ekran_probe=`, prefs `dm_ekran_probe`,
  DURUM `ekranProbe` (bilgi amacli; ekrani acmaz/degistirmez). `gorev()`/`uyariyiAc()` Faz 1'de
  cagrilmaz. BYD guc/vites/hiz servisi bu buildde yok (`bydApi:false`, tahmin edilmedi).
- `EkranNobetiTest` (10 test). Cihazda test edilmedi (NOT_TESTED).

## 2026-12-31 — Kamera son hata metni state/DURUM'a tasinir, dlog log kuyrugu buyutuldu

- Cihaz gozlemi (daemon 24433, build-124): devralmada `camera_fails=79 camera_frames=0` ama
  handoff kuyrugu 2000 bayt oldugu icin `kamera: ...` satirlari gorunmuyordu.
- `NobetciDaemon`: `camera_last_err` state alani (son kamera hata metni ~320 char, basarili karede
  temizlenir). `AdbHelper.daemonQuery` -> `dm_cam_err`, `Status` JSON `dmCamErr`.
- `DiagHandoff`: ilk kaynak (daemon logu) kuyrugu 32 KB, digerleri 2 KB, toplam 40 KB (DiagText
  3500 baytlik parcalarla 1.3 sn arayla gonderir); kamera/relaunch hata satirlari logda gorunur.
  Cihazda test edilmedi (NOT_TESTED).

## 2026-12-31 — Kapatma isareti yedek tespiti: onTaskRemoved gelmezse gorev yigini + alarm

- Cihaz testi (build-124, 31.12 18:27 TR): kullanici uygulamayi kaydirarak kapatti; daemon
  devraldi (takeover=1, wakelock alindi) ama `user_closed` 0 kaldi ve supervisor 18:29:28'de
  uygulamayi `am start` ile geri acti. `KeepAliveService.onTaskRemoved` bu ROM'da gelmiyor
  (veya `daemonAlive` false dondu). `SentinelService.onTaskRemoved` hala kendini geri baslatiyordu.
- `UserClose`: `noteVisible` (MainActivity.onResume `ui_visible_ms`), `hasAppTask`
  (`ActivityManager.getAppTasks`), `markIfTaskGone` (daemon hb taze + son 30 dk icinde on plana
  gelmis + gorev yigini bos -> isaret), `clearForBoot` (BootReceiver: isaret + gorunurluk
  damgasini siler), `freshAge` saf fonksiyon + `UserCloseTest` (2 test).
- `WatchdogReceiver.handle`, `RestarterJobService.onStartJob`, `AdbHelperService` dongusu:
  `markIfTaskGone` cagirir; isaret varsa geri baslatma yok. `SentinelService`: onCreate/
  onStartCommand kapatildiysa `stopSelf` (park wakelock tutulmaz), onTaskRemoved kapatma
  isaretini yazar ve kendini yeniden baslatmaz. `BootReceiver` boot'ta damgayi sifirlar.
- `Status`/`AdbHelper.daemonQuery`: `dmUserClosed`, `dmDaemonHbFresh`, `userClosedFlag` alanlari.
  Cihazda test edilmedi (NOT_TESTED).

## 2026-12-31 — Uygulama kapatinca kendini geri acmasin (daemon devralir)

- Sorun: kullanici uygulamayi son kullanicilardan kaydirinca uygulama saniyeler icinde geri
  geliyordu (`KeepAliveService.onTaskRemoved` restart + 5 sn alarm, 2 dk `WatchdogReceiver`,
  `RestarterJobService`, ayri surecteki `AdbHelperService`'in `am start`, daemon `AppSupervisor`
  relaunch). Beacon hep taze kaldigi icin shell daemon kamerayi hic devralamiyordu.
- Yeni `UserClose`: daemon canliyken `nobetci_daemon.hb` tazeyse `onTaskRemoved`'da
  `nobetci_user_closed` isareti yazilir; `KeepAliveService`, `WatchdogReceiver`,
  `ServiceWatchdog`, `AdbHelperService` ve daemon supervisor relaunch yapmaz; daemon kamerayi/
  hareketi devralir. Uygulama yeniden acilinca (`MainActivity`) isaret silinir. Daemon olurse
  eski otomatik geri getirme davranisi korunur.
- `NobetciApp`: beacon ve `Cam.init` yalniz ana surecte (`:adb` sureci yazmaz).
- `AppSupervisor.relaunchReason`: taze beacon varken (`<= staleTtl`) `pidof` bos olsa bile
  relaunch yok (`pidof io.burkay.kesif` 16 karakter; bos donebiliyor).
- `NobetciDaemon`: `nobetci_daemon.hb` her turda yazilir, `user_closed=0/1` state alani.
- `DaemonCoreTest.supervisorDecisions`: taze beacon + pidof bos -> relaunch yok testleri.
- Cihazda test edilmedi (NOT_TESTED).

## 2026-12-31 — Kamera devri: StackOverflowError tani (stack trace) + güvenli sarmalayici

- Cihazda uygulama kapatilinca devralma calisti, wake lock alindi, ancak ilk kare denemesi
  `StackOverflowError: stack size 8192KB` ile dustu ve `AvmCameraGrabber` hicbir iz birakmadi
  (`ensureLoaded` icindeki catch'te `describe()`/`log.log` ikinci kez overflow edince capture'in
  dis catch'ine kadar kaciyordu; `ensureLoaded` dis try'in disindaydi).
- `AvmCameraGrabber`: `capture` tum yolu (`ensureLoaded` dahil) tek dis try/catch icinde
  sarmalar; `logNote` log cagrisini ayri korur; `ensureLoaded` adim adim loglar (jar, loader,
  sinif); `InvocationHandler` callback'i kendi try/catch'inde; yeni `brief(Throwable)` hata
  ozeti + ilk 8 stack karesi (tek satir, <=500 karakter, iz bos ise thread yigini).
- `NobetciDaemon.captureTick`: istisnada `kamera istisna: <brief>` yazilir, ardindan ikinci kez
  "kare yok" loglanmaz.
- `AvmCameraGrabberBriefTest` (3 test). Cihazda test edilmedi (NOT_TESTED); gercek StackOverflow
  nedeni yeni logdaki karelerden okunacak.

## 2026-12-31 — ntfy 429 kotasi: mesaj firtinasi kisildi, surec geneli geri cekilme

- Gonderim 429 alinca `Ntfy` surec geneli kapi koyuyor (Retry-After ya da 60/120/240/480/900 sn
  artan bekleme); kapi acikken `sendRaw`/`sendMessage`/`sendPhoto`/`sendFile`/`sendVideo` istek
  atmadan `429 beklemede Nsn` donuyor, basarili gonderimde sifirlaniyor. `NtfyBackoffTest` (2 test).
- Otomatik `DURUM` en fazla 30 sn'de bir (son basarili DURUM prefs `status_ok_ms`); PWA `stat`
  komutu `sendStatusForce()` ile kuraldan bagimsiz. UI/olay firtinasi kotayi yakmiyor.
- `autoDiagTick` son gonderim zamanini prefs `auto_diag_ms`'te tutuyor (surec her basladiginda
  log yeniden gitmiyor; eski surec 134 `DAEMON LOG` uretti), 429'da kalan parcalari birakip
  10 dk sonra tekrar deniyor.
- `OTO` tani mesajlari 5 dk'da bir (eski 15 sn), `noteNow` genel 60 sn / ayni mesaj 3 dk.
- Cihazda test edilmedi (NOT_TESTED); birim testleri + derleme yerel.

## 2026-12-31 — donmus daemon otomatik yeniden baslatma + tani parca araligi

- `AdbHelper.daemonEnsure`: launcher `status` ciktisinda `alive=1` olsa bile state
  `epoch`'u 180 sn'den eskiyse daemon **donmus** sayilir (`LauncherStatus`, saf Java,
  testli). Donmus daemon en fazla 5 dk'da bir otomatik `stop` + `start` edilir
  (PID var diye sonsuza kadar donuk kalan 29.12 sureci gibi). `daemonQuery` ozet
  satiri artik "Shell daemon DONMUS (hb ilerlemiyor)" yazar; durum JSON'una
  `dmFrozen` eklendi.
- `ControlLoop.sendDiagText`: tani parcalari arasinda 1.3 sn bekleme ve HTTP 429'da
  6 sn sonra tekrar deneme (9 parcayi arka arkaya POST etmek ntfy hiz sinirina
  takiliyordu: `tani gonderilemedi HTTP 429`).
- Cihazda test edilmedi (NOT_TESTED).

## 2026-12-31 — PWA akis dayanikliligi (surekli kopma duzeltmesi)

- `docs/index.html`: ntfy uzun akisi 90 sn satir gelmezse olu sayilip yeniden kuruluyor
  (ntfy ~45 sn keepalive yollar); baglanti basliklari 15 sn'de gelmezse istek iptal
  ediliyor (takili kalma yok); hatalarda 2/4/8/15/30 sn ussel backoff, 429'da
  `Retry-After` (30-300 sn); akis kapaliyken 15 sn'de bir `poll=1` yedegi mesajlari
  kacirmiyor; sayfa one gelince / `online` / `pageshow` (bfcache) aninda taze baglanti;
  `tickLive` bekcisi zamanlayicisi kaybolmus baglantiyi da canlandiriyor.
- `docs/sw.js`: CACHE `nobetci-v32`.
- Telefon/cihaz testi: NOT_TESTED.

## 2026-12-30 — daemon tani logu ntfy'ye duz mesaj olarak ve otomatik gonderilir

- `ControlLoop` `dlog`: `daemon_log.txt` (~16-200 KB) `Ntfy.sendRaw` ile POST ediliyordu; ntfy mesaj
  siniri (~4 KB) yuzunden sunucu 413 donuyor, mesaj hic ulasmiyordu (ACK yine COMPLETED diyordu).
  Artik tani metni `DiagText.split` ile 3500 baytlik parcalara bolunup `DAEMON LOG` basligiyla duz
  ntfy mesaji olarak gonderiliyor (dosya eki yok); ACK gercek HTTP sonucunu yansitir.
- Otomatik log: `ControlLoop.autoDiagTick` uygulama sureci baslar baslamaz ve calisirken 30 dk'da bir
  daemon'dan taze handoff ister (`daemon handoff at <ms>` damgasi degismeden eski tani gonderilmez)
  ve ayni yolla ntfy'ye duz mesaj olarak iter. Boylece dugmeye basmadan log telefona dusuyor.
- `DiagHandoff`: her kaynaktan en fazla 2000 bayt, toplam en fazla 6000 bayt (log, err, wl, state,
  life, logOld sirasi) — ntfy'ye en fazla 2 parca gider. Cihazda test edilmedi (NOT_TESTED).

## 2026-12-28 — BYDMate uyarlamasi: shell daemon wake lock, devir, kamera, ag, komut koprusu

- **Daemon cekirdegi (`io.burkay.kesif.daemon`):** `DaemonConfig`, `ParkWakePolicy` (30 dk park
  penceresi, sinirsiz wake lock yok, 12V guvenlik siniri, 5→300 sn backoff, suspend olcumu),
  `PowerWakeLock` (ServiceManager power + IPowerManager reflection, sysfs fallback),
  `AppBeacon`/`NobetciBeacon` (uygulama canli sinyali), `AppSupervisor` (pidof + 120 sn stale
  beacon → `am start`, 60 sn cooldown), `NvFrame` + `MotionDetector` (3x3 bolge, zone_mask, gece
  faktoru, 60 sn cooldown), `AvmCameraGrabber` (bmmcamera.jar PathClassLoader, 5120x960 strip →
  2x2 grid JPEG, 48x36 luma), `CameraSource`/`DaemonFrame`/`Shell`/`DaemonNtfy` (gercek HTTP)/
  `NetMonitor` (WiFi acik ≠ internet, LTE/WiFi ayri)/`EventStore` (olay + kuyruk, 200 olay /
  64 MB trim)/`DiagHandoff`/`PowerControl`.
- **`NobetciDaemon`:** tek dongude wake lock, conf reload, suspend olcumu, park penceresi,
  beacon/devir, supervisor, handoff, WiFi keepalive (opt-in 60 sn), ag izleme, kamera+hareket
  (preRing 2 + post 3 kare), kuyruk gonderimi; dosya tabanli komut koprusu (`durum`/`foto` →
  `ok ...`/`hata: ...`); state'e 40+ yeni alan; `--conf=` argumani.
- **Launcher (`tools/nobetci_daemon.sh` + asset):** `--conf` aktarimi, `*.conf.app` kopyalama,
  30 sn APK degisimi watcher'i (TERM/KILL → respawn), 5 MB log rotasyonu, stray kill, restart
  3 sn / 30 dk'da 3.
- **Uygulama:** `NobetciApp` beacon baslatir; `Cam.ensureOpen` daemon kamera lease'ini (15 sn)
  kontrol eder; `DaemonBridge` conf/cmd/result/lease/diag koprusu; `AdbHelper.daemonDeploy`
  conf push eder, `daemonQuery` yeni alanlari prefs'e yazar; `Status` 25 yeni `dm*` alani +
  `shellDaemonGuc:`; `ControlLoop` `dfoto`/`dlog` komutlari.
- **PWA:** `docs/index.html` Sistem panelinde `Daemon fotoğrafı (shell)` ve `Daemon tanı logu`
  dugmeleri; `docs/sw.js` CACHE `nobetci-v31`. Eski ID/JS'ler korundu.
- **Test:** `DaemonCoreTest` (13 test) + mevcut `NobetciDaemonTest`; `:app:testDebugUnitTest` +
  `:app:assembleDebug` BUILD SUCCESSFUL; `ci_guard` gecti. **Cihaz testleri (A–J) NOT_TESTED**.
- Dokumanlar: `SHELL_DAEMON_IMPLEMENTATION.md` (BYDMate uyarlamasi bolumu), `DEVICE_TEST_MATRIX.md`
  (A–J tablosu, T1.9 log siniri gercek davranisa gore duzeltildi), `CHANGELOG.md`.

## 2026-12-27 — Daemon olum teshisi, ADB/RSA bekleme duzeltmesi, yeni durum alanlari

- **GOREV 1 — daemon olum teshisi:**
  - `NobetciDaemon.cleanup()` state dosyasini artik silmez (son heartbeat/olum kaniti kalir);
    `--wrapper=` argumani ve state `wrapper=` satiri eklendi.
  - `tools/nobetci_daemon.sh` (+ assets kopyasi): `.err` append + 64 KB `.err.1` rotasyonu;
    `.life`/`.life.prev` (wrapper, state, exit_code, exit_reason, exit_at, restarts, last_hb,
    last_hb_epoch, last_pid, last_uid, last_ver, apk, started); `.wrap`, `.pid.prev`,
    `.state.prev`; cikista `signal N`, `exit rc`, `temizlik yok (state korundu)` nedenleri;
    onceki yasam `state=running` ise `wrapper/daemon aniden oldu ...`; `stop` state'i silmez,
    wrapper'i da durdurur; `status` yeni alanlari yazar.
  - `AdbHelper.daemonQuery`: `dm_wrapper_pid`, `dm_process_pid`, `dm_process_uid`,
    `dm_exit_code`, `dm_exit_reason`, `dm_restart_count`, `dm_life_state`, `dm_apk`,
    `dm_exit_at`, `dm_err_tail`; `tail -n 4 nobetci_daemon.err`; ozet + stderr sonu.
  - `AdbHelperService`: her 45 sn turda `daemonEnsure`; yeni baglantidaki cift cagri kaldirildi.
  - `AndroidManifest.xml` inceleme bulgulari `SHELL_DAEMON_IMPLEMENTATION.md`'ye islendi.
- **GOREV 3 — uyku tanisi ADB/RSA beklemesi:**
  - `AdbClient`: `APPROVAL_WAIT_MS=120000`, `APPROVAL_WAIT_QUICK_MS=2500`, 5 argumanli
    `connect(..., approvalWaitMs)`; RSA pubkey sonrasi sure dolunca `onay bekleniyor` ile doner.
  - `AdbHelper.conn(c)` 120 sn (etkilesimli), `connQuick(c)` 2500 ms (arka plan).
  - `uykudiag`: once `sleepDiagLocal(c)` (yerel rapor hemen `UYKU TANISI` + `UYKU RAPORU`),
    sonra `sleepDiagAdbInBackground(c)` (quick deneme; `UYKU ADB` notu; baglanirsa
    `UYKU TANISI (ADB)` + `UYKU RAPORU (ADB)`). ADB sonradan baglaninca
    `maybeAdbDiagOnConnect` bekleyen tanisi tamamlar. `diag_local_complete`,
    `diag_adb_complete`, `diag_adb_pending`, `diag_adb_start_ms` prefs.
  - `AdbHelperService` `connQuick` kullanir; servis/watchdog bloke olmaz.
  - `MainActivity` ici `sleepDiag(c)` once `connQuick` dener, baglanamazsa yerel rapor.
- **GOREV 4 — RSA otomasyonu teshisi:**
  - `KeepAccessibility`: 2 sn'de bir periyodik tarama; `collect()` pencere basligi + paket;
    `oto_scan` tani satiri (pencere/paket/kilit/erisim/metin/secenek/tik/neden).
  - RSA kaliplari TR/EN/CN genisletildi; eslesmeyen aday pencerede neden kaydi.
  - `adbPromptDetected`/`adbPromptApproved` prefs; `noteNow` ile anlik `OTO` mesaji.
  - Ekran kilitliyken tiklama yok; onay kutusu ve izin dugmesi icin en fazla 3 deneme;
    basarisizlikta neden raporlanir, korlemesine tekrar yok.
- **GOREV 5 — durum alanlari:** `Status.json()` `dmWrapperPid`, `dmProcessPid`,
  `dmProcessUid`, `dmLastHb`, `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`,
  `dmLifeState`, `dmErrTail`, `adbWaitReason`, `adbPromptDetected`, `adbPromptApproved`,
  `diagLocalComplete`, `diagAdbComplete`; `diag()` yeni satirlar (`shellDaemon` eki,
  `shellDaemonStderr`, `adbBekleme`, `otoTarama`).
- **Testler:** `NobetciDaemonTest` 2 yeni test (wrapper satiri); `:app:testDebugUnitTest` +
  `:app:assembleDebug` + `ci_guard` gecti. **Cihaz testleri (GOREV 1-4) NOT_TESTED**;
  adimlar `DEVICE_TEST_MATRIX.md` G1-G5 satirlarinda.

## 2026-12-27 — Shell UID daemon Asama 1 + guc durumu durustlugu

- **Shell UID daemon (Asama 1, wake lock yok):**
  - `app/src/main/java/io/burkay/kesif/daemon/NobetciDaemon.java` (saf Java, `app_process`):
    5 sn heartbeat, atomik state dosyasi, 512 KB log rotasyonu, tek kopya PID + `/proc`
    dogrulamasi, stop dosyasi/SIGTERM ile kontrollu kapanis, sinirli yeniden baslatma.
  - `tools/nobetci_daemon.sh` + `app/src/main/assets/nobetci_daemon.sh`: `start|run|stop|status`;
    `setsid` ile baslatma, `CLASSPATH=<apk> app_process --nice-name=nobetci_shell_daemon`.
  - `AdbHelper`: `daemonDeploy/Start/Stop/Query/Ensure`; `setup()` icinde otomatik denetim.
  - `AdbHelperService`: yeni baglanti ve 10 dk pencerede daemon denetimi.
  - `Status`: `dmAlive`, `dmPid`, `dmUid`, `dmVer`, `dmHb`, `dmAgo`, `dmTail`; `diag()`
    `shellDaemon` satiri.
  - `MainActivity`: ADB menusunde `Shell daemon (baslat + durum)` / `Shell daemon durdur`.
  - `NobetciDaemonTest` unit testleri.
  - Dokumanlar: `CURRENT_ARCHITECTURE_AUDIT.md`, `REFERENCE_DAEMON_ANALYSIS.md`,
    `SHELL_DAEMON_IMPLEMENTATION.md`, `DEVICE_TEST_MATRIX.md`, `POWER_WAKELOCK_RESULTS.md`,
    `PARK_SENTRY_VALIDATION.md`, `CHANGELOG.md`.
- **Onceki commit `b69fd8a`:** `Mcu` yeniden deneme + geri okuma teyidi; `kaLevel`; watchdog
  alarm planlama/teslim telemetrisi.

### Test durumu

- Yerel: `:app:testDebugUnitTest`, `:app:assembleDebug`, `ci_guard` — gecti.
- Cihaz: **NOT_TESTED** (Asama 1 kabul testleri `DEVICE_TEST_MATRIX.md`).
