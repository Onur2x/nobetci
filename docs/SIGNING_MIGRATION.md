# İmza Anahtarı Migrasyonu (P0)

Eski `keystore/nobetci.jks` ve sabit parolaları git geçmişinde açıkta olduğu için
**ifşa olmuş** kabul edilir. Bu turda:

- `keystore/nobetci.jks` ve `dist/*.apk` git takibinden çıkarıldı (`git rm --cached`,
  yerel dosyalar silinmedi), `.gitignore`'a keystore/APK/secret desenleri eklendi.
- `app/build.gradle` imza bilgilerini yalnızca ortam değişkeni veya Gradle
  özelliğinden okur (`NOBETCI_KEYSTORE`, `NOBETCI_STORE_PASSWORD`,
  `NOBETCI_KEY_PASSWORD`, `NOBETCI_KEY_ALIAS`). Eksikse APK paketleyen görev net
  hatayla durur; debug anahtarına veya imzasız APK'ya düşmez.
- `tools/build_apk.ps1` imza bilgilerini ortam değişkeni ya da depo dışındaki
  `%USERPROFILE%\.nobetci-signing\signing.properties` dosyasından okur.
- `tools/ci_guard.cjs` takipli keystore/APK dosyalarını ve kaynakta sabit imza
  parolası kalıplarını yakalayıp CI'ı düşürür.

## 1. Yeni anahtar üretimi (bir kez, depo dışında)

```powershell
$dir = Join-Path $env:USERPROFILE ".nobetci-signing"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$ks = Join-Path $dir "nobetci-release.jks"
# PKCS12 keystore'ta anahtar parolasi depo parolasiyla ayni olmalidir (keytool uyarir).
$ksPass = -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 32 | % {[char]$_})
& "C:\Program Files\Java\jdk-23\bin\keytool.exe" -genkeypair -v -keystore $ks `
  -alias nobetci -keyalg RSA -keysize 4096 -validity 10000 `
  -storepass $ksPass -keypass $ksPass `
  -dname "CN=Nobetci, O=Kisisel, C=TR"
@"
keystore=$ks
storePassword=$ksPass
keyPassword=$ksPass
keyAlias=nobetci
"@ | Set-Content -Path (Join-Path $dir "signing.properties") -Encoding UTF8
```

Bu dosyaları **asla** depoya kopyalamayın/yüklemeyin. Yedeklerini şifreli bir
ortamda saklayın; anahtar kaybolursa yeni sürümler eski kurulumların üzerine
yazılamaz.

## 2. GitHub Actions Secrets

Depo → Settings → Secrets and variables → Actions → New repository secret
(`Onur2x/nobetci` ve `burkaybaddal/nobetci` için ayrı ayrı):

| Secret | Değer |
|---|---|
| `NOBETCI_KEYSTORE_BASE64` | `[Convert]::ToBase64String([IO.File]::ReadAllBytes($ks))` (tek satır) |
| `NOBETCI_STORE_PASSWORD` | `storePassword` |
| `NOBETCI_KEY_PASSWORD` | `keyPassword` |
| `NOBETCI_KEY_ALIAS` | `nobetci` |

Workflow `test` job'u (guard + Node + Java testleri) secret gerektirmez.
`build` job'u önce secret'ları doğrular; eksikse net hata mesajıyla durur ve
release üretmez. Keystore runner'da geçici dizine `chmod 600` ile yazılır,
iş bitince silinir; parolalar loglanmaz.

## 3. Mevcut kurulumların geçişi (OTA'yı sessizce kırmamak için)

Android, farklı imzayla imzalanmış APK'yı mevcut uygulamanın üzerine kuramaz
(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Yeni anahtarla imzalanmış ilk sürüm bu
nedenle mevcut araç kurulumuna OTA ile kurulamaz. Plan gereği eski ifşa olmuş
anahtar yeni sürümleri imzalamak için kullanılmaz. Geçiş prosedürü:

1. Araçta **eski uygulamanın** açık `Güncelle` akışı son bir kez çalıştırılmaz;
   yeni sürüm elle kurulur.
2. Araçta BYD e-posta/parola/PIN, ntfy sunucu/konu ve **komut anahtarı** not
   edilir (komut anahtarı zaten telefonla aynı olmalı). Araç uygulaması
   kaldırılmadan önce `dist`/`park` altındaki önemli kayıtlar dışa aktarılır
   (kaldırma uygulama verisini siler; `allowBackup=false`).
3. Eski uygulama araç ekranından kaldırılır (veya `adb uninstall io.burkay.kesif`).
4. Yeni anahtarla imzalanmış APK kurulur (`adb install` veya araç dosya
   yöneticisi). Uygulama içi `Güncelle` bundan sonra yeni anahtarla imzalı
   release'leri doğrulayabilir.
5. Ayarlar'da ntfy sunucu/konu, **komut anahtarı** (en az 16 karakter; araçta
   "Yeni anahtar üret" + telefonda aynısı) ve BYD hesabı yeniden kaydedilir.
   PWA'da komut anahtarı kaydedilmeden hiçbir komut gönderilmez.

`Updater` eski imzaya sahip cihazda yeni imzalı APK'yı indirse bile imza
uyuşmazlığı nedeniyle kurulumu reddeder; bu davranış bilinçlidir.

## 4. Git geçmişinin temizlenmesi (isteğe bağlı, kullanıcı onayı gerekir)

Geçmişteki anahtar ve parola hâlâ herhangi bir klonda okunabilir. Geçmişi
temizlemek için `git filter-repo --path keystore/nobetci.jks --invert-paths`
(veya BFG) ile tüm dallardan kaldırılıp force-push edilmesi ve iş birliği
yapan herkesin klonunu yeniden çekmesi gerekir. Bu işlem geri dönüşü zordur ve
açık PR/klonları etkiler; bu nedenle bu turda **yapılmadı**, talimat olarak
bırakıldı. Geçmiş temizlenene kadar eski anahtar "ifşa olmuş" kabul edilmelidir;
zaten yeni sürümler onunla imzalanmıyor.
