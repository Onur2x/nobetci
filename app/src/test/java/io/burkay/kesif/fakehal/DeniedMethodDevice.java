package io.burkay.kesif.fakehal;

import android.content.Context;

/** Test sahtesi: servis acilir ama bir okuma izin reddi verir, digeri calisir. */
public class DeniedMethodDevice {
    static final DeniedMethodDevice INSTANCE = new DeniedMethodDevice();

    public static DeniedMethodDevice getInstance(Context c) {
        return INSTANCE;
    }

    public int getOk() {
        return 12;
    }

    public int getSecret() {
        throw new SecurityException("okuma izni yok");
    }
}
