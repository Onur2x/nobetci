package io.burkay.kesif;

import android.content.Context;
import android.content.ContextWrapper;

/**
 * @deprecated Plan4 Asama 1: Bu sinif artik izin TAKLIDI YAPMAZ.
 *
 * Eski surumde BYDAUTO_* izin kontrollerini "verilmis" gibi gosteriyordu.
 * Bu yaklasim gercek erisim saglamiyordu (framework/Binder tarafindaki
 * signature|privileged kontrolu zaten reddediyor) ve guvenlik acisindan
 * yanilticiydi. Sinif geriye uyumluluk icin yalnizca duz bir ContextWrapper
 * olarak birakildi; hicbir izin metodu override edilmez. Uretim kodu
 * (Vehicle, AndroidHal, BydHalDiscovery) bunu KULLANMAZ; gercek uygulama
 * Context'i ile calisir ve izin reddini PERMISSION_DENIED olarak raporlar.
 */
@Deprecated
public final class BydPermissionContext extends ContextWrapper {

    public BydPermissionContext(Context base) {
        super(base);
    }
}
