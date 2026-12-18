# Plan3 Uygulama Raporu (P0 + P1)

Kaynak: `nobetci_teknik_inceleme_ve_gelistirme_plani3.md`.
Kapsam: P0 (imza, zorunlu komut kimlik doğrulama, replay/yaşam döngüsü, SecretBox
fail-secure, kayıt yaşam döngüsü) ve P1 (güvenli kuyruk, uzak veri gizliliği,
akü koruma doğrulaması, otomatik testler, gözlemlenebilirlik).
P2 maddelerine geçilmedi (plan gereği P0/P1 tamamlanmadan başlanmaz).

Bu raporda "test edildi" yalnızca bu makinede gerçekten çalıştırılmış otomatik
testler için kullanılır. Gerçek araç/donanım, Android Keystore, MediaExtractor,
BYD bulut API'si ve ntfy sunucusu bu makinede doğrulanamadı.

## 1. Özet Durum

| Alan | Durum |
|---|---|
| P0 İmza anahtarı migrasyonu | PARTIALLY FIXED |
| P0 Zorunlu komut kimlik doğrulama | FIXED (kod + test), cihazda NOT TESTED |
| P0 Replay ve komut yaşam döngüsü | FIXED (CmdAuth + ControlLoop kodu), cihazda NOT TESTED |
| P0 SecretBox fail-secure | FIXED (kod + test), gerçek Keystore'da NOT TESTED |
| P0 Kayıt yaşam döngüsü | PARTIALLY FIXED (kod + saf karar testleri), donanımda NOT TESTED |
| P1 Güvenli çevrimdışı kuyruk | FIXED (kod + test + UI smoke) |
| P1 Uzak veri gizliliği | PARTIALLY FIXED; ntfy gateway/şifreleme NOT FIXED (kullanıcı kararı) |
| P1 Akü koruma doğrulaması | PARTIALLY FIXED (kod + birim test), cihazda NOT TESTED |
| P1 Otomatik testler ve CI kapıları | PARTIALLY FIXED (yerel testler geçti; CI henüz koşmadı) |
| P1 Gözlemlenebilirlik | PARTIALLY FIXED (kod + UI smoke), cihazda NOT TESTED |
| P2 Ürün iyileştirmeleri | NOT STARTED |

## 2. P0 Ayrıntıları

### 2.1 İmza anahtarı (PARTIALLY FIXED)

Yapılanlar:
- `keystore/nobetci.jks` ve `dist/*.apk`/`.idsig` git takibinden çıkarıldı
  (`git rm --cached`; yerel dosyalar silinmedi). `.gitignore` keystore/APK/secret
  desenlerini kapsıyor.
- `app/build.gradle` imza bilgilerini yalnızca `NOBETCI_KEYSTORE`,
  `NOBETCI_STORE_PASSWORD`, `NOBETCI_KEY_PASSWORD`, `NOBETCI_KEY_ALIAS` ortam
  değişkenlerinden veya Gradle özelliklerinden okur. Gerçek paketleme görevleri
  (`assemble*`, `bundle*`, `packageDebug/Release*`) imza yapılandırması yoksa net
  `GradleException` ile durur; debug anahtarına düşmez. Unit test ara görevleri
  (`packageDebugResources` vb.) yanlışlıkla tetiklenmez.
- `tools/build_apk.ps1` aynı ortam değişkenlerini veya depo dışındaki
  `%USERPROFILE%\.nobetci-signing\signing.properties` dosyasını kullanır; sabit
  parola kaldırıldı.
- `tools/ci_guard.cjs`: takipli keystore/APK dosyalarını ve kaynakta sabit imza
  parolası kalıplarını yakalar (kendi desenleri hariç). Yerel çalıştırmada
  geçti (63 takipli dosya).
- Yeni RSA-4096 anahtarı depo dışında üretildi
  (`C:\Users\Onur2x\.nobetci-signing\nobetci-release.jks`). Yerel derleme bu
  anahtarla imzalandı: `dist/nobetci-1.0.29960457.apk`, DN
  `CN=Nobetci, O=Kisisel, C=TR`, SHA-256
  `e45fd839a7cd8fcca923a9ba2cc93765150bc57dfb13f48fcd432803b84970ee`.
  Eski ifşa sertifikası (`21fbc1...b3cd`) kullanılmadı.
- `docs/SIGNING_MIGRATION.md` anahtar üretimi, GitHub Secrets, mevcut araç
  kurulumlarının geçişi ve git geçmişi temizleme talimatlarını içerir.

Yapılmayanlar / kalanlar:
- Git geçmişindeki eski anahtar/parola hâlâ geçmişte duruyor; temizlik
  force-push ve klonların yenilenmesini gerektirir → kullanıcı onayı bekliyor
  (talimat `docs/SIGNING_MIGRATION.md` §4). Geçmiş temizlenene kadar eski anahtar
  "ifşa olmuş" kabul edilmelidir.
- GitHub Secrets (`NOBETCI_KEYSTORE_BASE64`, `NOBETCI_STORE_PASSWORD`,
  `NOBETCI_KEY_PASSWORD`, `NOBETCI_KEY_ALIAS`) bu ortamda `gh`/token olmadığı
  için **kurulamadı**. Workflow `build` job'u secret yoksa bilinçli olarak net
  hatayla durur; `test` job'u secret gerektirmez.
- Mevcut araçtaki eski imzalı kurulum yeni imzalı APK'yı OTA ile alamaz; araçta
  elle kaldır + yeniden kur gerekir (adımlar `docs/SIGNING_MIGRATION.md` §3).
- Eski `keystore/nobetci.jks` hâlâ diskte (izlenmeyen dosya); silinmedi (dosya
  silme onayı gerekir) ve hiçbir derleme onu kullanmıyor.

### 2.2 Zorunlu komut kimlik doğrulama (FIXED, cihazda NOT TESTED)

- `CmdAuth`: imza her zaman zorunlu; anahtar yoksa veya zayıfsa (<16 karakter,
  sabit/zayıf değerler) red; `generateKey()` 32 hex (128 bit); `setKey()` ile
  rotasyon nonce defterini temizler; `verifyPure(key, cj, nowSec, NonceStore)`
  Android'siz test edilebilir. Pencere 300 sn; nonce defteri sınırlı (≤400) ve
  eski girişler temizlenir.
- PWA: `signCmd` anahtar yoksa/16'dan kısaysa hata fırlatır ve komut gönderilmez;
  `cid` 16 byte, `nonce` 12 byte rastgele; Ayarlar'da min 16 karakter
  doğrulaması ve araçtan anahtar üretme yönlendirmesi.
- Test: `CmdAuthTest` (eksik/zayıf anahtar, imzasız/bozulmuş, geçersiz ts,
  geçerli sınır) + Node testleri (anahtar yokken imza atılmaz) geçti.

### 2.3 Replay ve komut yaşam döngüsü (FIXED, cihazda NOT TESTED)

- `ControlLoop`: `lastCmdId`/`hashCode` kaldırıldı; `cid` kullanılıyor; yaşam
  döngüsü `RECEIVED → verify → (red: EXPIRED/FAILED ACK) → AUTHENTICATED /
  EXECUTING → kabul (EXECUTING) veya COMPLETED/FAILED`; asenkron BYD işlemi
  başlangıçta yalnız `EXECUTING` gönderir, `COMPLETED/FAILED` ancak gerçek
  sonuçla `finishAsync` içinde gider; bilinmeyen komut `FAILED`; her sonuç
  `recordCmd` + `Diag.event` ile kaydedilir.
- Nonce komut çalışmadan önce `commit()` ile diske yazılır; yazılamazsa komut
  reddedilir.
- Test: `CmdAuthTest` replay, yeniden başlatma sonrası replay (kalıcı defter),
  eşzamanlı 8 tekrar isteğinde yalnız 1 kabul, nonce kayıt/okuma hatasında
  red, defter sınırı — geçti. `ControlLoop` akışı Android'e bağımlı olduğu için
  birim testi yok; arayüzde ACK durumları `health_ui_test.cjs` ve
  `live_ui_test.cjs` ile sentetik mesajlarla doğrulandı.

### 2.4 SecretBox fail-secure (FIXED, gerçek Keystore'da NOT TESTED)

- `encrypt()` şifreleme/biçim hatasında `null` döner, düz metin asla yazılmaz.
- `saveAll()` (BYD üç alanı) tümünü şifreler → çözer → karşılaştırır → tek
  `commit()` ile atomik yazar; herhangi bir hata eski kaydı korur.
- `migrate()` yalnız şifreleme+çözme doğrulaması başarılıysa yazar; değilse eski
  değer aynen kalır.
- Çözülemeyen kayıt: `Byd.creds` `BydException("decrypt")`, `Status.json`
  `byd=false, bydErr="decrypt"`, PWA `#bydResult` ve kilitli düğmelerde
  "çözülemedi — araçta BYD bilgilerini yeniden kaydet" mesajı.
- Lokasyon/metot loglama yok; yalnız istisna sınıf adı (test ortamı istisnası
  için `Log` çağrıları `try/catch` ile sarıldı).
- Test: `SecretBoxTest` (şifreleme hatası, biçim hatası, doğrulama uyuşmazlığı,
  Store'a yazma yapılmaması, başarılı şifreli yazma, commit hatası, migrasyon
  koruması) — geçti. Gerçek Android Keystore anahtar silinmesi/bozulması
  cihazda test edilmedi.

### 2.5 Kayıt yaşam döngüsü (PARTIALLY FIXED, donanımda NOT TESTED)

- `SurfaceRecorder.stop()` idempotent (ikinci çağrı `published` döner); drain
  thread `running || !stopFlag` bitene kadar çalışır, `finally { drainDone=true }`;
  muxer/kodlayıcı kaynakları drain bitmeden bırakılmaz; publish koşulu
  `RecOutcome.canPublish(stopOk, muxerOk, drainDone, frames, bytes, mp4Ok)`.
  `.part` yayınlanmadan önce `Mp4Check.readable(file)` (MediaExtractor ile en az
  bir track + örnek okuma) doğrulanır; başarısızsa dosya yayınlanmaz ve silinir.
- `VideoRecorder.stop()` idempotent; `drain(end)` EOS'ta `true`, zaman aşımı veya
  hatada `false`; `eos` sonucu publish kararına girer.
- `SentinelService` ve `MainActivity.recordLoop` sonucu
  `RecOutcome.result(...)` ("ok ..." / "hata: ...") olarak `AppState.lastRecResult`
  ve `Diag.event("rec", "SEGMENT_OK/FAIL" / "VIDEO_OK/FAIL")` ile raporlar.
- Test: `RecOutcomeTest` tüm başarısızlık koşullarında yayınlamama ve açık hata
  nedeni — geçti. NOT TESTED: gerçek encoder hatası, kamera bağlantısı kopması,
  hızlı stop/start, servis kapanışı/EOS, MediaExtractor ile bozuk/yarım MP4
  silme (Android runtime gerektirir; bu makinede `adb`/araç yok).

## 3. P1 Ayrıntıları

### 3.1 Güvenli çevrimdışı kuyruk (FIXED)

- `QUEUE_SAFE = {stat, diag}`; `foto`, `byd`, `park`, `dash`, `rec`, `live`,
  `clear`, `update` kuyruğa alınmaz. Aynı komut tekrarı engellenir
  (JSON karşılaştırması). 10 dk TTL; süresi dolmuş, uygunsuz, imza atılamayan
  veya reddedilen kayıtlar gönderilmez ve kullanıcıya sayı+neden bildirilir;
  429/geçici hatada taze kayıt kuyrukta kalır.
- Test: `tests/node/pwa_queue.test.cjs` 9/9 geçti; `live_ui_test.cjs` ve
  `health_ui_test.cjs` UI smoke hataları yok.

### 3.2 Uzak veri gizliliği (PARTIALLY FIXED)

- Yapılanlar: PWA bildirimlerinde hassas başlıklar (`BYD/KURULUM/TEMIZLENDI/
  TANI/attachment`) için yalnız "Ayrıntı için uygulamayı aç."; durum/TANI
  bildirimleri üretilmiyor; `Diag` yalnız olay alanlarını (kimlik bilgisi/PIN/
  token yok) yazar; BYD kimlik bilgileri şifreli saklanır; `SECURITY.md` tehdit
  ve sınırları güncel.
- NOT FIXED: ntfy trafiği hâlâ taşıma dışında şifresiz ve konu adı kimlik
  doğrulaması değil; konum, BYD yanıtı, tanı, kamera görüntüsü/video URL'si,
  ACK ve cihaz kimliği aynı konuya gidiyor. Kimlik doğrulamalı gateway / uçtan
  uca şifreleme yeni altyapı ve abonelik modeli değişikliği gerektirir; kullanıcı
  kararı bekliyor (`SECURITY.md` "Bilinen sınırlar").

### 3.3 Akü koruma doğrulaması (PARTIALLY FIXED, cihazda NOT TESTED)

- `AkuGuard`: `UNKNOWN/LOW_HOLD/LOW/WARN/OK`; geçersiz (8–20 V dışı, NaN) veya
  bayat (>60 sn) okuma sağlıklı sayılmaz (koruma aktifse `LOW_HOLD`, değilse
  `UNKNOWN`); tek düşük okuma `WARN` (durdurmaz); iki ardışık düşük `LOW` +
  stop + tek uyarı; devam için 12.3 V üzeri iki ardışık teyit; 11.8–12.3 V
  histerezis. `SentinelService.akuCheckStop` bu makineyi kullanır; 1200 ms
  uyku kaldırıldı; prefs `aku_low/aku_state/aku_resume` ve `Diag.event("aku")`.
- `ServiceWatchdog.restart` her yeniden başlatmada `wd_restarts`/`wd_last_ms`
  yazar, `Diag.event("watchdog","warn","RESTART")` üretir; `aku_low` iken
  12.3 V üzeri iki teyit olmadan servis başlatmaz.
- Test: `AkuGuardTest` (geçersiz/bayat okuma, tek düşük, iki teyit, LOW_HOLD,
  histerezis, resume) — geçti. NOT TESTED: gerçek sensör kopması, araç voltajı,
  watchdog'un cihazda yeniden başlatması; ServiceWatchdog prefs akışı Android
  `SharedPreferences` gerektirdiği için birim testi yok.

### 3.4 Otomatik testler ve CI kapıları (PARTIALLY FIXED)

Yerel çalıştırılanlar (hepsi geçti):
- `node tools/ci_guard.cjs` → "Guvenlik guard gecti (63 takipli dosya tarandi)."
- `node --test tests/node/` → 9 test, 9 pass, 0 fail.
- `plan3_compile.ps1` (javac main + JUnit) → `MAIN COMPILE OK`,
  `TEST COMPILE OK`, `OK (28 tests)`: `CmdAuthTest` 9, `SecretBoxTest` 6,
  `AkuGuardTest` 6, `RecOutcomeTest` 3, `UpdaterTest` 4.
- `build_local.ps1` → yeni anahtarla imzalı APK üretildi
  (`dist/nobetci-1.0.29960457.apk`).
- PWA: `node check_js.cjs docs/index.html` (JS sözdizimi OK, 98 ID, eksik 0),
  `live_ui_test.cjs`, `byd_ui_test.cjs`, `health_ui_test.cjs` hataları yok.

CI: `.github/workflows/build.yml` yeniden düzenlendi:
1. `test` job: checkout → Node 20 → `ci_guard.cjs` → Node testleri → JDK 17 →
   Android SDK → Gradle 8.7 → `gradle :app:testDebugUnitTest` → test raporu
   artifact. Secret gerektirmez.
2. `build` job (`needs: test`): secret doğrulama → keystore'u `RUNNER_TEMP`'e
   `chmod 600` ile yazma (loglamadan) → `assembleDebug` → geçici keystore
   silme → APK artifact → GitHub Release (`build-N`).
CI koşuları:
- İlk koşu (commit `46bb333`, run 50388797449 / 50388803847): `test` job'unun
  guard, Node testleri ve kurulum adımları geçti; `Java unit tests` başarısız
  oldu. Neden: `app/build.gradle` imza guard'ı `bundleDebugClassesToCompileJar`
  ara görevini de yakalayıp imza secret'ı yokken hata veriyordu. Guard deseni
  `^(assemble|bundle).*(Debug|Release)$` veya `^package.*(Debug|Release)(AndroidTest)?$`
  olarak daraltıldı. Düzeltme gerçek Gradle 8.9 + JDK 17 + Android SDK 34 ile
  bu makinede `gradle :app:testDebugUnitTest` çalıştırılarak doğrulandı:
  5 test sınıfı, 28 test, 0 hata, 0 atlanan.
- İkinci koşu (commit `8993342`, run 50395577409 / 50395586628):
  **`test` job => success** (her iki repoda; guard + 9 Node testi + 28 Java
  testi CI'da geçti). `build` job'u `Validate signing secrets` adımında
  bilinçli olarak başarısız: GitHub Secrets
  (`NOBETCI_KEYSTORE_BASE64`, `NOBETCI_STORE_PASSWORD`,
  `NOBETCI_KEY_PASSWORD`, `NOBETCI_KEY_ALIAS`) tanımlı değil. Bu ortamda
  `gh`/token olmadığı için secret kurulamadı; secret'lar eklendiğinde `build`
  job'u release üretecektir. `build` başarısız olduğu için CI'dan yeni release
  yayınlanmadı.

NOT TESTED: recording EOS/shutdown, incomplete MP4 cleanup (gerçek
MediaExtractor), hardware kayıt senaryoları. Kapsam yüzdesi ölçülmedi (jacoco
yok); "%80 kapsam" iddia edilmiyor.

### 3.5 Gözlemlenebilirlik (PARTIALLY FIXED, cihazda NOT TESTED)

- `Diag`: `park/events.log` JSONL; alanlar `id, ts, dev (rastgele kurulum
  kimliği), ver, comp, sev, res, why`; 256 KB'ta `.1` rotasyonu; `Diag.tail`.
- `Status.json` yeni alanlar: `bydErr`, `ver`, `cmdLast`, `recRes`, `camOk`,
  `wdRestart`; `cmdKey` provisioning durumu; `Status.diag()` sonuna son olaylar.
- PWA `#healthBox` + `renderHealth(o)`: sürüm, son heartbeat, akış/hb, son
  komut, son kayıt, kamera, akü, watchdog, komut güvenliği, BYD durumu/hatası.
- Test: `health_ui_test.cjs` sentetik durumla tüm alanları ve `bydErr=decrypt`
  akışını doğruladı. NOT TESTED: gerçek araç `Status.json` → PWA uçtan uca,
  gerçek watchdog restart kaydı.

## 4. Değişen Dosyalar

Yeni:
- `app/src/main/java/io/burkay/kesif/AkuGuard.java`
- `app/src/main/java/io/burkay/kesif/Diag.java`
- `app/src/main/java/io/burkay/kesif/Mp4Check.java`
- `app/src/main/java/io/burkay/kesif/RecOutcome.java`
- `app/src/test/java/io/burkay/kesif/CmdAuthTest.java`
- `app/src/test/java/io/burkay/kesif/SecretBoxTest.java`
- `app/src/test/java/io/burkay/kesif/AkuGuardTest.java`
- `app/src/test/java/io/burkay/kesif/RecOutcomeTest.java`
- `app/src/test/java/io/burkay/kesif/UpdaterTest.java`
- `tests/node/pwa_queue.test.cjs`
- `tools/ci_guard.cjs`
- `docs/SIGNING_MIGRATION.md`
- `docs/PLAN3_RAPORU.md`

Değişen:
- `app/src/main/java/io/burkay/kesif/AppState.java`
- `app/src/main/java/io/burkay/kesif/Byd.java`
- `app/src/main/java/io/burkay/kesif/CmdAuth.java`
- `app/src/main/java/io/burkay/kesif/ControlLoop.java`
- `app/src/main/java/io/burkay/kesif/MainActivity.java`
- `app/src/main/java/io/burkay/kesif/SecretBox.java`
- `app/src/main/java/io/burkay/kesif/SentinelService.java`
- `app/src/main/java/io/burkay/kesif/ServiceWatchdog.java`
- `app/src/main/java/io/burkay/kesif/Status.java`
- `app/src/main/java/io/burkay/kesif/SurfaceRecorder.java`
- `app/src/main/java/io/burkay/kesif/Updater.java`
- `app/src/main/java/io/burkay/kesif/VideoRecorder.java`
- `docs/index.html` (kuyruk, ACK, `#healthBox`, BYD hata, bildirim gizliliği)
- `docs/sw.js` (`nobetci-v18`)
- `app/build.gradle` (imza env/property, fail-closed guard, test bağımlılıkları)
- `tools/build_apk.ps1` (imza env/signing.properties)
- `.github/workflows/build.yml` (test + build job, secret doğrulama)
- `.gitignore` (keystore, APK, signing.properties)
- `SECURITY.md` (güncel önlemler ve sınırlar)

Takip dışına alınan (dosyalar diskte kaldı):
- `keystore/nobetci.jks`, `dist/*.apk`, `dist/*.apk.idsig`

## 5. Güvenlik Migrasyon Talimatları

- İmza anahtarı: `docs/SIGNING_MIGRATION.md` (yeni anahtar depo dışında,
  GitHub Secrets, araçta elle geçiş, isteğe bağlı geçmiş temizliği).
- Komut anahtarı: Araç Ayarlar → "Yeni anahtar üret" → telefonda PWA Ayarlar >
  Komut Güvenliği'ne aynı anahtarı gir. Anahtar değişimi eski anahtarı anında
  geçersiz kılar.
- BYD "çözülemedi" hatası: araçta AYARLAR > BYD HESABI bilgilerini yeniden
  kaydet (eski kayıt Keystore anahtarı kaybolduysa çözülemez).
- ntfy gizliliği: konu adı parola değildir; hassas veriler için kullanıcı
  kararıyla kimlik doğrulamalı gateway/relay kurulmalı (`SECURITY.md`).

## 6. Kalan Riskler

1. ntfy konusu üzerinden konum/BYD yanıtı/tanı/medya URL'si/ACK düz metin
   gidiyor; konuyu bilen okuyabilir (merkezi eksik risk).
2. Git geçmişindeki eski imza anahtarı/parola temizlenmedi; ifşa olmuş sayılır.
3. GitHub Secrets tanımlı değil → CI `build` job'u şimdilik başarısız olacak;
   `test` job'u çalışır. Secret kurulup yeni anahtarla release üretilene kadar
   CI'dan yeni APK gelmez.
4. Yeni imzalı APK mevcut araç kurulumuna OTA ile kurulamaz; elle yeniden
   kurulum gerekir (veri/BYD/ntfy/komut anahtarı yeniden girilmeli).
5. Kayıt yaşam döngüsü ve MP4 doğrulama, akü sensörü, watchdog, Android
   Keystore ve BYD akışı gerçek cihazda doğrulanmadı.
6. `ControlLoop` ve `ServiceWatchdog` Android bağımlı akışları birim test
   kapsamı dışında; yalnız saf çekirdekler test edildi.
7. Eski `keystore/nobetci.jks` diskte duruyor (izlenmiyor, kullanılmıyor);
   silinmesi kullanıcı onayına bağlı.
8. BYD bulut API'si `kod 3008 - Wrong email or password` (kullanıcı tarafı)
   bu turda değişmedi; BYD işlevselliği kaldırılmadı.
