# REFERENCE_DAEMON_ANALYSIS

Kaynak: `https://github.com/scroodge/BYDMate-own` (webfetch, 2026-12-27):
- `docs/REMOTE_COMMAND_DAEMON.md`
- `tools/start_voltflow_cmd.sh`
- `app/src/main/kotlin/com/bydmate/app/daemon/CommandDaemon.kt`

## Neden ayri daemon

BYDMate dokumanina gore arac parka gecince (`collectPowerOffEvent` → `quickboot`) uygulama
paketini (`com.bydmate.app` / `dev.scroodge.cloudevmate`) **force-stop** eder; uygulama
surecindeki komut yoklayicisi bu anda olur. DI+ (`aps_diplus`) ve Overdrive
(`acc_sentry_daemon`) gibi bilesenler ise **shell UID'li `app_process`** sureci olarak
calisir; "uygulama" paketi olmadiklari icin paket force-stop'undan etkilenmezler.

## Referans tasarim noktalari

- **Baslatici script (`start_voltflow_cmd.sh`):** `/system/bin/sh`; `setsid` ile arka planda
  baslatir; script hedef APK icindeki sinifi `CLASSPATH="$APK" app_process /system/bin ...
  <sinif>` ile calistirir. Script bir `sh` sureci oldugu icin guncellemeyi ancak elle yeniden
  baslatma okur; bu yuzden yeni APK'lar daemon'u yeniden baslatir (surum tazeleme).
- **Daemon (`CommandDaemon.kt`):** `android.os.ServiceManager` uzerinden `power` servisine
  `IBinder` alir, `IPowerManager` runtime imzasini reflection ile kesfeder; wake lock
  token'i saklar ve birakir. `/sys/power/wake_lock` yazimi bu unite uzerinde `EACCES`
  oldugu icin Binder yolu tercih edilir. Daemon ayni zamanda ana uygulamayi denetler
  (AppSupervisor) ve komutlari `autoservice`/di+ uzerinden yurutur.
- **Android 10 (API 29) `acquireWakeLock` imzasi:** referans dokumani imza farkli
  surumlerde degistigini ve cagrinin runtime'da imza eslestirmesiyle yapilmasi gerektigini
  vurgular; sabit imza varsayimi kirilgandir.

## Bizim icin cikarimlar

1. Stage 1'de once **surec yasami** kanitlanmali: shell UID, `setsid` ile ADB oturumu
   kapansa da devam, `am force-stop io.burkay.kesif` sonrasi devam, tek kopya, kontrollu
   durdurma. Wake lock bu asamada yok.
2. Stage 2'de `ServiceManager("power")` → `IBinder` → `IPowerManager` reflection ile
   `PARTIAL_WAKE_LOCK` denenir; token saklanir, sureli acquire/release ve AP suspend olcumu
   (`dumpsys power` + `elapsedRealtime` - `uptimeMillis` farki) yapilir.
3. Referans uygulamanin `force-stop` gozlemi bizim aracta dogrulanmadi; bizde 27.12
   gecesi reboot yoktu, surec 13s 15dk sonra yeniden basladi (derin uyku). Stage 1 testi
   bu farki netlestirecek.
4. Referansin `/sys/power/wake_lock` erisimi `EACCES`; ayni varsayimla baslamayip cihazda
   test edecegiz (Stage 2).
