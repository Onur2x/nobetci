# PARK_SENTRY_VALIDATION

Durum: **COZULMEDI** (asamali calisma suruyor; Asama 1 cihaz testi bekliyor).

## Katmanli durum (bilinmeyen "calisiyor" gosterilmez)

| Katman | Alan | Durum |
|---|---|---|
| Daemon sureci yasiyor | `dmAlive`, `dmPid`, `dmUid`, `dmHb`, `dmAgo` | NOT_TESTED (kod hazir, Asama 1) |
| AP uyanik | `wdLate`, `wdRecvCnt`, `SleepWatch` alanlari | Bilinmiyor (cihaz testi yok) |
| Uyku engelleme | `kaLevel`, `kaOn`, `kaAp`, `kaHal`, `mcuState` | `REQUEST_ACCEPTED` / `NONE`; kanitlanmis suspend engelleme yok |
| Ag cevrimici | `stream`, `hb`, `statAgo` | Uyanikken calisiyor; uykuda kesiliyor |
| Kamera akisi | `SentinelService`/`Cam` | Uyanikken calisiyor; uykuda test edilmedi |
| Olay / klip / bildirim / PWA goruntusu | ntfy + PWA | Uyanikken dogrulandi; park halinde uctan uca dogrulanmadi |

## "Cozuldu" kabul kriteri

- Kamera karelerinin park halinde kesintisiz alinmasi,
- Uctan uca olay testi (hareket → kayit/klip → ntfy bildirimi → PWA'da goruntuleme),
- 6 saatlik park testinde kesinti olcumu.
Bu kriterler saglanana kadar rapor sonucu **COZULMEDI** (veya en iyi halde **KISMEN
COZULDU**) olarak kalir; "cozuldu" denmez.
