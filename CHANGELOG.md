# CHANGELOG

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
