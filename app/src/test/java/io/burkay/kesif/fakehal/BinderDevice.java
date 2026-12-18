package io.burkay.kesif.fakehal;

import android.content.Context;

/** Test sahtesi: binder benzeri hata (sinif adinda Binder gecer). */
public class BinderDevice {
    public static class FakeBinderException extends RuntimeException {
        public FakeBinderException(String m) {
            super(m);
        }
    }

    public static BinderDevice getInstance(Context c) {
        throw new FakeBinderException("binder baglantisi koptu");
    }

    public int getValue() {
        return 1;
    }
}
