package io.burkay.kesif;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BydPermissionAuditTest {

    @Test
    public void decodesProtectionLevels() {
        assertEquals("normal", BydPermissionAudit.decodeProtection(0));
        assertEquals("dangerous", BydPermissionAudit.decodeProtection(1));
        assertEquals("signature", BydPermissionAudit.decodeProtection(2));
        assertEquals("signature|privileged", BydPermissionAudit.decodeProtection(2 | 0x10));
        assertEquals("signatureOrSystem|privileged|vendorPrivileged",
                BydPermissionAudit.decodeProtection(3 | 0x10 | 0x8000));
        assertEquals("normal|preinstalled|setup", BydPermissionAudit.decodeProtection(0x400 | 0x800));
    }

    @Test
    public void identifiesBydPermissionsOnly() {
        assertTrue(BydPermissionAudit.isBydPermission("android.permission.BYDAUTO_BODYWORK_GET"));
        assertTrue(BydPermissionAudit.isBydPermission("android.car.permission.CAR_VENDOR_EXTENSION"));
        assertFalse(BydPermissionAudit.isBydPermission("android.permission.CAMERA"));
        assertFalse(BydPermissionAudit.isBydPermission(null));
    }

    @Test
    public void nullContextReturnsEmptyAudit() {
        assertTrue(BydPermissionAudit.audit(null).isEmpty());
        assertTrue(BydPermissionAudit.auditLines(null).isEmpty());
    }
}
