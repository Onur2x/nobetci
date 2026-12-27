# DEVICE_TEST_MATRIX

Durum kodlari: GECTI / KALDI / NOT_TESTED. Cihaz testleri bu makineden yapilamaz
(arac ADB'si ve agi erisilebilir degil); asagidaki cihaz satirlari **NOT_TESTED**'dir.
Uygulama icinden `ADB menusu → Shell daemon (baslat + durum)` ve `Status` alanlari
(`dmAlive`, `dmPid`, `dmUid`, `dmHb`, `dmAgo`, `dmTail`, `dmWrapperPid`, `dmProcessPid`,
`dmProcessUid`, `dmLastHb`, `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`,
`dmLifeState`, `dmErrTail`, `adbWaitReason`, `adbPromptDetected`, `adbPromptApproved`,
`diagLocalComplete`, `diagAdbComplete`) kullanilir.

## Asama 1 — daemon yasami (wake lock yok)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| T1.1 | Baslatma | ADB menusu → Shell daemon; `Status` | `dmAlive:true`, `dmUid:"2000"`, `dmPid>0`, `dmVer:"1"` | NOT_TESTED |
| T1.2 | Shell UID kaniti | `ps -A -o PID,UID,NAME | grep nobetci` | UID `2000 (shell)`, ad `nobetci_shell_daemon` | NOT_TESTED |
| T1.3 | 10 dk heartbeat | 10 dk bekle; `dmHb` artar, `dmAgo<15` | ~120 heartbeat, log satirlari 5 sn arayla | NOT_TESTED |
| T1.4 | `am force-stop` dayanikliligi | `am force-stop io.burkay.kesif`; `status` | Daemon yasamaya devam eder, `alive=1`, `hb` artar | NOT_TESTED |
| T1.5 | ADB kopunca devam | ADB'yi kes (WiFi/helper durunca); tekrar baglan → `status` | Ayni PID, `hb` kesintisiz artmis | NOT_TESTED |
| T1.6 | Kilit / kapanma sonrasi | Araci kilitle; uyandiktan sonra `status` | Daemon'un akibeti kaydedilir (yasadi veya AP suspend ile durdu); `dmTail` kanit | NOT_TESTED |
| T1.7 | Kontrollu stop | `Shell daemon durdur` | `alive=0`, `.pid` yok, **`.state` korunur** (son kanit), `.life` state=stopped, logda kapanis satiri | NOT_TESTED |
| T1.8 | Tek kopya | Baslatmayi iki kez cagir; `start` | `already running pid=...`; tek surec | NOT_TESTED |
| T1.9 | Log siniri | Uzun sure / buyuk log | 512 KB'ta `nobetci_daemon.log.1`'e doner | NOT_TESTED |
| T1.10 | APK tazeleme | Guncelleme + yeniden baslatma | Yeni APK yolu loga yazilir, `.life` `apk=` guncellenir, daemon yeniden baslar | NOT_TESTED |

## GOREV 1-5 — olum teshisi, ADB/RSA, yeni durum alanlari (NOT_TESTED)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| G1.1 | Wrapper/PID ayrimi | `Shell daemon`; `Status` | `dmWrapperPid`, `dmProcessPid`, `dmProcessUid:"2000"`, `dmLifeState:"running"` dolu | NOT_TESTED |
| G1.2 | Olum sonrasi kanit korunur | Daemon oldukten sonra `sh nobetci_daemon.sh status`; dosyalari oku | `.state`, `.state.prev`, `.pid.prev`, `.life`, `.err` mevcut; `.life` exit_code/exit_reason/restarts dolu | NOT_TESTED |
| G1.3 | Stderr kaybi yok | Cikis/cokme sonrasi `tail /data/local/tmp/nobetci_daemon.err` | Onceki stderr satirlari korunmus (append); 64 KB ustu `.err.1` | NOT_TESTED |
| G1.4 | Ani olum nedeni | Daemon/wrapper oldurilup status | `exit_reason="signal 9 (rc=137)..."` veya `"wrapper/daemon aniden oldu..."`; restart sayaci artar | NOT_TESTED |
| G2.1 | ADB kesilince 30 dk | ADB istemcisini kes, 30 dk bekle, `am force-stop` sonrasi heartbeat | `dmProcessPid` ayni, `dmLastHb`/`dmHbAge` ilerler; 30 dk sonunda yasam | NOT_TESTED |
| G2.2 | Force-stop dayanikliligi | `am force-stop io.burkay.kesif`; heartbeat | Daemon ayni PID ile devam eder | NOT_TESTED |
| G2.3 | Kilit sonrasi | Araci kilitle; 30 dk sonra status | Yasadiysa `dmAlive`; olduyse `dmExitCode`/`dmExitReason`/`dmRestartCount` kanit | NOT_TESTED |
| G2.4 | Wrapper restart | Daemon'u oldur (`kill -9`); 10 sn sonra status | `dmRestartCount` artar, yeni `dmProcessPid`, wrapper ayni | NOT_TESTED |
| G3.1 | uykudiag hemen | PWA → Uyku tanisi (ADB kapali/onaysiz) | `UYKU TANISI` yerel rapor 2 dk icinde gelir; ACK gecikmez | NOT_TESTED |
| G3.2 | ADB arka plan | Ayni anda `UYKU ADB` notu | `onay bekleniyor` veya `ADB tanisi alinamadi`; `diagLocalComplete:true`, `diagAdbComplete:false` | NOT_TESTED |
| G3.3 | Sonradan baglanma | ADB baglaninca | `UYKU TANISI (ADB)` + ek; `diagAdbComplete:true`, `adbWaitReason:""` | NOT_TESTED |
| G3.4 | Bloklama yok | uykudiag sirasinda PWA `stat`/`komut` | Kontrol dongusu ve watchdog cevap verir; 120 sn bekleme yok | NOT_TESTED |
| G4.1 | RSA tani satiri | RSA penceresi acik; `Status` / diag | `otoTarama: pkg= pencere= kilit= erisim=1 metin=1 secenek=.. tik=.. neden=..` | NOT_TESTED |
| G4.2 | Her zaman izin ver | RSA penceresi; OTO | `RSA 'Her zaman izin ver' tiklandi: true ...`; `adbPromptApproved:true` | NOT_TESTED |
| G4.3 | Basarisiz tiklama | Kutu tiklanamazsa | `BASARISIZ neden=ACTION_CLICK reddedildi (N/3)`; 3'ten sonra tekrar yok, `OTO` mesaji | NOT_TESTED |
| G4.4 | Kilitli ekran | RSA penceresi kilitliyken | Tiklama yok; `neden=ekran kilitli; tiklama yok` | NOT_TESTED |
| G5.1 | Yeni alanlar | `stat` JSON | `dmWrapperPid`, `dmProcessPid`, `dmProcessUid`, `dmLastHb`, `dmHbAge`, `dmExitCode`, `dmExitReason`, `dmRestartCount`, `adbWaitReason`, `adbPromptDetected`, `adbPromptApproved`, `diagLocalComplete`, `diagAdbComplete` mevcut | NOT_TESTED |

## Asama 2 — guc / wake lock (Asama 1 gectikten sonra)

| ID | Test | Beklenen | Durum |
|---|---|---|---|
| T2.1 | `ServiceManager("power")` erisimi | IBinder alinir; `IPowerManager` imzasi runtime'da eslesir | NOT_TESTED |
| T2.2 | `PARTIAL_WAKE_LOCK` acquire/release 30 sn / 2 dk / 10 dk | `dumpsys power` wake lock listesinde gorunur, birakinca kaybolur | NOT_TESTED |
| T2.3 | AP suspend olcumu | `elapsedRealtime - uptimeMillis` farki sure boyunca artmaz | NOT_TESTED |
| T2.4 | Acil kapatma / sure siniri | Daemon cokse bile kilit serbest kalir | NOT_TESTED |
| T2.5 | 12V bilinmiyorsa guvenli davranis | Pil telemetrisi sifirsa "guvenli" denmez, kayit dusulur | NOT_TESTED |

## Asama 3-5 (ozet)

- Ag/WiFi: salt okunur ag erisimi testi (WiFi ayarlarina dokunulmaz) — NOT_TESTED.
- Kamera/olay/klip/bildirim/PWA: `DAEMON_ALIVE`, `AP_AWAKE`, `NETWORK_ONLINE`,
  `CAMERA_STREAMING`, `EVENT_DETECTED`, `CLIP_SAVED`, `NOTIFICATION_SENT`,
  `REMOTE_VIEW_AVAILABLE` ayri ayri olculur — NOT_TESTED.
- Kararlilik: 6 saatlik park testi (uyaniklik + kare + uctan uca olay) — NOT_TESTED.
