package io.burkay.kesif.fakehal;

/** Test sahtesi: getInstance baska hata firlatir (parametresiz imza). */
public class ThrowingDevice {
    public static ThrowingDevice getInstance() {
        throw new IllegalStateException("beklenmeyen hata");
    }

    public int getValue() {
        return 1;
    }
}
