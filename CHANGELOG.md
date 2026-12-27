# CHANGELOG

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
