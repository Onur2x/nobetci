# Güvenlik Notları

Bu proje kişisel kullanım için bir araç içi gözetim uygulamasıdır. Aşağıdaki notlar
bilinçli olarak kabul edilen sınırları ve alınan önlemleri özetler.

## Alınan önlemler

- **Komut imzası (opsiyonel):** PWA Ayarlar > Komut Güvenliği bölümüne ve araç
  uygulaması Ayarlar > "komut anahtari" alanına aynı anahtar yazılırsa tüm
  komutlar `ts + nonce + HMAC-SHA256` ile imzalanır. Araç tarafı (`CmdAuth`)
  imzasız, 5 dakikadan eski veya tekrar eden (kalıcı nonce defteri) komutları
  reddeder ve PWA'ya `ACK` mesajıyla nedeni bildirir.
- **Komut kuyruğu:** PWA çevrimdışıyken yalnız durum değiştirmeyen komutlar
  (`stat`, `diag`, `foto`) kuyruğa alınır; 10 dakikadan eski veya durum
  değiştiren komutlar bağlantı gelince gönderilmez.
- **BYD kimlik bilgileri:** `byd_user/byd_pass/byd_pin` Android Keystore
  içindeki AES-256-GCM anahtarıyla şifrelenir (`SecretBox`); eski düz kayıtlar
  ilk açılışta otomatik şifrelenir. `allowBackup=false`.
- **12V akü koruması:** Okunamayan/eski voltaj güvenli sayılmaz; koruma
  duraklatılmış durumda kalır, düşük okuma ancak iki ölçümle teyit edilirse
  kaydı durdurur.
- **Kayıt bütünlüğü:** Kayıtlar önce `.part` dosyasına yazılır; muxer başarıyla
  kapanmadan ve yeterli kare yazılmadan asıl dosya olarak yayınlanmaz.
- **Güncelleme:** `Updater` yalnız HTTPS adresi kabul eder, indirilen APK'nın
  boyutunu ve kurulu uygulamayla imza/paket eşleşmesini doğrular.

## Bilinen sınırlar

- **İmza zorunlu değildir:** Anahtar boş bırakılırsa komutlar imzasız kabul
  edilir (eski kurulumlarla uyumluluk için). Gerçek koruma için hem telefona hem
  araca aynı anahtar girilmelidir.
- **ntfy konusu parola değildir:** Mesajlar ntfy sunucusunda (şu an
  `https://ntfy.envs.net`) şifresiz taşınır; konu adını bilen okuyabilir.
  Hassas veri paylaşılacaksa kendi sunucunuz/relay'iniz gerekir.
- **İmza anahtarı geçmişte ifşa olmuştur:** `keystore/nobetci.jks` (parola
  `nobetci123`) depo geçmişinde açıkta olduğundan bu anahtar artık "eski
  dağıtım anahtarı" sayılmalıdır. Android farklı imzalı APK'yı güncelleme olarak
  kabul etmediğinden, mevcut kurulumları kırmamak için bu anahtar korunmuş;
  yeni anahtara geçiş bir sonraki büyük sürümde araçta elle güncellemeyle
  yapılmalıdır.
- **Telefon PIN'i yalnız arayüz kilididir:** `localStorage`'da SHA-256 özet
  olarak tutulur; komut yetkisi sağlamaz.
