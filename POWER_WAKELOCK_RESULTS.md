# POWER_WAKELOCK_RESULTS

Asama 2 henuz baslamadi (Asama 1 cihaz testi bekliyor). Bu dosya mevcut kanitlari ve
uygulamanin durust seviye modelini tutar.

## Bilinen cihaz kanitlari (27.12 gecesi)

- Arac 26.12 23:57Z civari kilitlendi; uygulama 27.12 10:14Z'de yeniden basladi.
- Onceki surec 13s 15dk ayakta; bunun **12s 34dk'si derin uyku**; reboot yok (ayni
  `boot_id e87428fd-0261-4f58-993d-d194d500ac54`), `bootCnt:5`, `procCnt:15`.
- Uyku tanisi: `mWakefulness=Awake` (uyanis sonrasi), `mStayOn=true`,
  `mHoldingWakeLockSuspendBlocker=true`, `mHoldingDisplaySuspendBlocker=true`,
  `mStayOnWhilePluggedInSetting=7`; wake lock'lar `burkay:nobetci`, `burkay:park`,
  `WindowManager SCREEN_BRIGHT`; whitelist `io.burkay.kesif`; appops allow; erisilebilirlik
  listesinde `KeepAccessibility`. **`mCharging=false`**, pil telemetrisi sifir
  (`status:1 level:0 voltage:0 temperature:0`).
- HAL manager yolu `rc=0` ("mgrP=OK mgrPano=OK autoP=OK autoPano=OK") dondurdugu halde ayni
  gece 12s 34dk derin uyku yasandi → API kabulu fiziksel uyaniklik degildir.
- AP hold `setprop` shell'de `BAD_LIST` / exit 2 → bu aracta kapali.
- Planli watchdog alarmi (2 dk) uyku sirasinda teslim edilmedi.

## Uygulamadaki durust seviye modeli

`Status.json()` icindeki `kaLevel` (`KeepAwake.stateLevel`):
- `AP_HOLD_READBACK` — ADB `setprop` sonrasi `STATE=ONLINE` + token geri okundu (bu aracta
  gozlenmedi).
- `REQUEST_ACCEPTED` — yalniz HAL/manager cagrisi `0/OK` dondu; suspend engellendigi
  kanitlanmadi.
- `NONE` — yol yok.

`mcuState` (`Mcu`): `MCU_WAKE_CONFIRMED` yalniz `getInt` geri okumasi 1/10 gosterirse;
`setInt` kabulu `MCU_WAKE_REQUESTED(rejected:code)` / `MCU_WAKE_TIMEOUT` olarak ayri kalir.
`kaLevel` asla `SUSPEND_PREVENTION_PROVEN`'a yukseltilmez; bu ancak ayri olcumle (uyaniklik
sonrasi derin uyku suresinin artmamasi) isaretlenebilir.

## Asama 2 plani

1. `ServiceManager("power")` IBinder + `IPowerManager.acquireWakeLock` runtime imza kesfi.
2. PARTIAL_WAKE_LOCK token saklama, 30 sn / 2 dk / 10 dk acquire-release.
3. `dumpsys power` + `elapsedRealtime - uptimeMillis` farki ile AP suspend olcumu.
4. Acil kapatma/sure siniri; sonuclar bu dosyaya cihaz verisiyle yazilacak.
