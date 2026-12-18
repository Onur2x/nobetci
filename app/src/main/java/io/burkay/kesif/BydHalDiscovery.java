package io.burkay.kesif;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.UndeclaredThrowableException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * BYD yerel HAL kesif motoru (Plan4 Asama 2).
 *
 * - Aday siniflari gercek kaynaktan (framework jar/dex taramasi) alir; sinif adi
 *   tahmin etmek zorunda kalmaz (yalnizca arastirmada belgelenmis 3 tohum ad).
 * - getInstance imzasini tahmin etmez: public static getInstance(Context) veya
 *   getInstance() metodunu bulur ve gercek imzayi rapora yazar.
 * - Ilk asamada YALNIZCA metadata ve salt-okunur (public, parametresiz,
 *   get/is/has ile baslayan, ilkel/Number/String/Boolean donen) metotlar cagrilir.
 * - Setter, komut veya yazma metodu cagrilmaz.
 * - Izin reddi (SecurityException), servis yok (null), Binder hatasi ve diger
 *   cagri hatalari ayri ayri raporlanir; izin taklidi yapilmaz.
 * - Bu sinif Android'e bagimli degildir; ClassSource ve Bridge enjekte edilir.
 */
public final class BydHalDiscovery {

    public static final String PREFIX = "android.hardware.bydauto.";

    public static final String EV_DISCOVERED = "DISCOVERED";
    public static final String EV_READ_VERIFIED = "READ_VERIFIED";
    public static final String EV_UNSUPPORTED = "UNSUPPORTED";
    public static final String EV_PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String EV_NOT_TESTED = "NOT_TESTED";

    public static final String ST_CLASS_NOT_FOUND = "CLASS_NOT_FOUND";
    public static final String ST_NO_GET_INSTANCE = "NO_GET_INSTANCE";
    public static final String ST_SERVICE_OK = "SERVICE_OK";
    public static final String ST_SERVICE_NULL = "SERVICE_NULL";
    public static final String ST_PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String ST_BINDER_ERROR = "BINDER_ERROR";
    public static final String ST_CALL_FAILED = "CALL_FAILED";

    public static final String CALL_OK = "OK";
    public static final String CALL_SKIPPED = "SKIPPED";
    public static final String CALL_PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String CALL_BINDER_ERROR = "BINDER_ERROR";
    public static final String CALL_FAILED = "CALL_FAILED";
    public static final String CALL_NOT_INSPECTED = "NOT_INSPECTED";

    public static final int DEFAULT_MAX_READ_CALLS = 48;

    /** Aday sinif adlarini ve Class nesnelerini saglar (Android'de jar/dex taramasi, testte sahte). */
    public interface ClassSource {
        List<String> candidates();

        Class<?> load(String name);
    }

    /** Gercek cagrilari yapar; Android'de gercek Context ve Binder kullanilir. */
    public interface Bridge {
        Object getInstance(Class<?> cls, Method getInstanceMethod, boolean useContext) throws Throwable;

        Object call(Object target, Method method) throws Throwable;

        long nowMs();
    }

    public static final class MethodInfo {
        public final String name;
        public final String params;
        public final String returnType;
        public final String modifiers;
        public final String annotations;
        public final boolean readOnlyCandidate;
        public boolean invoked;
        public String callStatus = CALL_SKIPPED;
        public String result = "";

        MethodInfo(Method m, boolean readOnlyCandidate, String annotations) {
            this.name = m.getName();
            this.params = typeNames(m.getParameterTypes());
            this.returnType = m.getReturnType().getName();
            this.modifiers = Modifier.toString(m.getModifiers());
            this.annotations = annotations == null ? "" : annotations;
            this.readOnlyCandidate = readOnlyCandidate;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("params", params);
                o.put("returnType", returnType);
                o.put("modifiers", modifiers);
                o.put("annotations", annotations);
                o.put("readOnlyCandidate", readOnlyCandidate);
                o.put("invoked", invoked);
                o.put("callStatus", callStatus);
                o.put("result", result);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    public static final class ClassReport {
        public final String name;
        public final String category;
        public final boolean found;
        public final String evidence;
        public final String serviceStatus;
        public final String serviceError;
        public final String instanceSignature;
        public final List<MethodInfo> methods;
        public final List<String> permissions;
        public final int readOk;
        public final int readInvalid;
        public final int readFail;
        public final int readDenied;

        ClassReport(String name, String category, boolean found, String evidence, String serviceStatus,
                    String serviceError, String instanceSignature, List<MethodInfo> methods,
                    List<String> permissions, int readOk, int readInvalid, int readFail, int readDenied) {
            this.name = name;
            this.category = category == null ? "" : category;
            this.found = found;
            this.evidence = evidence;
            this.serviceStatus = serviceStatus;
            this.serviceError = serviceError == null ? "" : serviceError;
            this.instanceSignature = instanceSignature == null ? "" : instanceSignature;
            this.methods = Collections.unmodifiableList(methods);
            this.permissions = Collections.unmodifiableList(permissions);
            this.readOk = readOk;
            this.readInvalid = readInvalid;
            this.readFail = readFail;
            this.readDenied = readDenied;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("category", category);
                o.put("found", found);
                o.put("evidence", evidence);
                o.put("serviceStatus", serviceStatus);
                if (!serviceError.isEmpty()) o.put("serviceError", serviceError);
                if (!instanceSignature.isEmpty()) o.put("getInstance", instanceSignature);
                o.put("readOk", readOk);
                o.put("readInvalid", readInvalid);
                o.put("readFail", readFail);
                o.put("readDenied", readDenied);
                JSONArray perms = new JSONArray();
                for (String p : permissions) perms.put(p);
                o.put("permissions", perms);
                JSONArray ms = new JSONArray();
                for (MethodInfo m : methods) ms.put(m.toJson());
                o.put("methods", ms);
            } catch (Throwable ignored) {
            }
            return o;
        }

        public String shortName() {
            int i = name.lastIndexOf('.');
            int j = i > 0 ? name.lastIndexOf('.', i - 1) : -1;
            return j >= 0 ? name.substring(j + 1) : name;
        }

        public String line() {
            StringBuilder sb = new StringBuilder();
            sb.append(shortName()).append(' ').append(evidence).append('/').append(serviceStatus)
                    .append(" ok=").append(readOk);
            if (readInvalid > 0) sb.append(" gecersiz=").append(readInvalid);
            if (readFail > 0) sb.append(" hata=").append(readFail);
            if (readDenied > 0) sb.append(" red=").append(readDenied);
            return sb.toString();
        }
    }

    public static final class Report {
        public final long tsMs;
        public final List<ClassReport> classes;
        public final int total;
        public final int foundCount;
        public final int serviceOkCount;
        public final int readVerifiedCount;
        public final int permissionDeniedCount;
        public final int readInvalidCount;
        public final String summary;
        /** Android tarafinda doldurulur: manifest izin denetimi satirlari. */
        public final List<String> permissionAudit = new ArrayList<>();

        Report(long tsMs, List<ClassReport> classes) {
            this.tsMs = tsMs;
            this.classes = Collections.unmodifiableList(new ArrayList<>(classes));
            int found = 0, svc = 0, verified = 0, denied = 0, invalid = 0;
            StringBuilder sb = new StringBuilder();
            List<String> lines = new ArrayList<>();
            for (ClassReport c : classes) {
                if (c.found) found++;
                if (ST_SERVICE_OK.equals(c.serviceStatus)) svc++;
                if (EV_READ_VERIFIED.equals(c.evidence)) verified++;
                if (EV_PERMISSION_DENIED.equals(c.evidence)) denied++;
                invalid += c.readInvalid;
                if (lines.size() < 40) lines.add(c.line());
            }
            this.total = classes.size();
            this.foundCount = found;
            this.serviceOkCount = svc;
            this.readVerifiedCount = verified;
            this.permissionDeniedCount = denied;
            this.readInvalidCount = invalid;
            sb.append("HAL taramasi: ").append(total).append(" sinif, bulunan=").append(found)
                    .append(", servis_ok=").append(svc).append(", okunan=").append(verified)
                    .append(", izin_reddi=").append(denied);
            if (invalid > 0) sb.append(", gecersiz_deger=").append(invalid);
            for (String l : lines) sb.append('\n').append(l);
            if (classes.size() > lines.size()) sb.append("\n... (+").append(classes.size() - lines.size()).append(" sinif)");
            String s = sb.toString();
            if (s.length() > 6000) s = s.substring(0, 6000) + "\n... (kisaltildi)";
            this.summary = s;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("t", "hal");
                o.put("ts", tsMs);
                o.put("summary", summary);
                JSONObject counts = new JSONObject();
                counts.put("total", total);
                counts.put("found", foundCount);
                counts.put("serviceOk", serviceOkCount);
                counts.put("readVerified", readVerifiedCount);
                counts.put("permissionDenied", permissionDeniedCount);
                counts.put("readInvalid", readInvalidCount);
                o.put("counts", counts);
                JSONArray audit = new JSONArray();
                for (String a : permissionAudit) audit.put(a);
                o.put("permissionAudit", audit);
                JSONArray cs = new JSONArray();
                for (ClassReport c : classes) cs.put(c.toJson());
                o.put("classes", cs);
            } catch (Throwable ignored) {
            }
            return o;
        }

        public String writeTo(File f) {
            if (f == null) return "hedef dosya yok";
            FileOutputStream out = null;
            try {
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                out = new FileOutputStream(f);
                out.write(toJson().toString(2).getBytes(StandardCharsets.UTF_8));
                out.flush();
                return null;
            } catch (Throwable t) {
                return "rapor yazilamadi: " + t.getClass().getSimpleName();
            } finally {
                if (out != null) {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private final ClassSource source;
    private final Bridge bridge;
    private final List<String> prefixes;
    private final List<String> seeds;
    private final int maxReadCalls;

    public BydHalDiscovery(ClassSource source, Bridge bridge) {
        this(source, bridge, Collections.singletonList(PREFIX), defaultSeeds(), DEFAULT_MAX_READ_CALLS);
    }

    public BydHalDiscovery(ClassSource source, Bridge bridge, List<String> prefixes,
                           List<String> seeds, int maxReadCalls) {
        this.source = source;
        this.bridge = bridge;
        this.prefixes = prefixes == null ? Collections.<String>emptyList() : prefixes;
        this.seeds = seeds == null ? Collections.<String>emptyList() : seeds;
        this.maxReadCalls = maxReadCalls <= 0 ? DEFAULT_MAX_READ_CALLS : maxReadCalls;
    }

    /** Arastirmada belgelenmis sinif adlari; yalnizca ek aday, imza/metot tahmini degil. */
    public static List<String> defaultSeeds() {
        return Arrays.asList(
                PREFIX + "bodywork.BYDAutoBodyworkDevice",
                PREFIX + "setting.BYDAutoSettingDevice",
                PREFIX + "speed.BYDAutoSpeedDevice");
    }

    public Report discover() {
        long ts = safeNow();
        TreeSet<String> set = new TreeSet<>();
        if (source != null) {
            try {
                List<String> c = source.candidates();
                if (c != null) {
                    for (String n : c) addIfAllowed(set, n);
                }
            } catch (Throwable ignored) {
            }
        }
        for (String n : seeds) addIfAllowed(set, n);
        List<ClassReport> out = new ArrayList<>();
        for (String n : set) {
            try {
                out.add(inspect(n, ts));
            } catch (Throwable t) {
                out.add(new ClassReport(n, category(n), true, EV_NOT_TESTED, ST_CALL_FAILED,
                        safeMsg(t), "", new ArrayList<MethodInfo>(), new ArrayList<String>(), 0, 0, 0, 0));
            }
        }
        return new Report(ts, out);
    }

    private void addIfAllowed(TreeSet<String> set, String n) {
        if (n == null) return;
        String name = n.trim();
        if (name.isEmpty() || name.indexOf('$') >= 0) return;
        for (String p : prefixes) {
            if (p != null && !p.isEmpty() && name.startsWith(p) && name.length() > p.length()) {
                set.add(name);
                return;
            }
        }
    }

    private String category(String name) {
        for (String p : prefixes) {
            if (p != null && name.startsWith(p) && name.length() > p.length()) {
                String rest = name.substring(p.length());
                int dot = rest.indexOf('.');
                return dot > 0 ? rest.substring(0, dot) : rest;
            }
        }
        return "";
    }

    private long safeNow() {
        try {
            long t = bridge == null ? 0 : bridge.nowMs();
            return t > 0 ? t : System.currentTimeMillis();
        } catch (Throwable t) {
            return System.currentTimeMillis();
        }
    }

    private ClassReport inspect(String name, long reportTs) {
        String cat = category(name);
        Class<?> k = null;
        if (source != null) {
            try {
                k = source.load(name);
            } catch (Throwable ignored) {
            }
        }
        if (k == null) {
            return new ClassReport(name, cat, false, EV_UNSUPPORTED, ST_CLASS_NOT_FOUND, "",
                    "", new ArrayList<MethodInfo>(), new ArrayList<String>(), 0, 0, 0, 0);
        }

        Method[] all;
        try {
            all = k.getDeclaredMethods();
        } catch (Throwable t) {
            return new ClassReport(name, cat, true, EV_NOT_TESTED, ST_CALL_FAILED, safeMsg(t),
                    "", new ArrayList<MethodInfo>(), new ArrayList<String>(), 0, 0, 0, 0);
        }
        if (all == null) all = new Method[0];
        List<Method> pub = new ArrayList<>();
        for (Method m : all) {
            if (m == null) continue;
            if (!Modifier.isPublic(m.getModifiers())) continue;
            if (m.isSynthetic() || m.isBridge()) continue;
            pub.add(m);
        }
        Collections.sort(pub, new Comparator<Method>() {
            @Override
            public int compare(Method a, Method b) {
                int c = a.getName().compareTo(b.getName());
                if (c != 0) return c;
                return typeNames(a.getParameterTypes()).compareTo(typeNames(b.getParameterTypes()));
            }
        });

        List<String> perms = new ArrayList<>();
        addHints(perms, annotationHints(k));
        List<MethodInfo> infos = new ArrayList<>();
        List<Method> infoMethods = new ArrayList<>();
        LinkedHashSet<String> seenPerm = new LinkedHashSet<>();
        for (Method m : pub) {
            List<String> annList = annotationHints(m);
            StringBuilder annSb = new StringBuilder();
            for (String h : annList) {
                if (seenPerm.add(h)) perms.add(h);
                if (annSb.length() > 0) annSb.append(", ");
                annSb.append(h);
            }
            String ann = annSb.toString();
            boolean ro = readOnlyCandidate(m);
            infos.add(new MethodInfo(m, ro, ann));
            infoMethods.add(m);
        }

        Method gi = findGetInstance(k);
        String instanceSig = gi == null ? "" : formatMethod(gi);
        String serviceStatus = null;
        String serviceError = "";
        boolean denied = false;
        int readOk = 0, readInvalid = 0, readFail = 0, readDenied = 0;

        if (gi == null) {
            serviceStatus = ST_NO_GET_INSTANCE;
        } else {
            Object target = null;
            try {
                target = bridge.getInstance(k, gi, getInstanceUsesContext(gi));
            } catch (Throwable t) {
                Throwable c = unwrap(t);
                if (c instanceof SecurityException) {
                    serviceStatus = ST_PERMISSION_DENIED;
                    denied = true;
                } else if (isBinderError(c)) {
                    serviceStatus = ST_BINDER_ERROR;
                } else {
                    serviceStatus = ST_CALL_FAILED;
                }
                serviceError = safeMsg(c);
            }
            if (target == null && serviceStatus == null) {
                serviceStatus = ST_SERVICE_NULL;
                serviceError = "getInstance null dondu";
            }
            if (target != null) {
                serviceStatus = ST_SERVICE_OK;
                int attempted = 0;
                for (int i = 0; i < infos.size(); i++) {
                    MethodInfo mi = infos.get(i);
                    if (!mi.readOnlyCandidate) continue;
                    if (attempted >= maxReadCalls) {
                        mi.callStatus = CALL_NOT_INSPECTED;
                        mi.result = "limit " + maxReadCalls;
                        continue;
                    }
                    attempted++;
                    mi.invoked = true;
                    try {
                        Object raw = bridge.call(target, infoMethods.get(i));
                        long now = safeNow();
                        HalSignal sig = HalSignal.ofRaw(mi.name, raw, HalSignal.SOURCE_LOCAL, now);
                        readOk++;
                        if (!sig.valid) readInvalid++;
                        mi.callStatus = futureStatus(sig);
                        mi.result = describe(raw, sig);
                    } catch (Throwable t) {
                        Throwable c = unwrap(t);
                        if (c instanceof SecurityException) {
                            mi.callStatus = CALL_PERMISSION_DENIED;
                            readDenied++;
                            denied = true;
                        } else if (isBinderError(c)) {
                            mi.callStatus = CALL_BINDER_ERROR;
                            readFail++;
                        } else {
                            mi.callStatus = CALL_FAILED;
                            readFail++;
                        }
                        mi.result = safeMsg(c);
                    }
                }
            }
        }

        String evidence;
        if (readOk > 0) {
            evidence = EV_READ_VERIFIED;
        } else if (denied) {
            evidence = EV_PERMISSION_DENIED;
        } else if (gi == null || ST_SERVICE_OK.equals(serviceStatus)) {
            evidence = EV_DISCOVERED;
        } else {
            evidence = EV_NOT_TESTED;
        }
        return new ClassReport(name, cat, true, evidence, serviceStatus, serviceError, instanceSig,
                infos, perms, readOk, readInvalid, readFail, readDenied);
    }

    /** Deger gecerliyse OK; okuma basarili ama deger gecersizse nedeni (BAD_VALUE vb.). */
    private static String futureStatus(HalSignal sig) {
        return sig != null && sig.valid ? CALL_OK : (sig == null ? CALL_FAILED : sig.status);
    }

    private static String describe(Object raw, HalSignal sig) {
        String s = raw == null ? "null" : clean(String.valueOf(raw), 120);
        if (sig == null) return s;
        if (!sig.valid) return s + " [" + sig.status + "]";
        if ("bool".equals(sig.unit)) return s;
        if (sig.unit.isEmpty()) return s;
        return s + " " + sig.unit;
    }

    /**
     * Sinifin gercek getInstance imzasini bulur: public static, adi getInstance,
     * donusu sinifin kendisi/ust tipi, parametre yok veya tek android.content.Context.
     * Iki varyant varsa Context alan tercih edilir. Bulunamazsa null.
     */
    public static Method findGetInstance(Class<?> k) {
        if (k == null) return null;
        Method best = null;
        Method[] methods;
        try {
            methods = k.getMethods();
        } catch (Throwable t) {
            return null;
        }
        for (Method m : methods) {
            if (!"getInstance".equals(m.getName())) continue;
            if (!Modifier.isStatic(m.getModifiers()) || !Modifier.isPublic(m.getModifiers())) continue;
            if (m.getReturnType() == void.class || m.getReturnType().isPrimitive()) continue;
            if (!m.getReturnType().isAssignableFrom(k)) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 0) {
                if (best == null) best = m;
            } else if (p.length == 1 && isContextType(p[0])) {
                best = m;
            }
        }
        return best;
    }

    public static boolean getInstanceUsesContext(Method m) {
        return m != null && m.getParameterTypes().length == 1;
    }

    private static boolean isContextType(Class<?> t) {
        if (t == null) return false;
        if ("android.content.Context".equals(t.getName())) return true;
        try {
            for (Class<?> c = t.getSuperclass(); c != null; c = c.getSuperclass()) {
                if ("android.content.Context".equals(c.getName())) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Salt-okunur aday: public, static olmayan, parametresiz, abstract olmayan,
     * adi get/is/has ile baslayan (getInstance/getClass haric) ve donusu ilkel
     * (void/char haric) veya String/Number/Boolean/CharSequence olan metot.
     */
    public static boolean readOnlyCandidate(Method m) {
        if (m == null) return false;
        int mod = m.getModifiers();
        if (!Modifier.isPublic(mod) || Modifier.isStatic(mod) || Modifier.isAbstract(mod)) return false;
        if (m.getParameterTypes().length != 0) return false;
        String n = m.getName();
        if ("getInstance".equals(n) || "getClass".equals(n)) return false;
        if (!(n.startsWith("get") || n.startsWith("is") || n.startsWith("has"))) return false;
        Class<?> r = m.getReturnType();
        if (r == void.class || r == Void.class || r == char.class || r == Character.class) return false;
        if (r.isPrimitive()) return true;
        return r == String.class || Number.class.isAssignableFrom(r) || r == Boolean.class
                || CharSequence.class.isAssignableFrom(r);
    }

    private static String formatMethod(Method m) {
        String mods = Modifier.toString(m.getModifiers() & (Modifier.PUBLIC | Modifier.STATIC));
        return (mods.isEmpty() ? "" : mods + " ") + m.getReturnType().getName() + " "
                + m.getName() + "(" + typeNames(m.getParameterTypes()) + ")";
    }

    private static String typeNames(Class<?>[] ts) {
        if (ts == null || ts.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ts.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(ts[i] == null ? "?" : ts[i].getName());
        }
        return sb.toString();
    }

    private static List<String> annotationHints(AnnotatedElement el) {
        List<String> out = new ArrayList<>();
        if (el == null) return out;
        try {
            Annotation[] as = el.getAnnotations();
            if (as == null) return out;
            for (Annotation a : as) {
                if (a == null) continue;
                String s = describeAnnotation(a);
                if (!s.isEmpty() && !out.contains(s)) out.add(s);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String describeAnnotation(Annotation a) {
        Class<? extends Annotation> type = null;
        try {
            type = a.annotationType();
        } catch (Throwable ignored) {
        }
        if (type == null) return "";
        String base = "@" + type.getName();
        StringBuilder vals = new StringBuilder();
        try {
            for (Method m : type.getDeclaredMethods()) {
                if (m.getParameterTypes().length != 0) continue;
                try {
                    Object v = m.invoke(a);
                    String sv = annotationValue(v);
                    if (sv != null && !sv.isEmpty()) {
                        if (vals.length() > 0) vals.append(", ");
                        if (vals.length() > 160) break;
                        vals.append(m.getName()).append('=').append(sv);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        String s = vals.length() == 0 ? base : base + "(" + vals + ")";
        return clean(s, 200);
    }

    private static String annotationValue(Object v) {
        if (v == null) return "";
        if (v instanceof String) return (String) v;
        if (v instanceof String[]) {
            StringBuilder sb = new StringBuilder();
            for (String s : (String[]) v) {
                if (sb.length() > 0) sb.append('|');
                sb.append(s);
            }
            return sb.toString();
        }
        if (v instanceof Enum) return ((Enum<?>) v).name();
        if (v instanceof Class) return ((Class<?>) v).getName();
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return "";
    }

    private static List<String> splitHints(String ann) {
        List<String> out = new ArrayList<>();
        if (ann == null || ann.isEmpty()) return out;
        // Yalnizca izin cagristiran annotation'lari sinif izin listesine ekle.
        String low = ann.toLowerCase(Locale.US);
        if (low.contains("permission") || low.contains("bydauto") || low.contains("requires")) {
            out.add(ann);
        }
        return out;
    }

    private static void addHints(List<String> out, List<String> hints) {
        if (hints == null) return;
        for (String h : hints) {
            if (h != null && !h.isEmpty() && !out.contains(h)) out.add(h);
        }
    }

    private static Throwable unwrap(Throwable t) {
        Throwable c = t;
        int guard = 0;
        while (c != null && guard++ < 8) {
            if (c instanceof InvocationTargetException) {
                Throwable n = ((InvocationTargetException) c).getTargetException();
                if (n == null || n == c) break;
                c = n;
            } else if (c instanceof UndeclaredThrowableException) {
                Throwable n = ((UndeclaredThrowableException) c).getUndeclaredThrowable();
                if (n == null || n == c) break;
                c = n;
            } else {
                break;
            }
        }
        return c == null ? t : c;
    }

    private static boolean isBinderError(Throwable t) {
        if (t == null) return false;
        String n = t.getClass().getName();
        return n.contains("DeadObject") || n.contains("RemoteException") || n.contains("TransactionTooLarge")
                || n.contains("Binder") || n.contains("ServiceSpecific");
    }

    private static String safeMsg(Throwable t) {
        if (t == null) return "bilinmeyen hata";
        String m = t.getMessage();
        return clean(t.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + m), 220);
    }

    private static String clean(String s, int max) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < max; i++) {
            char c = s.charAt(i);
            sb.append(Character.isISOControl(c) ? ' ' : c);
        }
        String out = sb.toString().trim();
        if (s.length() > max) out = out + "...";
        return out;
    }
}
