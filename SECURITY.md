# Güvenlik Notları

Bu proje kişisel kullanım için bir araç içi gözetim uygulamasıdır. Aşağıdaki notlar
bilinçli olarak kabul edilen sınırları ve alınan önlemleri özetler. Plan3 sonrası
durum (ayrıntılı kanıt ve kalan riskler: `docs/PLAN3_RAPORU.md`).

## Alınan önlemler

- **Komut imzası (ZORUNLU):** PWA Ayarlar > Komut Güvenliği bölümüne ve araç
  uygulaması Ayarlar > "komut anahtari" alanına aynı anahtar (en az 16 karakter,
  zayıf/tahmin edilebilir değerler reddedilir) yazılır. Anahtar yoksa veya
  zayıfsa PWA komut göndermez, araç imzasız komutu reddeder ve PWA'ya `ACK` ile
  nedeni bildirir. Araç "Yeni anahtar üret" ile 128 bit rastgele anahtar üretir;
  anahtar değiştirmek (rotation) eski anahtarı anında geçersiz kılar ve nonce
  defterini temizler.
- **Komut yaşam döngüsü ve replay koruması:** Komutlar `cid + ts + nonce +
  HMAC-SHA256` taşır. Araç 5 dakika dışındaki zaman damgalarını, geçersiz
  imzayı ve daha önce kullanılmış nonce'u reddeder. Nonce defteri komut
  çalıştırılmadan ÖNCE kalıcı olarak (`commit`) yazılır; yazılamazsa komut
  reddedilir (fail-closed). ACK durumları: `EXECUTING` (kabul edildi, işliyor),
  `COMPLETED`, `FAILED`, `EXPIRED`. BYD gibi asenkron işlemlerde `EXECUTING`
  hemen, `COMPLETED/FAILED` ancak gerçek sonuç gelince gönderilir.
- **Komut kuyruğu:** PWA çevrimdışıyken yalnızca salt-okunur `stat` ve `diag`
  kuyruğa alınır; `foto`, `byd`, `park`, `dash`, `rec`, `live`, `clear`,
  `update` gecikmeli çalıştırılmaz. Aynı komutun tekrarı kuyruğa eklenmez;
  10 dakikadan eski veya uygun olmayan kayıtlar gönderilmez ve kullanıcıya
  açıkça bildirilir.
- **BYD kimlik bilgileri (fail-secure):** `byd_user/byd_pass/byd_pin` Android
  Keystore içindeki AES-256-GCM anahtarıyla şifrelenir (`SecretBox`). Şifreleme
  veya çözüp doğrulama başarısızsa hiçbir alan yazılmaz, eski kayıt korunur;
  düz metin geri dönüşü yoktur. Eski düz kayıtlar ilk açılışta yalnız
  doğrulanarak şifrelenir. Keystore anahtarı kaybolursa/bozulursa araç ve PWA
  "çözülemedi — yeniden kaydet" uyarısı gösterir. `allowBackup=false`.
- **12V akü koruması:** Okunamayan, geçersiz (8–20 V dışı) veya bayat voltaj
  sağlıklı sayılmaz; koruma aktifken `LOW_HOLD`, değilse `UNKNOWN` olur. Tek
  düşük okuma kaydı durdurmaz; iki ardışık geçerli düşük okuma `LOW` + durdurma
  + uyarı üretir. Devam için 12.3 V üstü iki ardışık teyit gerekir (histerezis).
- **Kayıt bütünlüğü:** Kayıtlar önce `.part` dosyasına yazılır. `stop()`
  idempotenttir; drain thread'i (EOS) tamamlanmadan veya zaman aşımına uğrarsa,
  muxer kapanmazsa ya da dosya `MediaExtractor` ile okunamazsa kayıt
  yayınlanmaz, `.part` silinir ve sonuç "hata" olarak raporlanır.
- **Güncelleme:** `Updater` yalnız HTTPS adresi kabul eder, indirilen APK'nın
  boyutunu ve kurulu uygulamayla imza/paket eşleşmesini doğrular; uyuşmazlıkta
  kurulumu iptal eder.
- **Yapılandırılmış tanı:** `park/events.log` JSON satırları (olay kimliği,
  zaman, kuruluma özel rastgele cihaz kimliği, sürüm, bileşen, önem, sonuç,
  neden) yazar; kimlik bilgileri, PIN, komut anahtarı ve token loglanmaz.

## Bilinen sınırlar ve değerlendirme

- **HMAC sınırı:** HMAC komutun bütünlüğünü ve kaynağını korur; ele geçirilmiş
  tarayıcıyı veya cihazı korumaz. PWA anahtarı `localStorage`'da tutulur
  (tarayıcı mimarisi gereği); XSS/cihaz ele geçirilmesi halinde anahtar
  okunabilir. Telefon PIN'i yalnız arayüz kilididir, komut yetkisi sağlamaz.
- **ntfy konusu kimlik doğrulama değildir:** Mesajlar ntfy sunucusunda (`https://ntfy.adminforge.de`)
  şifresiz taşınır; konu adını bilen okuyabilir/yazabilir. HMAC yazmayı
  engeller (imza doğrulanır) ancak **okumayı engellemez**: konum, BYD yanıtı,
  tanı, kamera görüntüsü/video URL'si, ACK ve cihaz kimliği aynı halka açık
  konuya gider. PWA bildirimlerinde hassas başlıklar için yalnız "Ayrıntı için
  uygulamayı aç" gösterilir; bu veri minimizasyonudur, gizlilik sağlamaz.
  **Değerlendirme:** Kimlik doğrulamalı erişim + uçtan uca gizlilik için
  sunucu taraflı bir gateway (veya kendi sunucunuzda erişim kontrollü ntfy/relay)
  gerekir. Bu, yeni bir altyapı/sunucu ve abonelik modeli değişikliği
  gerektirdiğinden bu turda uygulanmadı; kullanıcı kararı bekliyor.
- **İmza anahtarı rotasyonu:** Eski `keystore/nobetci.jks` ve sabit parolası
  git geçmişinde açığa çıkmıştır ve ifşa olmuş sayılır. Depodan çıkarıldı
  (izlenmesi bırakıldı, `.gitignore` eklendi), yeni anahtar depo dışında
  tutulur ve CI GitHub Secrets kullanır. Git geçmişinin yeniden yazılarak
  temizlenmesi force-push ve tüm klonların yeniden çekilmesini gerektirir;
  bu kullanıcı onayı olmadan yapılmadı. Mevcut kurulumların yeni imzaya geçişi
  ve CI secret kurulumu: `docs/SIGNING_MIGRATION.md`.
- **Eski sabit imza anahtarı depo çalışma dizininde (izlenmeyen) dosya olarak
  durabilir:** Silinmesi kullanıcı onayına bağlıdır; artık hiçbir derleme/CI
  onu kullanmaz.
- **BYD sahte izin yaklaşımı kaldırıldı (Plan4 Aşama 1):** `BydPermissionContext`
  artık `BYDAUTO_*` izinlerini `GRANTED` göstermez; yalnızca passthrough
  `ContextWrapper`'dır (`@Deprecated`). `Vehicle` ve `AndroidHal` gerçek uygulama
  `Context`'i ile çalışır; izin reddi `PERMISSION_DENIED`/`izin_yok` olarak
  raporlanır. Yeni `hal` keşif komutu yalnızca metadata ve salt-okunur
  getter'ları dener; yazma komutu yoktur. `DiagProvider` yalnızca
  `files/diag/hal_discovery.json` ve `files/diag/park_log.txt` (park logu
  paylaşımı için uygulamanın ürettiği anlık kopya) dosyalarını salt-okuma
  açar. `hal_discovery.json` ve `HAL`/`ADBTANI`
  yanıtları cihaz yapılandırması (sınıf/metot adları, firmware, izinler) içerir;
  ntfy konusuna gittiği için diğer tanı verileriyle aynı gizlilik sınırına tabidir
  (bildirimlerde maskelenir). Ayrıntı: `docs/PLAN4_ASAMA1_2_RAPORU.md`.
