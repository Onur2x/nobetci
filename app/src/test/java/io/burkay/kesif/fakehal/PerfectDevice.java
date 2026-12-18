package io.burkay.kesif.fakehal;

import android.content.Context;

/** Test sahtesi: gecerli getInstance(Context) ve salt-okunur + yazma metotlari. */
public class PerfectDevice {
    static final PerfectDevice INSTANCE = new PerfectDevice();

    public static PerfectDevice getInstance(Context c) {
        return INSTANCE;
    }

    public int getLevel() {
        return 55;
    }

    public boolean isCharging() {
        return true;
    }

    public String getMode() {
        return "eco";
    }

    public double getBad() {
        return Double.NaN;
    }

    public Object getNothing() {
        return null;
    }

    public void setLevel(int v) {
    }

    public int getWithArg(int x) {
        return x;
    }

    public static int getStaticValue() {
        return 1;
    }
}
