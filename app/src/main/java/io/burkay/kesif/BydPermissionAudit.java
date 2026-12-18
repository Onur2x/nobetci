package io.burkay.kesif;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Manifest'te istenen BYDAUTO izinlerinin gercekte verilip verilmedigini ve
 * framework'teki koruma seviyesini (signature|privileged vb.) denetler.
 * Izin taklidi yapmaz; yalnizca gercek durumu raporlar.
 */
public final class BydPermissionAudit {

    public static final class Perm {
        public final String name;
        public final boolean granted;
        public final String protection;

        Perm(String name, boolean granted, String protection) {
            this.name = name;
            this.granted = granted;
            this.protection = protection == null ? "bilinmiyor" : protection;
        }

        public String line() {
            return "izin " + name + ": granted=" + granted + " protection=" + protection;
        }
    }

    private BydPermissionAudit() {
    }

    /** PackageManager protectionLevel bitmaskesini okunur hale getirir (saf, test edilebilir). */
    public static String decodeProtection(int level) {
        int base = level & 0x0f;
        String b;
        switch (base) {
            case 0:
                b = "normal";
                break;
            case 1:
                b = "dangerous";
                break;
            case 2:
                b = "signature";
                break;
            case 3:
                b = "signatureOrSystem";
                break;
            default:
                b = "base" + base;
                break;
        }
        List<String> flags = new ArrayList<>();
        if ((level & 0x10) != 0) flags.add("privileged");
        if ((level & 0x20) != 0) flags.add("development");
        if ((level & 0x40) != 0) flags.add("appop");
        if ((level & 0x80) != 0) flags.add("pre23");
        if ((level & 0x100) != 0) flags.add("installer");
        if ((level & 0x200) != 0) flags.add("verifier");
        if ((level & 0x400) != 0) flags.add("preinstalled");
        if ((level & 0x800) != 0) flags.add("setup");
        if ((level & 0x1000) != 0) flags.add("instant");
        if ((level & 0x2000) != 0) flags.add("runtime");
        if ((level & 0x4000) != 0) flags.add("oem");
        if ((level & 0x8000) != 0) flags.add("vendorPrivileged");
        if ((level & 0x10000) != 0) flags.add("textClassifier");
        if (flags.isEmpty()) return b;
        StringBuilder sb = new StringBuilder(b);
        for (String f : flags) sb.append('|').append(f);
        return sb.toString();
    }

    public static boolean isBydPermission(String name) {
        if (name == null) return false;
        return name.toUpperCase(Locale.US).contains("BYDAUTO")
                || "android.car.permission.CAR_VENDOR_EXTENSION".equals(name);
    }

    public static List<Perm> audit(Context c) {
        List<Perm> out = new ArrayList<>();
        if (c == null) return out;
        try {
            PackageManager pm = c.getPackageManager();
            if (pm == null) return out;
            PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_PERMISSIONS);
            String[] req = pi == null ? null : pi.requestedPermissions;
            if (req == null) return out;
            for (String name : req) {
                if (!isBydPermission(name)) continue;
                boolean granted = false;
                try {
                    granted = c.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED;
                } catch (Throwable ignored) {
                }
                String prot;
                try {
                    prot = decodeProtection(pm.getPermissionInfo(name, 0).protectionLevel);
                } catch (PackageManager.NameNotFoundException e) {
                    prot = "tanimsiz (framework'te yok)";
                } catch (Throwable t) {
                    prot = "bilinmiyor";
                }
                out.add(new Perm(name, granted, prot));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static List<String> auditLines(Context c) {
        List<String> out = new ArrayList<>();
        for (Perm p : audit(c)) out.add(p.line());
        return out;
    }
}
