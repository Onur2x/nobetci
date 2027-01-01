package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Telefona gonderilen durum/tani icerigi (Activity'den bagimsiz). */
public final class Status {

    private Status() {
    }

    public static String json(Context c) {
        try {
            JSONObject o = new JSONObject();
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            o.put("t", "st");
            o.put("up", (now - AppState.startMs) / 1000);
            o.put("sentry", AppState.sentryOn
                    || pr.getBoolean("sentry_on", false));
            o.put("rec", AppState.recording);
            o.put("recCam", AppState.recCam);
            o.put("started", Cam.avm().isOpen());
            o.put("cams", AppState.liveCams);
            // Arac kendi LTE internetini kullanir; WiFi alanlari gonderilmez.
            o.put("net", netOnline(c));
            File base = Store.chooseBase(c);
            o.put("used", Store.sizeOf(new File(base, "park")) + Store.sizeOf(new File(base, "video")) + Store.sizeOf(new File(base, "foto")) + Store.sizeOf(new File(base, "sur")));
            o.put("loc", base.getAbsolutePath().contains("emulated") || base.getAbsolutePath().startsWith("/mnt")
                    ? "dahili" : "SD");
            o.put("locPath", base.getAbsolutePath());
            o.put("soc", Vehicle.soc(c));
            o.put("aux", Vehicle.auxVolt(c));
            o.put("range", Vehicle.range(c));
            o.put("chgmin", Vehicle.chargeRestMin(c));
            o.put("mob", -1);
            o.put("mobNet", "");
            o.put("park", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean(SentinelService.PREF_AUTO, false));
            o.put("dash", SentinelService.dashcam);
            o.put("apark", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("auto_park", false));
            o.put("akuLow", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("aku_low", false));
            o.put("akuGuard", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("aku_guard", true));
            o.put("nightAdapt", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("night_adapt", true));
            o.put("hq", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("hq", true));
            boolean bydBroken = SecretBox.broken(pr, "byd_user") || SecretBox.broken(pr, "byd_pass")
                    || SecretBox.broken(pr, "byd_pin");
            o.put("byd", !bydBroken && !SecretBox.get(pr, "byd_user").isEmpty());
            o.put("bydErr", bydBroken ? "decrypt" : (SecretBox.present(pr, "byd_user") ? "" : "none"));
            o.put("akuState", pr.getString("aku_state", "UNKNOWN"));
            o.put("cmdKey", CmdAuth.provisioned(c));
            o.put("ver", Diag.appVersion(c));
            o.put("cmdLast", pr.getString("cmd_last", ""));
            o.put("recRes", AppState.lastRecResult);
            o.put("camOk", Cam.avm().isOpen());
            o.put("wdRestart", pr.getInt("wd_restarts", 0));
            o.put("alarm", c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getBoolean("alarm", false));
            o.put("ai", pr.getBoolean("ai_filter", true));
            // --- teshis: arac kapaninca neden susuldugunu telefonda gormek icin ---
            o.put("scr", pm != null && pm.isInteractive());
            o.put("batt", pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()));
            o.put("adbHelper", pr.getBoolean("adb_helper", false));
            o.put("acc", Protection.isEnabled(c));
            try {
                o.put("adbHold", AdbHelper.onHold(c));
                o.put("adbHoldLeft", AdbHelper.holdRemainingMs(c) / 1000);
                o.put("adbEndp", AdbHelper.endpoint(c));
                o.put("adbLast", Diag.clean(AdbHelper.lastStatus()));
                o.put("oto", Diag.clean(pr.getString("oto_last", "")));
            } catch (Throwable ignored) {
            }
            o.put("sdk", Build.VERSION.SDK_INT);
            // --- uyku: suspend / reboot / surec yeniden baslamasi ---
            o.put("ds", SleepWatch.deepSleepMs() / 1000);
            o.put("dsCnt", pr.getInt("sleep_cnt", 0));
            o.put("dsGap", pr.getLong("sleep_last_gap_s", 0));
            long sleepWakeMs = pr.getLong("sleep_last_wake_ms", 0);
            o.put("dsWakeAgo", sleepWakeMs > 0 ? (now - sleepWakeMs) / 1000 : -1);
            o.put("bootCnt", pr.getInt("boot_cnt", 0));
            o.put("procCnt", pr.getInt("proc_restart_cnt", 0));
            o.put("procGap", pr.getLong("proc_gap_s", 0));
            o.put("stream", ControlLoop.streamAlive());
            o.put("hb", ControlLoop.heartbeatAlive());
            o.put("streamIdle", ControlLoop.streamIdleSec());
            long okMs = Math.max(ControlLoop.lastStatusOkMs(), pr.getLong("status_ok_ms", 0));
            long failMs = pr.getLong("status_fail_ms", 0);
            o.put("statAgo", okMs > 0 ? (now - okMs) / 1000 : -1);
            o.put("statFailAgo", failMs > 0 ? (now - failMs) / 1000 : -1);
            o.put("statRes", pr.getString("status_last", ""));
            o.put("streamRes", pr.getString("stream_last", ""));
            // --- uyku engelleme (AP hold + HAL keep-awake) ---
            o.put("kaOn", pr.getBoolean(KeepAwake.PREF_ON, false));
            o.put("kaAp", pr.getString(KeepAwake.PREF_AP, "yok"));
            o.put("kaHal", pr.getString(KeepAwake.PREF_HAL, "yok"));
            long kaMs = pr.getLong(KeepAwake.PREF_LAST, 0);
            o.put("kaAgo", kaMs > 0 ? (now - kaMs) / 1000 : -1);
            o.put("kaCnt", pr.getInt(KeepAwake.PREF_CNT, 0));
            String hd = pr.getString(KeepAwake.PREF_HAL, "");
            o.put("kaRes", hd.length() > 160 ? hd.substring(0, 160) : hd);
            long halTs = pr.getLong("hal_ts", 0);
            o.put("halAgo", halTs > 0 ? (now - halTs) / 1000 : -1);
            o.put("halFound", pr.getInt("hal_found", 0));
            o.put("halRead", pr.getInt("hal_read", 0));
            o.put("halDenied", pr.getInt("hal_denied", 0));
            String hs = pr.getString("hal_summary", "");
            int nl = hs.indexOf('\n');
            o.put("halRes", nl >= 0 ? hs.substring(0, nl) : hs);
            // Dogrulama seviyesi: API kabulu fiziksel keep-awake sayilmaz.
            o.put("kaLevel", KeepAwake.stateLevel(c));
            // MCU uyandirma: komut kabulu != teyit (readback).
            o.put("mcuState", Mcu.lastState());
            o.put("mcuErr", Diag.clean(Mcu.lastError()));
            long mcuTs = pr.getLong("mcu_ts", 0);
            o.put("mcuAgo", mcuTs > 0 ? (now - mcuTs) / 1000 : -1);
            // Watchdog alarm planlama / teslim telemetrisi.
            o.put("wdRecvCnt", pr.getInt("wd_recv_cnt", 0));
            long wdPlan = pr.getLong("wd_plan_ms", 0);
            long wdRecv = pr.getLong("wd_recv_ms", 0);
            o.put("wdPlanAgo", wdPlan > 0 ? (now - wdPlan) / 1000 : -1);
            o.put("wdRecvAgo", wdRecv > 0 ? (now - wdRecv) / 1000 : -1);
            o.put("wdLate", pr.getLong("wd_late_ms", -1));
            o.put("wdSameBoot", pr.getBoolean("wd_same_boot", true));
            o.put("wdPid", pr.getInt("wd_recv_pid", 0));
            o.put("wdExact", pr.getBoolean("wd_plan_exact", false));
            // --- shell UID daemon (Asama 1: yasam) ---
            // dmAlive: son sorgu (45 sn'lik dongu) taze ise ve o sorguda daemon canliysa.
            // dmAgo: son basariyla okunan heartbeat'in yasi. Sorgu gecikirse yanlislikla
            // "KAPALI" dememek icin esik sorgu yasina (120 sn) baglidir.
            long dmEp = pr.getLong("dm_epoch_ms", 0);
            long dmQ = pr.getLong("dm_query_ms", 0);
            long dmQAge = dmQ > 0 ? (now - dmQ) / 1000 : -1;
            long dmAgo = dmEp > 0 ? (now - dmEp) / 1000 : -1;
            o.put("dmAlive", pr.getBoolean("dm_alive", false) && dmQAge >= 0 && dmQAge < 120);
            o.put("dmFrozen", pr.getBoolean("dm_frozen", false));
            o.put("dmPid", pr.getInt("dm_pid", 0));
            o.put("dmUid", pr.getString("dm_uid", ""));
            o.put("dmVer", pr.getString("dm_ver", ""));
            o.put("dmHb", pr.getLong("dm_hb", 0));
            o.put("dmAgo", dmAgo);
            o.put("dmQAge", dmQAge);
            o.put("dmTail", pr.getString("dm_tail", ""));
            // Wrapper / proses kimligi, cikis nedeni ve restart ayri izlenir.
            o.put("dmWrapperPid", pr.getInt("dm_wrapper_pid", 0));
            o.put("dmProcessPid", pr.getInt("dm_process_pid", pr.getInt("dm_pid", 0)));
            o.put("dmProcessUid", pr.getString("dm_process_uid", pr.getString("dm_uid", "")));
            o.put("dmLastHb", dmEp);
            o.put("dmHbAge", dmAgo);
            o.put("dmExitCode", pr.getInt("dm_exit_code", -1));
            o.put("dmExitReason", pr.getString("dm_exit_reason", ""));
            o.put("dmRestartCount", pr.getInt("dm_restart_count", 0));
            o.put("dmLifeState", pr.getString("dm_life_state", ""));
            o.put("dmErrTail", pr.getString("dm_err_tail", ""));
            // BYDMate CommandDaemon uyarlamasi: guc, kamera, ag, kuyruk, supervisor.
            o.put("dmWakeLock", pr.getString("dm_wake_lock", ""));
            o.put("dmWlBackend", pr.getString("dm_wl_backend", ""));
            o.put("dmParkRemainingSec", pr.getString("dm_park_remaining_sec", ""));
            o.put("dmSuspendedMs", pr.getString("dm_suspended_ms", ""));
            o.put("dmSuspendedFrozenMs", pr.getString("dm_suspended_frozen_ms", ""));
            o.put("dmSuspendReports", pr.getString("dm_suspend_reports", ""));
            o.put("dmAppAlive", pr.getString("dm_app_alive", ""));
            o.put("dmAppBeaconAge", pr.getString("dm_app_beacon_age", ""));
            o.put("dmTakeover", pr.getString("dm_takeover", ""));
            o.put("dmCameraState", pr.getString("dm_camera_state", ""));
            o.put("dmCameraFrames", pr.getString("dm_camera_frames", ""));
            o.put("dmCameraFails", pr.getString("dm_camera_fails", ""));
            o.put("dmCameraLastBytes", pr.getString("dm_camera_last_bytes", ""));
            o.put("dmCameraLastCaptureMs", pr.getString("dm_camera_last_capture_ms", ""));
            o.put("dmCamErr", pr.getString("dm_cam_err", ""));
            o.put("ekranProbe", pr.getString("dm_ekran_probe", ""));
            o.put("nobet", pr.getString("dm_nobet", ""));
            o.put("nobetDurum", pr.getString("dm_nobet_durum", ""));
            o.put("nobetKaynak", pr.getString("dm_nobet_kaynak", ""));
            o.put("nobetTespit", pr.getString("dm_nobet_tespit", ""));
            o.put("nobetOlay", pr.getString("dm_nobet_olay", ""));
            o.put("nobetKareMs", pr.getString("dm_nobet_kare_ms", ""));
            o.put("nobetIslemMs", pr.getString("dm_nobet_islem_ms", ""));
            o.put("nobetSonYon", pr.getString("dm_nobet_son_yon", ""));
            o.put("nobetModel", pr.getString("dm_nobet_model", ""));
            o.put("nobetDurumJson", pr.getString("dm_nobet_durum_json", ""));
            o.put("dmMotionTriggers", pr.getString("dm_motion_triggers", ""));
            o.put("dmEvents", pr.getString("dm_events", ""));
            o.put("dmQueued", pr.getString("dm_queued", ""));
            o.put("dmQueueSent", pr.getString("dm_queue_sent", ""));
            o.put("dmNetHttp", pr.getString("dm_net_http", ""));
            o.put("dmNetWifi", pr.getString("dm_net_wifi", ""));
            o.put("dmNetLte", pr.getString("dm_net_lte", ""));
            o.put("dmNetFails", pr.getString("dm_net_fails", ""));
            o.put("dmRelaunch", pr.getString("dm_relaunch", ""));
            o.put("dmHandoffs", pr.getString("dm_handoffs", ""));
            o.put("dmAppCmd", pr.getString("dm_app_cmd", ""));
            o.put("dmUserClosed", pr.getString("dm_user_closed", ""));
            o.put("dmDaemonHbFresh", pr.getBoolean("dm_daemon_hb_fresh", false));
            o.put("userClosedFlag", UserClose.isClosed(c));
            // ADB bekleme nedeni + RSA otomasyon durumu.
            o.put("adbWaitReason", Diag.clean(AdbHelper.waitReason(c)));
            o.put("adbPromptDetected", AdbHelper.promptDetected(c));
            o.put("adbPromptApproved", AdbHelper.promptApproved(c));
            // Uyku tanisi: yerel rapor hemen, ADB raporu arka planda.
            o.put("diagLocalComplete", pr.getBoolean("diag_local_complete", false));
            o.put("diagAdbComplete", pr.getBoolean("diag_adb_complete", false));
            o.put("ts", now / 1000);
            return o.toString();
        } catch (Throwable t) {
            return "{\"t\":\"st\"}";
        }
    }

    public static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        long now = System.currentTimeMillis();
        long up = (now - AppState.startMs) / 1000;
        SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        long okMs = Math.max(ControlLoop.lastStatusOkMs(), pr.getLong("status_ok_ms", 0));
        long failMs = pr.getLong("status_fail_ms", 0);
        sb.append("ust=").append(up / 60).append("dk ");
        sb.append("sentry=").append(AppState.sentryOn ? "ACIK" : "kapali")
                .append(" park=").append(pr.getBoolean(SentinelService.PREF_AUTO, false) ? "ACIK" : "kapali")
                .append(" avm=").append(Cam.avm().isOpen())
                .append(" koruma=").append(Protection.isEnabled(c) ? "ACIK" : "kapali")
                .append(" adb5555=").append(Protection.localAdbOpen() ? "ACIK" : "kapali")
                .append(" yer=").append(Store.describe(c)).append('\n');
        sb.append("ekran=").append(pm != null && pm.isInteractive() ? "ACIK" : "kapali")
                .append(" pilMuaf=").append(pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()) ? "EVET" : "HAYIR")
                .append(" adbYardimci=").append(pr.getBoolean("adb_helper", false) ? "ACIK" : "kapali")
                .append(" sdk=").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("uyku: ").append(SleepWatch.summary(c)).append('\n');
        long dmEp = pr.getLong("dm_epoch_ms", 0);
        long dmQ = pr.getLong("dm_query_ms", 0);
        long dmQAge = dmQ > 0 ? (now - dmQ) / 1000 : -1;
        long dmAgo = dmEp > 0 ? (now - dmEp) / 1000 : -1;
        boolean dmAlive = pr.getBoolean("dm_alive", false) && dmQAge >= 0 && dmQAge < 120;
        boolean dmFrozen = dmAlive && pr.getBoolean("dm_frozen", false);
        sb.append("shellDaemon: ").append(!dmAlive ? "KAPALI" : (dmFrozen ? "DONMUS" : "CALISIYOR"))
                .append(" pid=").append(pr.getInt("dm_pid", 0))
                .append(" uid=").append(pr.getString("dm_uid", ""))
                .append(" hb=").append(pr.getLong("dm_hb", 0))
                .append(" ago=").append(dmAgo).append("sn")
                .append(" sorgu=").append(dmQAge).append("sn once")
                .append(" ver=").append(pr.getString("dm_ver", ""))
                .append(" wrapper=").append(pr.getInt("dm_wrapper_pid", 0))
                .append(" exit=").append(pr.getInt("dm_exit_code", -1))
                .append(" neden=").append(pr.getString("dm_exit_reason", ""))
                .append(" restart=").append(pr.getInt("dm_restart_count", 0))
                .append(" life=").append(pr.getString("dm_life_state", "")).append('\n');
        String dmErr = pr.getString("dm_err_tail", "");
        if (dmErr != null && !dmErr.isEmpty()) {
            sb.append("shellDaemonStderr: ").append(dmErr).append('\n');
        }
        sb.append("shellDaemonGuc: wl=").append(pr.getString("dm_wake_lock", "?"))
                .append(" backend=").append(pr.getString("dm_wl_backend", "?"))
                .append(" parkKalan=").append(pr.getString("dm_park_remaining_sec", "?")).append("sn")
                .append(" suspend=").append(pr.getString("dm_suspended_ms", "?")).append("ms")
                .append(" donma=").append(pr.getString("dm_suspended_frozen_ms", "?")).append("ms")
                .append(" app=").append(pr.getString("dm_app_alive", "?"))
                .append(" beaconYas=").append(pr.getString("dm_app_beacon_age", "?")).append("ms")
                .append(" devir=").append(pr.getString("dm_takeover", "?"))
                .append(" kamera=").append(pr.getString("dm_camera_state", "?"))
                .append("/").append(pr.getString("dm_camera_frames", "0"))
                .append(" kare=").append(pr.getString("dm_camera_last_bytes", "0")).append("B")
                .append(" sure=").append(pr.getString("dm_camera_last_capture_ms", "?")).append("ms")
                .append(" hareket=").append(pr.getString("dm_motion_triggers", "0"))
                .append(" olay=").append(pr.getString("dm_events", "0"))
                .append(" kuyruk=").append(pr.getString("dm_queued", "0"))
                .append(" net=").append(pr.getString("dm_net_http", "?"))
                .append(" wifi=").append(pr.getString("dm_net_wifi", "?"))
                .append(" lte=").append(pr.getString("dm_net_lte", "?"))
                .append(" relaunch=").append(pr.getString("dm_relaunch", "0"))
                .append(" handoff=").append(pr.getString("dm_handoffs", "0")).append('\n');
        sb.append("adbBekleme: ").append(Diag.clean(AdbHelper.waitReason(c)))
                .append(" prompt=").append(AdbHelper.promptDetected(c) ? 1 : 0)
                .append(" onay=").append(AdbHelper.promptApproved(c) ? 1 : 0)
                .append(" taniYerel=").append(pr.getBoolean("diag_local_complete", false) ? 1 : 0)
                .append(" taniAdb=").append(pr.getBoolean("diag_adb_complete", false) ? 1 : 0).append('\n');
        String otoScan = pr.getString("oto_scan", "");
        if (otoScan != null && !otoScan.isEmpty()) {
            sb.append("otoTarama: ").append(otoScan).append('\n');
        }
        sb.append("uykuengel: ").append(KeepAwake.isEnabled(c) ? "ACIK" : "kapali")
                .append(" | ").append(KeepAwake.summary(c)).append('\n');
        sb.append("akis=").append(ControlLoop.streamAlive() ? "canli" : "YOK")
                .append(" hb=").append(ControlLoop.heartbeatAlive() ? "canli" : "YOK")
                .append(" streamIdle=").append(ControlLoop.streamIdleSec()).append("sn")
                .append(" sonDurum=").append(okMs > 0 ? ((now - okMs) / 1000) + "sn once" : "hic")
                .append(" sonHata=").append(failMs > 0 ? ((now - failMs) / 1000) + "sn once" : "yok")
                .append(" sonuc=").append(pr.getString("status_last", ""))
                .append(" streamSon=").append(pr.getString("stream_last", "")).append('\n');
        sb.append("byd: ").append(Vehicle.probe(c))
                .append(" | soc=").append(Vehicle.soc(c))
                .append(" 12V=").append(Vehicle.auxVolt(c))
                .append(" km=").append(Vehicle.range(c)).append('\n');
        long halTs = pr.getLong("hal_ts", 0);
        String halSummary = pr.getString("hal_summary", "");
        if (halTs > 0 && !halSummary.isEmpty()) {
            sb.append("--- HAL kesfi (")
                    .append(halTs > 0 ? ((now - halTs) / 1000) + "sn once" : "hic")
                    .append(", izin_taklidi=YOK) ---\n")
                    .append(halSummary).append('\n');
        } else {
            sb.append("--- HAL kesfi: henuz yapilmadi ---\n");
        }
        sb.append("--- dosyalar ---\n").append(listPark(c)).append('\n');
        String ev = Diag.tail(c, 1200);
        if (!ev.isEmpty()) sb.append("--- olaylar (son) ---\n").append(ev).append('\n');
        sb.append("--- log (son) ---\n").append(tailParkLog(c));
        return sb.toString();
    }

    private static String listPark(Context c) {
        try {
            File dir = Store.sub(c, "park");
            File[] fs = dir.listFiles();
            if (fs == null || fs.length == 0) return "(park klasoru bos - kayit yok)";
            java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            StringBuilder sb = new StringBuilder();
            int n = 0;
            long total = 0;
            for (File f : fs) {
                total += f.length();
                if (n < 12) sb.append(f.getName()).append("  ").append(Store.human(f.length())).append('\n');
                n++;
            }
            sb.insert(0, "toplam " + n + " dosya, " + Store.human(total) + "\n");
            return sb.toString();
        } catch (Throwable t) {
            return "liste hata: " + t;
        }
    }

    private static String tailParkLog(Context c) {
        try {
            File f = new File(Store.sub(c, "park"), "log.txt");
            if (!f.exists()) return "(park log yok - Park Nobeti henuz calismadi)";
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - 4000);
            raf.seek(from);
            byte[] b = new byte[(int) (len - from)];
            raf.readFully(b);
            raf.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "log okunamadi: " + t;
        }
    }

    private static boolean netOnline(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return false;
        }
    }
}
