# Plan4 — Aşama 1 ve Aşama 2 Raporu (Kod İncelemesi + ADB Tanılama + BYD HAL Keşfi)

Tarih: 2026-12-19 · Kapsam: yalnızca Aşama 1 (repo kod incelemesi + ADB tanılama) ve Aşama 2 (BYD HAL keşif motoru).
Klima, koltuk, kapı veya başka yazma komutu **geliştirilmedi**.

> **Dürüstlük notu:** Bu makinede bağlı araç veya `adb` yoktur. Aşağıdaki gerçek cihaz
> bulguları **NOT_TESTED**'dır; yalnızca kod incelemesi, JVM birim testleri (sahte
> HAL sınıfları/enjekte shell) ve APK derlemesi doğrulanmıştır. Cihazda `hal` /
> `adbdiag` komutları veya Ayarlar > ADB yardımcı > "BYD HAL keşfi" çalıştırılınca
> gerçek sınıf/metot/izin/çağrı sonuçları `files/diag/hal_discovery.json` ve HAL
> mesajı olarak dönecektir.

## 1. Aşama 1 — Kod incelemesi soruları ve kanıtlar

| # | Soru | Cevap (kod kanıtı) |
|---|---|---|
| 1 | ADB bağlantısı hangi cihazdan hangi cihaza? | Araçtaki Nöbetçi uygulaması (`AdbHelper.conn`) **kendi kendine** TCP ADB kurar: `wifiIp`, `127.0.0.1`, `192.168.10.10`, yerel IPv4 adresleri × 5555 (sonra 5556-5558/5037, `/proc/net/tcp` dinlenen portlar); `127.0.0.1:5555` tercih edilir (`AdbClient.connect`). Telefon ADB kullanmaz. |
| 2 | ADB shell komutları çalıştırılabiliyor mu? | Kod tarafı evet: `AdbClient.shell/shellLine` klasik `shell:` protokolü, `AdbHelper` `id`, `getprop`, `dumpsys`, `pm install -r -t`, `settings put` çalıştırır. Cihazda `Connected` olduğu kullanıcı raporundadır; bu turda gerçek `adbdiag` çıktısı **NOT_TESTED**. Yeni `adbdiag` komutu yalnızca okuma komutları çalıştırır (`AdbDiagnostics`). |
| 3 | Araçtaki BYD servislerine erişilebiliyor mu? | Önceki `Vehicle` çağrıları `BydPermissionContext` ile istemci tarafı izin kontrolünü atlatmaya çalışıyordu; Binder/framework tarafındaki `signature\|privileged` kontrolünü kaldırmaz. Yeni kod sahte izni kaldırdı; erişim gerçek `Context` + `BydHalDiscovery` ile denenir ve sonuç `PERMISSION_DENIED`/`SERVICE_NULL`/`READ_VERIFIED` olarak raporlanır. Gerçek cihaz sonucu **NOT_TESTED**. |
| 4 | BYD servisleri hangi izinleri gerektiriyor? | `AndroidManifest.xml` şu BYDAUTO izinlerini ister: `BYDAUTO_PANORAMA_GET/COMMON`, `BYDAUTO_VEHICLE_DATA_GET`, `BYDAUTO_SPECIAL_GET/SET`, `BYDAUTO_ADAS_GET`, `BYDAUTO_POWER_GET/COMMON/SET`, `BYDAUTO_SETTING_GET/COMMON/SET`, `BYDAUTO_BODYWORK_GET/COMMON`, `BYDAUTO_DOOR_LOCK_GET/COMMON` + `android.car.permission.CAR_VENDOR_EXTENSION`. Bunlar normal uygulamaya verilemez; `BydPermissionAudit` her izin için `granted` ve framework `protectionLevel` değerini (ör. `signature\|privileged`) raporlar. Cihazdaki gerçek değerler **NOT_TESTED**. |
| 5 | Mevcut `Vehicle` gerçekte ne yapabiliyor? | Yalnızca dört okuma dener: `soc` (statistic/energy `getElecPercentageValue`), `auxVolt` (ota/power `getBatteryPowerVoltage`), `range` (`getElecDrivingRangeValue`), `chargeRestMin` (`getChargingRestTime`). Eski kod `getInstance(Context)` imzasını ve sınıf adlarını tahmin ediyordu, `BydPermissionContext` kullanıyordu, `null` servisi kalıcı önbelleğe alıyordu (sonradan hazır olunca hiç dönmüyordu) ve geçersiz değeri `0`/kırpılmış sayıya çevirebiliyordu. Yeni `Vehicle`: gerçek `Context`, `BydHalDiscovery.findGetInstance` ile keşfedilen imza (Context'li veya parametresiz), başarısız servis için süreli yeniden deneme (izin reddi 60 sn, diğer hata 15 sn) ve `HalSignal.scaled` ile doğrulama/ölçek/aralık kontrolü; bilinmeyen değer **-1**, asla 0 değil. Cihazda hâlâ **NOT_TESTED**. |
| 6 | Hangi fonksiyonlar tahmini/eksik? | `Vehicle` sınıf adları (`BYDAuto<Cap>Device`, `BydAuto<Cap>Device`, `<Cap>Device`) hâlâ aday listesidir (gerçek adlar `BydHalDiscovery` ile cihazdan çıkarılacak). Sıcaklık, kapı, cam, lastik basıncı, hız, vites, koltuk, şarj gücü, yakıt/toplam menzil, GPS yerel okuma **henüz yok** (Aşama 3+). `Byd.java` bulut API'si (locate/vin/command) ayrı sağlayıcı olarak duruyor. Sahte izin yaklaşımı kaldırıldı. `BydPermissionContext` artık yalnızca passthrough `ContextWrapper` (deprecated), hiçbir izin vermiyor. |
| 7 | Araç ekranında sürekli çalışan servis var mı? | Evet: `KeepAliveService` (dataSync ön plan), `SentinelService` (park/dashcam, dataSync ön plan), `AdbHelperService` (`:adb` süreci), `RestarterJobService` (JobService), `KeepAccessibility` (erişilebilirlik), `ServiceWatchdog`, `BootReceiver`/`WatchdogReceiver`. Kalıcı bir **yerel HAL telemetri servisi** henüz yok (Aşama 6). |
| 8 | Telefon ↔ araç iletişimi nasıl? | ntfy (`https://ntfy.envs.net`, konu `topic` ve komut kanalı `topic-c`) üzerinden: PWA komutu HMAC ile imzalayıp `-c` konusuna POST eder; araçtaki `ControlLoop` akışı dinler, doğrular, ACK ve durum/tanı/BYD/HAL yanıtlarını ana konuya yazar. Trafik uçtan uca şifreli değil (bkz. `SECURITY.md`). |
| 9 | BYD hesabı olmadan çalışan özellikler | Kamera/AVM, foto, park nöbeti, dashcam, canlı akış, kayıt, temizlik, ADB yardımcı/tanı, ayarlar, PWA komut güvenliği, akü koruması, watchdog, güncelleme (CI release) ve yeni `hal`/`adbdiag` keşif komutları hesapsız çalışır. BYD bulut (`locate/vin/lock/unlock/climate/find_car`) hesap gerektirir; yerel HAL üzerinden hesapsız veri/komut Aşama 3-5'in konusudur. |

### Gerçek eksikler (kod incelemesi)
- BYD HAL sınıflarının gerçek adları/imzaları/izinleri cihazda doğrulanmadı.
- `Vehicle` yalnızca 4 sinyali okuyor; Plan4 §7'deki diğer sinyaller yok.
- Yerel yazma (klima/koltuk/kapı) bilinçli olarak yok.
- `VehicleRepository` / `LocalVehicleProvider` / `CloudVehicleProvider` ayrımı (Plan4 §6) henüz uygulanmadı; `ControlLoop` hâlâ `Byd.java`'yı doğrudan çağırıyor (bu ayrım Aşama 3-6'da yapılacak; bu commit'te kapsam dışı bırakıldı).
- Araç içi kalıcı yerel telemetri servisi, QR eşleştirme, WebRTC/DTLS yok (Aşama 6-8).
- ntfy trafiği şifresiz ve konu adı kimlik doğrulama değil (önceki turdan açık).

## 2. Aşama 1 — Eklenen ADB tanılama

- `AdbDiagnostics.java` (saf Java, `Shell` enjekte edilir): önce `echo adb_ok`, sonra yalnızca okuma komutları:
  `getprop` (display.id, version.incremental, version.release, version.sdk, product.brand, product.model, build.fingerprint),
  `id`, `settings get global adb_enabled`, `service list | grep -i byd`, `pm list packages | grep -i byd`,
  `dumpsys package io.burkay.kesif | grep -i BYDAUTO`, `ls /system/framework | grep -i byd`.
- ADB yoksa/shell yanıt vermezse/exception olursa `ADB TANI: shell=YOK` + `ADB kopuk: ...` raporlanır, çökmez.
- `AdbHelper.shellDiag(c)` mevcut `AdbClient` bağlantısını kullanır; `AdbHelper.diag(c)` çıktısına eklenir.
- Uzaktan imzalı `adbdiag` komutu sonucu `ADBTANI` başlığıyla gönderir; `finishAsync` sonucu gerçek shell durumuna göre `COMPLETED`/`FAILED` olur.

## 3. Aşama 2 — BYD HAL keşif motoru

- `BydHalDiscovery.java` (saf Java, Android'siz test edilebilir):
  - Paket öneki `android.hardware.bydauto.`; adaylar `ClassSource` (framework taraması) + belgelenmiş 3 tohum (`bodywork.BYDAutoBodyworkDevice`, `setting.BYDAutoSettingDevice`, `speed.BYDAutoSpeedDevice`). `$` içeren ve önek dışı adlar elenir, sıralı işlenir.
  - Sınıf başına kaydedilenler: bulundu mu, kategori, tüm `public` metotlar (ad, parametreler, dönüş tipi, modifier, annotation'lar), `getInstance` gerçek imzası (public static, dönüşü sınıf/üst tip, parametresiz veya tek `android.content.Context`; iki varyantta Context'li tercih), servis bağlantı durumu (`SERVICE_OK`, `SERVICE_NULL`, `PERMISSION_DENIED`, `BINDER_ERROR`, `CALL_FAILED`, `NO_GET_INSTANCE`, `CLASS_NOT_FOUND`), salt-okunur çağrı sonucu/exception.
  - Yalnızca salt-okunur adaylar çağrılır: public, static değil, parametresiz, abstract değil, adı `get/is/has` ile başlıyor (`getInstance`/`getClass` hariç), dönüşü ilkel (void/char hariç) veya `String/Number/Boolean/CharSequence`. Setter'lar, parametreli metotlar, static metotlar ve `Object` dönenler **çağrılmaz**. Sınıf başına çağrı sınırı 48.
  - İzin reddi (`SecurityException`) ayrı sayılır; kanıt seviyeleri: `READ_VERIFIED`, `PERMISSION_DENIED`, `DISCOVERED`, `UNSUPPORTED`, `NOT_TESTED`.
  - Değerler `HalSignal` ile doğrulanır: `null` → `NO_DATA`, NaN/Inf → `BAD_VALUE`, sayısal olmayan metin → `BAD_TYPE`; bilinmeyen değer asla 0 değil (`value=NaN`, `valid=false`).
  - `Report`: özet, JSON (`t:"hal"`), `report.writeTo(dosya)`; `permissionAudit` Android tarafında eklenir.
- `AndroidHal.java`:
  - `ClassSource`: `/system/framework`, `/system_ext/framework`, `/vendor/framework`, `/product/framework` altındaki jar/apk'larda `android/hardware/bydauto/**/*.class` girdilerini ve adı byd/framework/service/auto/car içeren jar'ların `classes*.dex` girdilerini `DexFile` ile tarar (geçici kopya yalnızca tarama içindir ve tarama sonunda silinir; hata durumları yutulur).
  - `Bridge`: gerçek uygulama `Context`'i ile reflection; `InvocationTargetException` açılır.
  - `discover(c)` / `saveReport(c,r)` / `runAndSave(c)`: rapor `files/diag/hal_discovery.json`'a yazılır; özet `ayar` prefs'ine (`hal_ts`, `hal_summary`, `hal_found`, `hal_read`, `hal_denied`) kaydedilir. **`BydPermissionContext` kullanılmaz.**
- `BydPermissionAudit.java`: manifestteki BYDAUTO izinlerini gerçek `checkSelfPermission` ve `PackageManager.getPermissionInfo(...).protectionLevel` ile denetler; `decodeProtection` saf fonksiyon olarak test edilir.
- `HalSignal.java`: ham değer, sayısal değer, birim, kaynak (`LOCAL/CLOUD/UNKNOWN`), zaman, geçerlilik ve durum; ölçek (`BAD_SCALE`), aralık (`OUT_OF_RANGE`), bayatlık (`STALE`) kontrolleri.
- `BydPermissionContext.java`: sahte izin kaldırıldı; yalnızca passthrough `ContextWrapper` (`@Deprecated`). Dosya kullanıcı kuralı gereği silinmedi.
- `Vehicle.java`: gerçek Context, keşfedilen `getInstance`, null/hata sonrası süreli yeniden deneme, `HalSignal` doğrulaması; `probe()` durumları `var/izin_yok/servis_yok/imza_yok/binder/hata/yok`.
- `ControlLoop.java`: imza doğrulamalı asenkron `hal` (salt-okunur keşif, `HAL` yanıtı, `finishAsync` okuma kanıtına göre) ve `adbdiag` (`ADBTANI` yanıtı) komutları eklendi. Yazma komutu eklenmedi.
- `MainActivity.java`: ADB yardımcı menüsüne "BYD HAL kesfi (salt okunur)" eklendi (mevcut "ADB tani" da artık ADB tanı bölümünü içerir). HAL sonuç penceresinde **"JSON paylas"** düğmesi vardır; `hal_discovery.json`'ı sistem paylaşım ekranına (WhatsApp/e-posta vb.) verir, ADB gerekmez.
- `DiagProvider.java`: `io.burkay.kesif.diag` yetkili, `exported=false` içerik sağlayıcı; yalnızca `files/diag/hal_discovery.json` dosyasını salt-okuma açar, `DISPLAY_NAME`/`SIZE` sorgusunu yanıtlar.
- `Status.java`: `json`'a `halAgo/halFound/halRead/halDenied/halRes`, `diag`'a HAL keşif özeti eklendi.
- PWA (`docs/index.html`): `HAL` ve `ADBTANI` mesajları tanı kutusunda gösterilir; kilit ekranı bildirimlerinde hassas sayılıp maskelenir. `docs/sw.js` CACHE `nobetci-v20` (v19: HAL/ADBTANI; v20: metin/JSON ntfy ekleri beslemede indirilebilir baglanti olarak gosterilir).

## 4. Testler ve derleme (bu makinede gerçekten çalıştırıldı)

| Kontrol | Komut | Sonuç |
|---|---|---|
| Güvenlik guard | `node tools/ci_guard.cjs` | Geçti |
| PWA kuyruk testleri | `node --test tests/node/` | 9/9 geçti |
| JVM birim testleri | Gradle 8.9 + JDK 17 + Android SDK 34, `:app:testDebugUnitTest` | **51 test, 0 hata, 0 atlanan** (9 sınıf) |
| PWA JS/ID kontrolü | `check_js.cjs docs/index.html` | JS syntax OK, 98 ID, eksik yok |
| PWA UI smoke | `live_ui_test.cjs`, `byd_ui_test.cjs`, `health_ui_test.cjs` | Hata yok |
| Yerel imzalı APK | `build_local.ps1` (yerel imza ile APK) | Başarılı: `dist/nobetci-1.0.29960557.apk`, sertifika SHA-256 `e45fd839a7cd8fcca923a9ba2cc93765150bc57dfb13f48fcd432803b84970ee` |

Yeni test sınıfları: `BydHalDiscoveryTest` (11), `HalSignalTest` (5), `AdbDiagnosticsTest` (4), `BydPermissionAuditTest` (3) + mevcut 28 test.
Kapsanan senaryolar: BYD sınıfı bulunamadı, getInstance yok, getInstance izin reddi, okuma izin reddi, servis bağlantısı koptu (Binder), diğer exception, null servis sonradan hazır oldu, hatalı sensör değeri (NaN/Inf/null/metin), geçersiz ölçekleme, aralık dışı, bayat veri, eşzamanlı keşif, yalnızca salt-okunur metot çağrımı, ADB kopması (null/boş/exception), yalnızca okuma komutu üretimi.

## 5. Kanıt seviyeleri (Plan4 §16)

| Özellik | Seviye | Not |
|---|---|---|
| Sahte izin yaklaşımının üretimden çıkarılması | **FIXED (kod + test)** | `Vehicle`/`AndroidHal` gerçek Context kullanır; `BydPermissionContext` passthrough |
| ADB tanılama toplama mantığı | READ_VERIFIED (JVM, sahte shell) | Gerçek cihazda `ADBTANI` **NOT_TESTED** |
| BYD HAL keşif motoru | READ_VERIFIED (JVM, sahte HAL) | Gerçek cihazda `HAL` **NOT_TESTED** |
| BYD HAL gerçek sınıfları/metotları/izinleri | **DISCOVERED değil** | Cihazda çalıştırılmadı; cihazda `hal` komutuyla çıkarılacak |
| Yerel `Vehicle` okumaları (soc/aux/range/chgmin) | **NOT_TESTED** | Kod doğrulandı, cihaz yok |
| Yerel veri okuma (diğer sinyaller) | **NOT_TESTED / eksik** | Aşama 3 |
| Klima/koltuk/kapı yazma | kapsam dışı | Aşama 4-5 |
| Cihazda `hal_discovery.json` üretimi | **NOT_TESTED** | Android `DexFile`/`ZipFile` yolu gerçek cihazda test edilmedi |
| HAL sonucunu "JSON paylas" ile gönderme | **NOT_TESTED** | Kod + derleme doğrulandı; cihazda paylaşım ekranı denenmedi |

## 6. Cihazda nasıl çalıştırılır

1. Yeni APK'yı araca kurun (`docs/SIGNING_MIGRATION.md` adımları; imza değiştiği için eski kurulumun üzerine OTA olmaz).
2. Araç ekranı: **ADB yardimci > BYD HAL kesfi (salt okunur)** → sonuç penceresi ve `files/diag/hal_discovery.json`.
   Sonuç penceresindeki **"JSON paylas"** düğmesi raporu sistem paylaşım ekranıyla (WhatsApp/e-posta vb.) gönderir; ADB veya bilgisayar gerekmez. Dosya `hal_discovery.json` adıyla gider.
   Sorun halinde **ADB yardimci > ADB tani (bagliyken)** → firmware/BYD servisleri/paketleri/izin dökümü.
3. Telefondan (imzalı komut, Ayarlar > Komut Güvenliği anahtarı girili): `{"cmd":"hal"}` ve `{"cmd":"adbdiag"}`. Sonuçlar `HAL` / `ADBTANI` başlığıyla feed'e düşer; ACK `READ_VERIFIED` veya `shell=OK` durumuna göre `COMPLETED`/`FAILED` olur.
4. Paylaşılan `hal_discovery.json` dosyasını (veya `TANI` çıktısındaki `HAL` özetini) iletirseniz Aşama 3 gerçek sınıf/metot adlarıyla planlanır.

## 7. Sonraki adım (Aşama 3 için hazırlık)

- Cihazdan gelen `hal_discovery.json` ile `READ_VERIFIED` sınıfları `Vehicle`/yeni `VehicleRepository` sinyallerine bağlamak; `PERMISSION_DENIED` olanlar için meşru entegrasyon yolu (OIP/üretici yetkisi) değerlendirmesi.
- Bu rapordan sonra Plan4 gereği önce Aşama 3 (yerel veri okuma) test edilmeli; yazma komutları Aşama 4-5'e kadar eklenmemeli.
