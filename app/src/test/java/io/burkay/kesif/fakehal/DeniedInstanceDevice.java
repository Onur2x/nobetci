package io.burkay.kesif.fakehal;

import android.content.Context;

/** Test sahtesi: getInstance izin reddi (SecurityException) firlatir. */
public class DeniedInstanceDevice {
    public static DeniedInstanceDevice getInstance(Context c) {
        throw new SecurityException("BYDAUTO izni yok");
    }

    public int getValue() {
        return 1;
    }
}
