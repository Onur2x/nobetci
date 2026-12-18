package io.burkay.kesif.fakehal;

import android.content.Context;

/** Test sahtesi: servis once null, sonra hazir olur. */
public class NullThenReadyDevice {
    public static volatile NullThenReadyDevice INSTANCE = null;

    public static NullThenReadyDevice getInstance(Context c) {
        return INSTANCE;
    }

    public int getVal() {
        return 7;
    }
}
