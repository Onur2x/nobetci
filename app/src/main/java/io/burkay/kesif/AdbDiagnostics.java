package io.burkay.kesif;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ADB uzerinden salt-okunur cihaz/firmware/BYD tani toplama (Plan4 Asama 1).
 * Yalnizca okuma komutlari calistirir: getprop, id, settings get, service list,
 * pm list packages, dumpsys package, ls. Hicbir ayar/yetki/uygulama degistirmez.
 * Android'e bagimli degildir; Shell enjekte edilir.
 */
public final class AdbDiagnostics {

    /** ADB shell komutunu calistirir; baglanti yoksa/yanit yoksa null dondurur. */
    public interface Shell {
        String run(String command);
    }

    public static final String CMD_ECHO = "echo adb_ok";
    public static final String[] PROP_KEYS = {
            "ro.build.display.id",
            "ro.build.version.incremental",
            "ro.build.version.release",
            "ro.build.version.sdk",
            "ro.product.brand",
            "ro.product.model",
            "ro.build.fingerprint"
    };

    public static final class Report {
        public final boolean adbOk;
        public final String error;
        public final Map<String, String> props;
        public final String shellId;
        public final String adbEnabled;
        public final String bydServices;
        public final String bydPackages;
        public final String appBydPerms;
        public final String bydFramework;
        public final List<String> commandsRun;

        Report(boolean adbOk, String error, Map<String, String> props, String shellId, String adbEnabled,
               String bydServices, String bydPackages, String appBydPerms, String bydFramework,
               List<String> commandsRun) {
            this.adbOk = adbOk;
            this.error = error == null ? "" : error;
            this.props = Collections.unmodifiableMap(new LinkedHashMap<>(props));
            this.shellId = shellId;
            this.adbEnabled = adbEnabled;
            this.bydServices = bydServices;
            this.bydPackages = bydPackages;
            this.appBydPerms = appBydPerms;
            this.bydFramework = bydFramework;
            this.commandsRun = Collections.unmodifiableList(new ArrayList<>(commandsRun));
        }

        public String prop(String key) {
            String v = props.get(key);
            return v == null ? "?" : v;
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("ADB TANI: shell=").append(adbOk ? "OK" : "YOK").append('\n');
            if (!adbOk) {
                sb.append("durum: ").append(error).append('\n');
                return sb.toString();
            }
            sb.append("firmware: display=").append(prop("ro.build.display.id"))
                    .append(" incremental=").append(prop("ro.build.version.incremental"))
                    .append(" release=").append(prop("ro.build.version.release"))
                    .append(" sdk=").append(prop("ro.build.version.sdk")).append('\n');
            sb.append("cihaz: ").append(prop("ro.product.brand")).append(' ')
                    .append(prop("ro.product.model")).append('\n');
            sb.append("fingerprint: ").append(prop("ro.build.fingerprint")).append('\n');
            sb.append("shell id: ").append(shellId).append('\n');
            sb.append("adb_enabled: ").append(adbEnabled).append('\n');
            sb.append("BYD servisleri (service list):\n").append(bydServices).append('\n');
            sb.append("BYD paketleri (pm list):\n").append(bydPackages).append('\n');
            sb.append("Uygulama BYDAUTO izinleri (dumpsys):\n").append(appBydPerms).append('\n');
            sb.append("BYD framework dosyalari:\n").append(bydFramework);
            return sb.toString();
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("t", "adbdiag");
                o.put("adbOk", adbOk);
                if (!error.isEmpty()) o.put("error", error);
                JSONObject p = new JSONObject();
                for (Map.Entry<String, String> e : props.entrySet()) p.put(e.getKey(), e.getValue());
                o.put("props", p);
                o.put("shellId", shellId);
                o.put("adbEnabled", adbEnabled);
                o.put("bydServices", bydServices);
                o.put("bydPackages", bydPackages);
                o.put("appBydPerms", appBydPerms);
                o.put("bydFramework", bydFramework);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    private AdbDiagnostics() {
    }

    public static Report collect(Shell shell) {
        List<String> ran = new ArrayList<>();
        if (shell == null) return failed("ADB kopuk: shell yok", ran);
        String ok;
        try {
            ran.add(CMD_ECHO);
            ok = shell.run(CMD_ECHO);
        } catch (Throwable t) {
            return failed("ADB kopuk: " + t.getClass().getSimpleName()
                    + (t.getMessage() != null ? " (" + t.getMessage() + ")" : ""), ran);
        }
        if (ok == null || !ok.contains("adb_ok")) {
            return failed("ADB kopuk: shell yanit vermedi", ran);
        }
        Map<String, String> props = new LinkedHashMap<>();
        for (String key : PROP_KEYS) {
            props.put(key, runRead(shell, "getprop " + key, ran));
        }
        String id = runRead(shell, "id", ran);
        String adbEnabled = runRead(shell, "settings get global adb_enabled", ran);
        String services = runRead(shell, "service list | grep -i byd", ran);
        String packages = runRead(shell, "pm list packages | grep -i byd", ran);
        String perms = runRead(shell, "dumpsys package io.burkay.kesif | grep -i BYDAUTO", ran);
        String fw = runRead(shell, "ls /system/framework | grep -i byd", ran);
        return new Report(true, "", props, id, adbEnabled, services, packages, perms, fw, ran);
    }

    private static Report failed(String error, List<String> ran) {
        return new Report(false, error, new LinkedHashMap<String, String>(), "(ADB kopuk)",
                "(ADB kopuk)", "(ADB kopuk)", "(ADB kopuk)", "(ADB kopuk)", "(ADB kopuk)", ran);
    }

    private static String runRead(Shell shell, String cmd, List<String> ran) {
        try {
            ran.add(cmd);
            String r = shell.run(cmd);
            if (r == null) return "(yanit yok)";
            String s = r.trim();
            if (s.length() > 4000) s = s.substring(0, 4000) + "...";
            return s.isEmpty() ? "(bos)" : s;
        } catch (Throwable t) {
            return "(hata: " + t.getClass().getSimpleName() + ")";
        }
    }
}
