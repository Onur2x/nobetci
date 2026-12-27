# DEVICE_TEST_MATRIX

Durum kodlari: GECTI / KALDI / NOT_TESTED. Cihaz testleri bu makineden yapilamaz
(arac ADB'si ve agi erisilebilir degil); asagidaki cihaz satirlari **NOT_TESTED**'dir.
Uygulama icinden `ADB menusu → Shell daemon (baslat + durum)` ve `Status` alanlari
(`dmAlive`, `dmPid`, `dmUid`, `dmHb`, `dmAgo`, `dmTail`) kullanilir.

## Asama 1 — daemon yasami (wake lock yok)

| ID | Test | Nasil | Beklenen | Durum |
|---|---|---|---|---|
| T1.1 | Baslatma | ADB menusu → Shell daemon; `Status` | `dmAlive:true`, `dmUid:"2000"`, `dmPid>0`, `dmVer:"1"` | NOT_TESTED |
| T1.2 | Shell UID kaniti | `ps -A -o PID,UID,NAME | grep nobetci` | UID `2000 (shell)`, ad `nobetci_shell_daemon` | NOT_TESTED |
| T1.3 | 10 dk heartbeat | 10 dk bekle; `dmHb` artar, `dmAgo<15` | ~120 heartbeat, log satirlari 5 sn arayla | NOT_TESTED |
| T1.4 | `am force-stop` dayanikliligi | `am force-stop io.burkay.kesif`; `status` | Daemon yasamaya devam eder, `alive=1`, `hb` artar | NOT_TESTED |
| T1.5 | ADB kopunca devam | ADB'yi kes (WiFi/helper durunca); tekrar baglan → `status` | Ayni PID, `hb` kesintisiz artmis | NOT_TESTED |
| T1.6 | Kilit / kapanma sonrasi | Araci kilitle; uyandiktan sonra `status` | Daemon'un akibeti kaydedilir (yasadi veya AP suspend ile durdu); `dmTail` kanit | NOT_TESTED |
| T1.7 | Kontrollu stop | `Shell daemon durdur` | `alive=0`, PID/state dosyalari yok, logda kapanis satiri | NOT_TESTED |
| T1.8 | Tek kopya | Baslatmayi iki kez cagir; `start` | `already running pid=...`; tek surec | NOT_TESTED |
| T1.9 | Log siniri | Uzun sure / buyuk log | 512 KB'ta `nobetci_daemon.log.1`'e doner | NOT_TESTED |
| T1.10 | APK tazeleme | Guncelleme + yeniden baslatma | Yeni APK yolu loga yazilir, daemon yeniden baslar | NOT_TESTED |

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
