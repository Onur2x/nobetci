# CURRENT_ARCHITECTURE_AUDIT

Tarih: 2026-12-27. Kapsam: `io.burkay.kesif` (nobetci) Android uygulamasi.
Bu denetim kod okumasina dayanir; cihaz testi ayrica belirtilmedikce yapilmamistir.

## Surecler

| Surec | Bilesenler | Yasam kaynagi |
|---|---|---|
| `io.burkay.kesif` (ana, UID uygulama) | `MainActivity`, `ControlLoop`, `Ntfy`, `WatchdogReceiver`, `BootReceiver`, `ServiceWatchdog`, `KeepAccessibility` (ayni UID, ayri sistem sureci olarak baglanir) | Foreground servisler: `SentinelService`, `KeepAliveService`; alarm: `WatchdogReceiver` (2 dk); `RestarterJobService` |
| `io.burkay.kesif:adb` | `AdbHelperService` (foreground) | `startForegroundService`; 45 sn dongu, backoff 90-900 sn, 10 dk pencerede `AdbHelper.enforceKeepAlive` |
| shell (`uid=2000`) | `io.burkay.kesif.daemon.NobetciDaemon` (`app_process`, Asama 1) | ADB shell uzerinden `setsid sh /data/local/tmp/nobetci_daemon.sh start`; tek kopya PID + watchdog (30 dk'da en fazla 3 yeniden baslatma) |

## Kritik akis

1. **Uyaniklik/olay dongusu (ana surec):** `ControlLoop` (ntfy SSE stream + komut yoklama + periyodik `DURUM` + `watchdogTick` 9 dk yedek), `SentinelService` (kamera acik tutma + `Mcu.ensureAwake`), `KeepAliveService` (foreground, watchdog alarmi).
2. **ADB koprusu (`:adb`):** `AdbClient` minimal ADB TCP (`connect`, `A_AUTH` RSA imza, `shell`, `push`, `shellLine`). `AdbHelperService` baglanir, `KeepAwake.autoEnable` (yalniz yeni baglanti kenari) ve `daemonEnsure` cagirir.
3. **Guc/uyku denemeleri:** `KeepAwake` (AP hold `setprop` + BYD HAL/manager reflection; `stateLevel`: `AP_HOLD_READBACK` / `REQUEST_ACCEPTED` / `NONE`), `Mcu` (`auto` servisi `SVC_KEY=1005`, `setInt` kabulu + 3 sn `getInt` geri okuma; `MCU_WAKE_CONFIRMED` yalniz teyitte), `AdbHelper.enforceKeepAlive` (`enabled_accessibility_services`, `deviceidle whitelist`, appops, `stay_on_while_plugged_in 7`, `svc power stayon true`).
4. **Gozcu:** `WatchdogReceiver` `setExactAndAllowWhileIdle` 2 dk; planlama/teslim telemetrisi (`wdPlanAgo`, `wdRecvAgo`, `wdLate`, `wdRecvCnt`, `wdSameBoot`, `wdPid`, `wdExact`); alarm sirasinda 45 sn PARTIAL_WAKE_LOCK. Ayrica `ServiceWatchdog` (paket degisimi/saat) ve `BootReceiver`.
5. **Uzaktan izleme:** ntfy `https://ntfy.adminforge.de` topic `nobetci-brky-8k3v7q`; PWA `docs/index.html` + `docs/sw.js` (`nobetci-v30`) imzali komut gonderir (`CmdAuth`), `Status.json()` + `diag()` durum uretir.
6. **Telemetri:** `SleepWatch` (boot_id ile reboot/uyku ayrimi), `Diag`/`Trace` (ntfy'ye giden olaylar; `Trace.log` yalniz yerel), `Status` (JSON + metin tani).

## Bilinen zayif noktalar

- Ana surec ve `:adb` ayni paket UID'sidir; BYD'nin paket bazli `force-stop`/guc-kapama temizligi ikisini de oldurebilir. Shell UID daemon bu ayrimi hedefler (Asama 1'de yalniz yasam testi).
- Uyku engelleme yollari: AP hold `setprop` `BAD_LIST` (bu aracta kapali); HAL/manager `rc=0` fiziksel uyaniklik kanitlamiyor; `stay_on` yalniz `mCharging=true` iken gecerli (tani: `mCharging=false`).
- PIL/aku telemetrisi bu aracta sifir (`level:0`, `voltage:0`) → 12V koruma karari guvenilir degil.
- ADB baglantisi ~5-12 dk arayla kopup RSA izni tekrar istiyor; kesin kok neden dogrulanmadi (`KeepAccessibility` otomatik onayliyor).
- `WatchdogReceiver` alarmlari derin uykuda teslim edilmeyebilir (27.12 gecesi 12s 34dk derin uyku kaniti).
