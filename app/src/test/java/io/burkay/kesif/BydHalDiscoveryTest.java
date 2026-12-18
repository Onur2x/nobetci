package io.burkay.kesif;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.burkay.kesif.fakehal.BinderDevice;
import io.burkay.kesif.fakehal.DeniedInstanceDevice;
import io.burkay.kesif.fakehal.DeniedMethodDevice;
import io.burkay.kesif.fakehal.NoInstanceDevice;
import io.burkay.kesif.fakehal.NullThenReadyDevice;
import io.burkay.kesif.fakehal.PerfectDevice;
import io.burkay.kesif.fakehal.ThrowingDevice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BydHalDiscoveryTest {

    private static final String PREFIX = "io.burkay.kesif.fakehal.";
    private static final long NOW = 1_700_000_000_000L;

    @After
    public void reset() {
        NullThenReadyDevice.INSTANCE = null;
    }

    private static BydHalDiscovery.ClassSource source(final Class<?>... classes) {
        final Map<String, Class<?>> map = new HashMap<>();
        for (Class<?> k : classes) map.put(k.getName(), k);
        return new BydHalDiscovery.ClassSource() {
            @Override
            public List<String> candidates() {
                List<String> out = new ArrayList<>();
                for (Class<?> k : classes) out.add(k.getName());
                return out;
            }

            @Override
            public Class<?> load(String name) {
                return map.get(name);
            }
        };
    }

    private static BydHalDiscovery.Bridge bridge() {
        return new BydHalDiscovery.Bridge() {
            @Override
            public Object getInstance(Class<?> cls, Method method, boolean useContext) throws Throwable {
                try {
                    Object[] args = useContext ? new Object[]{null} : new Object[0];
                    return method.invoke(null, args);
                } catch (InvocationTargetException e) {
                    throw e.getTargetException() != null ? e.getTargetException() : e;
                }
            }

            @Override
            public Object call(Object target, Method method) throws Throwable {
                try {
                    return method.invoke(target);
                } catch (InvocationTargetException e) {
                    throw e.getTargetException() != null ? e.getTargetException() : e;
                }
            }

            @Override
            public long nowMs() {
                return NOW;
            }
        };
    }

    private static BydHalDiscovery.Report discover(Class<?>... classes) {
        return new BydHalDiscovery(source(classes), bridge(),
                Collections.singletonList(PREFIX), Collections.<String>emptyList(), 48).discover();
    }

    private static BydHalDiscovery.ClassReport find(BydHalDiscovery.Report r, Class<?> k) {
        for (BydHalDiscovery.ClassReport c : r.classes) {
            if (k.getName().equals(c.name)) return c;
        }
        return null;
    }

    private static BydHalDiscovery.MethodInfo method(BydHalDiscovery.ClassReport c, String name) {
        for (BydHalDiscovery.MethodInfo m : c.methods) {
            if (name.equals(m.name)) return m;
        }
        return null;
    }

    @Test
    public void classNotFoundIsReportedSeparately() {
        final BydHalDiscovery.ClassSource src = new BydHalDiscovery.ClassSource() {
            @Override
            public List<String> candidates() {
                return Collections.singletonList(PREFIX + "YokDevice");
            }

            @Override
            public Class<?> load(String name) {
                return null;
            }
        };
        BydHalDiscovery.Report r = new BydHalDiscovery(src, bridge(),
                Collections.singletonList(PREFIX), Collections.<String>emptyList(), 48).discover();
        assertEquals(1, r.total);
        assertEquals(0, r.foundCount);
        BydHalDiscovery.ClassReport c = r.classes.get(0);
        assertFalse(c.found);
        assertEquals(BydHalDiscovery.ST_CLASS_NOT_FOUND, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_UNSUPPORTED, c.evidence);
    }

    @Test
    public void missingGetInstanceIsNoGetInstance() {
        BydHalDiscovery.ClassReport c = find(discover(NoInstanceDevice.class), NoInstanceDevice.class);
        assertNotNull(c);
        assertTrue(c.found);
        assertEquals(BydHalDiscovery.ST_NO_GET_INSTANCE, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_DISCOVERED, c.evidence);
        assertEquals("", c.instanceSignature);
    }

    @Test
    public void permissionDeniedOnGetInstance() {
        BydHalDiscovery.ClassReport c = find(discover(DeniedInstanceDevice.class), DeniedInstanceDevice.class);
        assertEquals(BydHalDiscovery.ST_PERMISSION_DENIED, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_PERMISSION_DENIED, c.evidence);
        assertEquals(0, c.readOk);
        assertTrue(c.serviceError.contains("BYDAUTO"));
    }

    @Test
    public void permissionDeniedOnOneReadKeepsOtherRead() {
        BydHalDiscovery.ClassReport c = find(discover(DeniedMethodDevice.class), DeniedMethodDevice.class);
        assertEquals(BydHalDiscovery.ST_SERVICE_OK, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_READ_VERIFIED, c.evidence);
        assertEquals(1, c.readOk);
        assertEquals(1, c.readDenied);
        BydHalDiscovery.MethodInfo secret = method(c, "getSecret");
        assertNotNull(secret);
        assertEquals(BydHalDiscovery.CALL_PERMISSION_DENIED, secret.callStatus);
        BydHalDiscovery.MethodInfo ok = method(c, "getOk");
        assertEquals(BydHalDiscovery.CALL_OK, ok.callStatus);
        assertTrue(ok.result.startsWith("12"));
    }

    @Test
    public void serviceConnectionLostIsBinderError() {
        BydHalDiscovery.ClassReport c = find(discover(BinderDevice.class), BinderDevice.class);
        assertEquals(BydHalDiscovery.ST_BINDER_ERROR, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_NOT_TESTED, c.evidence);
    }

    @Test
    public void otherGetInstanceFailureIsCallFailed() {
        BydHalDiscovery.ClassReport c = find(discover(ThrowingDevice.class), ThrowingDevice.class);
        assertEquals(BydHalDiscovery.ST_CALL_FAILED, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_NOT_TESTED, c.evidence);
        // parametresiz getInstance() imzasi da kesfedilir
        assertTrue(c.instanceSignature.contains("getInstance()"));
    }

    @Test
    public void nullServiceThenReady() {
        BydHalDiscovery.ClassReport before = find(discover(NullThenReadyDevice.class), NullThenReadyDevice.class);
        assertEquals(BydHalDiscovery.ST_SERVICE_NULL, before.serviceStatus);
        assertEquals(BydHalDiscovery.EV_NOT_TESTED, before.evidence);
        assertFalse(method(before, "getVal").invoked);

        NullThenReadyDevice.INSTANCE = new NullThenReadyDevice();
        BydHalDiscovery.ClassReport after = find(discover(NullThenReadyDevice.class), NullThenReadyDevice.class);
        assertEquals(BydHalDiscovery.ST_SERVICE_OK, after.serviceStatus);
        assertEquals(BydHalDiscovery.EV_READ_VERIFIED, after.evidence);
        assertTrue(method(after, "getVal").invoked);
        assertEquals(BydHalDiscovery.CALL_OK, method(after, "getVal").callStatus);
    }

    @Test
    public void onlyReadOnlyZeroArgMethodsAreInvokedAndBadValuesReported() {
        BydHalDiscovery.ClassReport c = find(discover(PerfectDevice.class), PerfectDevice.class);
        assertEquals(BydHalDiscovery.ST_SERVICE_OK, c.serviceStatus);
        assertEquals(BydHalDiscovery.EV_READ_VERIFIED, c.evidence);
        assertTrue(c.instanceSignature.contains("getInstance(android.content.Context)"));
        assertEquals(4, c.readOk);
        assertEquals(2, c.readInvalid);
        assertEquals(HalSignal.STATUS_BAD_VALUE, method(c, "getBad").callStatus);
        // Object donusu aday sayilmaz (yalnizca ilkel/String/Number/Boolean/CharSequence)
        assertFalse(method(c, "getNothing").invoked);
        assertFalse(method(c, "getNothing").readOnlyCandidate);
        assertEquals(HalSignal.STATUS_BAD_TYPE, method(c, "getMode").callStatus);
        assertEquals(BydHalDiscovery.CALL_OK, method(c, "getLevel").callStatus);
        assertEquals("55", method(c, "getLevel").result);
        assertEquals(BydHalDiscovery.CALL_OK, method(c, "isCharging").callStatus);
        assertFalse(method(c, "setLevel").invoked);
        assertFalse(method(c, "setLevel").readOnlyCandidate);
        assertFalse(method(c, "getWithArg").invoked);
        assertFalse(method(c, "getWithArg").readOnlyCandidate);
        assertFalse(method(c, "getStaticValue").invoked);
        BydHalDiscovery.MethodInfo sk = method(c, "setLevel");
        assertEquals(BydHalDiscovery.CALL_SKIPPED, sk.callStatus);
    }

    @Test
    public void reportSummaryJsonAndFile() throws Exception {
        BydHalDiscovery.Report r = discover(PerfectDevice.class, NoInstanceDevice.class, DeniedInstanceDevice.class);
        assertEquals(3, r.total);
        assertEquals(3, r.foundCount);
        assertEquals(1, r.serviceOkCount);
        assertEquals(1, r.readVerifiedCount);
        assertEquals(1, r.permissionDeniedCount);
        assertTrue(r.summary.startsWith("HAL taramasi: 3 sinif, bulunan=3, servis_ok=1, okunan=1, izin_reddi=1"));
        JSONObject j = r.toJson();
        assertEquals("hal", j.getString("t"));
        assertEquals(NOW, j.getLong("ts"));
        JSONArray cs = j.getJSONArray("classes");
        assertEquals(3, cs.length());
        assertEquals(1, j.getJSONObject("counts").getInt("readVerified"));
        File f = File.createTempFile("hal_test_", ".json");
        f.deleteOnExit();
        assertNull(r.writeTo(f));
        String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assertTrue(text.contains("PerfectDevice"));
        assertTrue(text.contains("DeniedInstanceDevice"));
    }

    @Test
    public void concurrentDiscoveryIsSafe() throws Exception {
        final BydHalDiscovery.ClassSource src = source(NullThenReadyDevice.class, PerfectDevice.class);
        NullThenReadyDevice.INSTANCE = new NullThenReadyDevice();
        ExecutorService ex = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                fs.add(ex.submit(new Callable<Integer>() {
                    @Override
                    public Integer call() {
                        BydHalDiscovery.Report r = new BydHalDiscovery(src, bridge(),
                                Collections.singletonList(PREFIX), Collections.<String>emptyList(), 48).discover();
                        return r.readVerifiedCount;
                    }
                }));
            }
            for (Future<Integer> f : fs) {
                assertEquals(Integer.valueOf(2), f.get());
            }
        } finally {
            ex.shutdownNow();
        }
    }

    @Test
    public void categoriesAndSorting() {
        final BydHalDiscovery.ClassSource src = new BydHalDiscovery.ClassSource() {
            @Override
            public List<String> candidates() {
                return Arrays.asList("android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice",
                        "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice$Inner",
                        "baska.paket.XDevice");
            }

            @Override
            public Class<?> load(String name) {
                return null;
            }
        };
        BydHalDiscovery.Report r = new BydHalDiscovery(src, bridge()).discover();
        // 3 varsayilan tohum (bodywork adayi tohumla ayni); '$' ve yabanci paket elenir
        assertEquals(3, r.total);
        assertEquals("android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice", r.classes.get(0).name);
        assertEquals("bodywork", r.classes.get(0).category);
    }
}
