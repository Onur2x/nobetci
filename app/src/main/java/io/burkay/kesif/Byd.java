package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * BYD EU cloud API istemcisi (harici kutuphane yok).
 * pyBYD (jkaberg/pyBYD) akisinin Java portu: sifreli zarf, imza, login,
 * arac listesi, GPS ve uzaktan kumanda (PIN dogrulama + tetik + sonuc poll).
 */
public final class Byd {

    private static final String TAG = "BYD";

    // ---- EU endpoint ve sabitler (tek yerde) ----
    private static final String BASE = "https://dilinkappoversea-eu.byd.auto";
    private static final String UA = "okhttp/4.12.0";
    private static final String APP_NAME = "pyBYD+0.0.86";
    private static final String COUNTRY = "NL";
    private static final String LANGUAGE = "en";
    private static final String TIME_ZONE = "Europe/Amsterdam";
    private static final String APP_VERSION = "3.6.0";
    private static final String APP_INNER_VERSION = "363";
    private static final String OSTYPE = "and";
    private static final String IMEI = "BANGCLE01234";
    private static final String MAC = "00:00:00:00:00:00";
    private static final String MODEL = "POCO F1";
    private static final String SDK = "35";
    private static final String MOD = "Xiaomi";
    private static final String MOBILE_BRAND = "XIAOMI";
    private static final String MOBILE_MODEL = "POCO F1";
    private static final String DEVICE_TYPE = "0";
    private static final String NETWORK_TYPE = "wifi";
    private static final String OS_TYPE = "15";
    private static final String OS_VERSION = "35";
    private static final String SOFT_TYPE = "0";
    private static final String TBOX_VERSION = "3";
    private static final String IS_AUTO = "1";
    private static final String IDENTIFIER_TYPE = "0";

    private static final String ENV_LOGIN = "/app/account/login";
    private static final String ENV_LIST = "/app/account/getAllListByUserId";
    private static final String ENV_VERIFY_PIN = "/vehicle/vehicleswitch/verifyControlPassword";
    private static final String ENV_GPS = "/control/getGpsInfo";
    private static final String ENV_GPS_RESULT = "/control/getGpsInfoResult";
    private static final String ENV_CONTROL = "/control/remoteControl";
    private static final String ENV_CONTROL_RESULT = "/control/remoteControlResult";

    // Bangcle zarfi: AES-128-CBC, sifir IV, "F" + base64(gizli metin).
    private static final String ENVELOPE_KEY_HEX = "e8c4dfade8d3ac104efdc38921871010";

    private static final int TIMEOUT_MS = 15000;
    private static final long SESSION_TTL_MS = 12L * 3600L * 1000L;
    private static final int[] POLL_DELAYS_MS = {1000, 500, 500, 2000, 2000, 2000, 5000, 5000, 5000, 10000};
    private static final SecureRandom RND = new SecureRandom();

    // ---- statik oturum / cache ----
    private static String sSessionUser;
    private static String sSessionPass;
    private static String sUserId;
    private static String sSignToken;
    private static String sEncryToken;
    private static long sExpiryMs;
    private static long sClockOffsetMs;

    private static String sVin;
    private static String sVinUser;
    private static String sGuestVin;
    private static boolean sGuest;
    private static final Set<String> sSettled = new HashSet<>();
    private static String sPinVerifiedKey;

    private Byd() {
    }

    private static final class Creds {
        final String user;
        final String pass;
        final String pin;

        Creds(String user, String pass, String pin) {
            this.user = user;
            this.pass = pass;
            this.pin = pin;
        }
    }

    private static final class BydException extends Exception {
        final String code;

        BydException(String code, String message) {
            super(message);
            this.code = code == null ? "" : code;
        }
    }

    private interface InnerBuilder {
        Map<String, Object> build();
    }

    // =====================================================================
    // Genel API
    // =====================================================================

    /** Arac VIN'ini dondurur: basarida "ok VIN", hatada "hata: ...". */
    public static synchronized String vin(Context c) {
        try {
            Creds cr = creds(c);
            checkLoginCreds(cr);
            ensureSession(cr);
            String v = currentVin(cr);
            return "ok " + v;
        } catch (Throwable t) {
            Log.d(TAG, "vin error: " + msg(t));
            return "hata: " + msg(t);
        }
    }

    /** Arac konumunu dondurur: "ok lat,lng https://maps.google.com/?q=lat,lng". */
    public static synchronized String locate(Context c) {
        try {
            Creds cr = creds(c);
            checkLoginCreds(cr);
            ensureSession(cr);
            String vin = currentVin(cr);
            Object trig = tokenCall(cr, ENV_GPS, vin, true, () -> {
                Map<String, Object> m = innerBase(cr);
                m.put("vin", vin);
                return m;
            });
            JSONObject t = asObject(trig);
            if (gpsReady(t)) {
                double[] pos = gpsCoords(t);
                if (pos != null) return locateResult(pos);
            }
            String serial = t.optString("requestSerial", "");
            if (serial.isEmpty()) {
                throw new BydException("no_serial", "GPS istegi icin requestSerial alinamadi");
            }
            BydException lastErr = null;
            for (int i = 0; i < 10; i++) {
                Thread.sleep(1500);
                try {
                    final String fs = serial;
                    JSONObject p = asObject(tokenCall(cr, ENV_GPS_RESULT, vin, true, () -> {
                        Map<String, Object> m = innerBase(cr);
                        m.put("vin", vin);
                        m.put("requestSerial", fs);
                        return m;
                    }));
                    String ns = p.optString("requestSerial", "");
                    if (!ns.isEmpty()) serial = ns;
                    if (gpsReady(p)) {
                        double[] pos = gpsCoords(p);
                        if (pos != null) return locateResult(pos);
                    }
                } catch (BydException e) {
                    lastErr = e;
                    if (isSessionExpired(e.code)) throw e;
                } catch (Throwable e) {
                    lastErr = new BydException("", msg(e));
                }
            }
            if (lastErr != null) throw lastErr;
            throw new BydException("gps", "GPS konumu alinamadi (arac yanit vermedi)");
        } catch (Throwable t) {
            Log.d(TAG, "locate error: " + msg(t));
            return "hata: " + msg(t);
        }
    }

    /** Uzaktan komut: lock / unlock / climate_on / climate_off / find_car. */
    public static synchronized String command(Context c, String action) {
        try {
            String a = action == null ? "" : action.trim().toLowerCase(Locale.US);
            String cmdType;
            String params = null;
            if ("lock".equals(a)) {
                cmdType = "LOCKDOOR";
            } else if ("unlock".equals(a)) {
                cmdType = "OPENDOOR";
            } else if ("climate_on".equals(a)) {
                cmdType = "OPENAIR";
                params = climateParams();
            } else if ("climate_off".equals(a)) {
                cmdType = "CLOSEAIR";
            } else if ("find_car".equals(a)) {
                cmdType = "FINDCAR";
            } else {
                return "hata: bilinmeyen BYD komutu: " + a;
            }
            Creds cr = creds(c);
            checkLoginCreds(cr);
            if (cr.pin.isEmpty()) {
                return "hata: BYD kontrol PINi ayarli degil";
            }
            ensureSession(cr);
            String vin = currentVin(cr);
            return runCommand(cr, vin, cr.pin, a, cmdType, params);
        } catch (Throwable t) {
            Log.d(TAG, "command error: " + msg(t));
            return "hata: " + msg(t);
        }
    }

    // =====================================================================
    // Akis / oturum
    // =====================================================================

    private static Creds creds(Context c) throws BydException {
        SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
        // Sifreli kayit cozulemiyorsa (Keystore anahtari kayip/bozuk) sessizce bos
        // sayma: kullaniciya yeniden kaydetmesi gerektigini acikca soyle.
        if (SecretBox.broken(p, "byd_user") || SecretBox.broken(p, "byd_pass") || SecretBox.broken(p, "byd_pin")) {
            throw new BydException("decrypt", "BYD hesabi okunamadi (sifreli kayit cozulemedi); AYARLAR > BYD HESABI bilgilerini yeniden girip Kaydet");
        }
        String u = SecretBox.get(p, "byd_user");
        String pw = SecretBox.get(p, "byd_pass");
        String pin = SecretBox.get(p, "byd_pin");
        if (u == null) u = "";
        if (pw == null) pw = "";
        if (pin == null) pin = "";
        return new Creds(u.trim(), pw, pin.trim());
    }

    private static void checkLoginCreds(Creds cr) throws BydException {
        if (cr.user.isEmpty() || cr.pass.isEmpty()) {
            throw new BydException("no_creds", "BYD hesabi ayarli degil (e-posta/parola bos)");
        }
    }

    private static void ensureSession(Creds cr) throws Exception {
        if (sUserId != null && cr.user.equals(sSessionUser) && cr.pass.equals(sSessionPass)
                && System.currentTimeMillis() < sExpiryMs - 60000L) {
            return;
        }
        boolean changed = !cr.user.equals(sSessionUser) || !cr.pass.equals(sSessionPass);
        if (changed) {
            sVin = null;
            sVinUser = null;
            sGuestVin = null;
            sGuest = false;
            sSettled.clear();
            sPinVerifiedKey = null;
        }
        invalidateSession();
        BydException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                login(cr);
                sSessionUser = cr.user;
                sSessionPass = cr.pass;
                sExpiryMs = System.currentTimeMillis() + SESSION_TTL_MS;
                Log.d(TAG, "login ok");
                return;
            } catch (BydException e) {
                last = e;
                // 1003: sunucu saati farki; Date basligindan saat duzeltilip bir kez daha denenir.
                if (!"1003".equals(e.code) || attempt == 1) throw e;
            }
        }
        if (last != null) throw last;
        throw new BydException("login", "BYD girisi yapilamadi");
    }

    private static void invalidateSession() {
        sUserId = null;
        sSignToken = null;
        sEncryToken = null;
        sExpiryMs = 0;
    }

    private static void login(Creds cr) throws Exception {
        long now = nowMs();
        String reqTs = String.valueOf(now);
        String serviceTime = String.valueOf(System.currentTimeMillis());
        String random = randomHex();

        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("agreeStatus", "0");
        inner.put("agreementType", "[1,2]");
        inner.put("appInnerVersion", APP_INNER_VERSION);
        inner.put("appVersion", APP_VERSION);
        inner.put("deviceName", MOBILE_BRAND + MOBILE_MODEL);
        inner.put("deviceType", DEVICE_TYPE);
        inner.put("imeiMD5", md5Hex(cr.user));
        inner.put("isAuto", IS_AUTO);
        inner.put("mobileBrand", MOBILE_BRAND);
        inner.put("mobileModel", MOBILE_MODEL);
        inner.put("networkType", NETWORK_TYPE);
        inner.put("osType", OS_TYPE);
        inner.put("osVersion", OS_VERSION);
        inner.put("random", random);
        inner.put("softType", SOFT_TYPE);
        inner.put("timeStamp", reqTs);
        inner.put("timeZone", TIME_ZONE);

        String encryData = aesEncryptHex(json(inner), pwdLoginKey(cr.pass));

        Map<String, Object> signFields = new LinkedHashMap<>(inner);
        signFields.put("appName", APP_NAME);
        signFields.put("countryCode", COUNTRY);
        signFields.put("functionType", "pwdLogin");
        signFields.put("identifier", cr.user);
        signFields.put("identifierType", IDENTIFIER_TYPE);
        signFields.put("language", LANGUAGE);
        signFields.put("reqTimestamp", reqTs);
        String sign = sha1Mixed(buildSignString(signFields, md5Hex(cr.pass)));

        Map<String, Object> outer = new LinkedHashMap<>();
        outer.put("appName", APP_NAME);
        outer.put("countryCode", COUNTRY);
        outer.put("encryData", encryData);
        outer.put("functionType", "pwdLogin");
        outer.put("identifier", cr.user);
        outer.put("identifierType", IDENTIFIER_TYPE);
        outer.put("imeiMD5", md5Hex(cr.user));
        outer.put("isAuto", IS_AUTO);
        outer.put("language", LANGUAGE);
        outer.put("reqTimestamp", reqTs);
        outer.put("sign", sign);
        outer.put("signKey", cr.pass);
        outer.put("ostype", OSTYPE);
        outer.put("imei", IMEI);
        outer.put("mac", MAC);
        outer.put("model", MODEL);
        outer.put("sdk", SDK);
        outer.put("mod", MOD);
        outer.put("serviceTime", serviceTime);
        outer.put("checkcode", computeCheckcode(outer));

        JSONObject resp = postSecure(ENV_LOGIN, outer);
        String code = resp.optString("code", "");
        if (!"0".equals(code)) {
            throw apiError(code, resp.optString("message", ""));
        }
        String respond = resp.optString("respondData", "");
        if (respond.isEmpty()) {
            throw new BydException("login", "BYD giris yanitinda respondData yok");
        }
        String plain = aesDecryptHex(respond, pwdLoginKey(cr.pass));
        JSONObject in = new JSONObject(plain);
        JSONObject token = in.optJSONObject("token");
        if (token == null) {
            throw new BydException("login", "BYD giris yanitinda token yok");
        }
        String uid = token.optString("userId", "");
        String st = token.optString("signToken", "");
        String et = token.optString("encryToken", "");
        if (uid.isEmpty() || st.isEmpty() || et.isEmpty()) {
            throw new BydException("login", "BYD giris yaniti eksik (userId/signToken/encryToken)");
        }
        sUserId = uid;
        sSignToken = st;
        sEncryToken = et;
    }

    private static String currentVin(Creds cr) throws Exception {
        if (sVin != null && cr.user.equals(sVinUser)) return sVin;
        Object data = tokenCall(cr, ENV_LIST, null, false, () -> innerBase(cr));
        String v = parseVehicleList(data);
        if (v == null) {
            throw new BydException("no_vin", "VIN bulunamadi (hesaba bagli arac yok)");
        }
        sVin = v;
        sVinUser = cr.user;
        Log.d(TAG, "vehicle list vin=" + v + " guest=" + sGuest);
        return v;
    }

    private static String parseVehicleList(Object data) {
        JSONArray arr = null;
        if (data instanceof JSONArray) {
            arr = (JSONArray) data;
        } else if (data instanceof JSONObject) {
            JSONObject o = (JSONObject) data;
            arr = o.optJSONArray("data");
            if (arr == null) arr = o.optJSONArray("list");
        }
        if (arr == null) return null;
        String first = null;
        boolean firstShared = false;
        String def = null;
        boolean defShared = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject v = arr.optJSONObject(i);
            if (v == null) continue;
            String vin = v.optString("vin", "");
            if (vin.isEmpty()) continue;
            boolean shared = false;
            if (v.has("empowerType") && !v.isNull("empowerType")) {
                try {
                    shared = Integer.parseInt(v.optString("empowerType", "0")) < 0;
                } catch (Throwable ignored) {
                }
            }
            if (first == null) {
                first = vin;
                firstShared = shared;
            }
            if (v.optInt("defaultCar", 0) == 1) {
                def = vin;
                defShared = shared;
            }
        }
        String chosen = def != null ? def : first;
        if (chosen != null) {
            sGuestVin = chosen;
            sGuest = def != null ? defShared : firstShared;
        }
        return chosen;
    }

    // =====================================================================
    // Tokenli istekler
    // =====================================================================

    private static Object tokenCall(Creds cr, String endpoint, String vin, boolean vehicle, InnerBuilder b) throws Exception {
        ensureSession(cr);
        boolean reauthTried = false;
        boolean flipTried = false;
        String firstWrongCode = null;
        String firstWrongMsg = null;
        while (true) {
            boolean guest = vehicle && vin != null && vin.equals(sGuestVin) && sGuest;
            String userType = vehicle ? (guest ? "1" : "0") : null;
            Map<String, Object> inner = b.build();
            JSONObject resp = tokenPost(endpoint, inner, userType);
            String code = resp.optString("code", "");
            if ("0".equals(code)) {
                if (vehicle && vin != null) {
                    sGuestVin = vin;
                    sGuest = guest;
                }
                return decodeRespond(resp, md5Hex(sEncryToken));
            }
            String msg = resp.optString("message", "");
            if (vehicle && vin != null) {
                String wrong = guest ? "8003" : "1001";
                if (code.equals(wrong)) {
                    if (!flipTried && !sSettled.contains(vin + "|" + endpoint)) {
                        flipTried = true;
                        firstWrongCode = code;
                        firstWrongMsg = msg;
                        sGuestVin = vin;
                        sGuest = !guest;
                        continue;
                    }
                    if (flipTried) {
                        sSettled.add(vin + "|" + endpoint);
                        sGuestVin = vin;
                        sGuest = !guest; // ilk tahmine geri don
                        throw apiError(firstWrongCode != null ? firstWrongCode : code,
                                firstWrongCode != null ? firstWrongMsg : msg);
                    }
                }
            }
            if (isSessionExpired(code) && !reauthTried) {
                reauthTried = true;
                invalidateSession();
                ensureSession(cr);
                continue;
            }
            throw apiError(code, msg);
        }
    }

    private static JSONObject tokenPost(String endpoint, Map<String, Object> inner, String userType) throws Exception {
        long now = nowMs();
        String reqTs = String.valueOf(now);
        String contentKey = md5Hex(sEncryToken);
        String signKey = md5Hex(sSignToken);
        String encryData = aesEncryptHex(json(inner), contentKey);

        Map<String, Object> signFields = new LinkedHashMap<>(inner);
        signFields.put("countryCode", COUNTRY);
        signFields.put("identifier", sUserId);
        signFields.put("imeiMD5", md5Hex(sSessionUser));
        signFields.put("language", LANGUAGE);
        signFields.put("reqTimestamp", reqTs);
        if (userType != null) signFields.put("userType", userType);
        String sign = sha1Mixed(buildSignString(signFields, signKey));

        Map<String, Object> outer = new LinkedHashMap<>();
        outer.put("countryCode", COUNTRY);
        outer.put("encryData", encryData);
        outer.put("identifier", sUserId);
        outer.put("imeiMD5", md5Hex(sSessionUser));
        outer.put("language", LANGUAGE);
        outer.put("reqTimestamp", reqTs);
        outer.put("sign", sign);
        outer.put("ostype", OSTYPE);
        outer.put("imei", IMEI);
        outer.put("mac", MAC);
        outer.put("model", MODEL);
        outer.put("sdk", SDK);
        outer.put("mod", MOD);
        outer.put("serviceTime", String.valueOf(System.currentTimeMillis()));
        if (userType != null) outer.put("userType", userType);
        outer.put("checkcode", computeCheckcode(outer));

        return postSecure(endpoint, outer);
    }

    private static Object decodeRespond(JSONObject resp, String contentKey) throws Exception {
        String respond = resp.optString("respondData", "");
        if (respond.isEmpty()) return new JSONObject();
        String plain = aesDecryptHex(respond, contentKey);
        if (plain == null) return new JSONObject();
        String text = plain.trim();
        if (text.isEmpty()) return new JSONObject();
        if (text.startsWith("[")) return new JSONArray(text);
        return new JSONObject(text);
    }

    private static Map<String, Object> innerBase(Creds cr) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("deviceType", DEVICE_TYPE);
        m.put("imeiMD5", md5Hex(cr.user));
        m.put("networkType", NETWORK_TYPE);
        m.put("random", randomHex());
        m.put("timeStamp", String.valueOf(nowMs()));
        m.put("version", APP_INNER_VERSION);
        return m;
    }

    private static JSONObject asObject(Object o) {
        return o instanceof JSONObject ? (JSONObject) o : new JSONObject();
    }

    // =====================================================================
    // GPS
    // =====================================================================

    private static JSONObject gpsData(JSONObject o) {
        JSONObject d = o.optJSONObject("data");
        return d != null ? d : o;
    }

    private static boolean gpsReady(JSONObject o) {
        if (o == null) return false;
        JSONObject d = gpsData(o);
        if (d.length() == 0) return false;
        String res = d.optString("res", o.optString("res", ""));
        if ("1".equals(res)) return false;
        // Sadece requestSerial varsa arac henuz yanit vermemis demektir.
        if (d.length() == 1 && d.has("requestSerial")) return false;
        return true;
    }

    private static double[] gpsCoords(JSONObject o) {
        try {
            JSONObject d = gpsData(o);
            String la = d.has("latitude") ? d.optString("latitude", "") : d.optString("latitudeDone", "");
            String lo = d.has("longitude") ? d.optString("longitude", "") : d.optString("longitudeDone", "");
            if (la.isEmpty() || lo.isEmpty()) return null;
            double lat = Double.parseDouble(la);
            double lon = Double.parseDouble(lo);
            if (Double.isNaN(lat) || Double.isNaN(lon) || Double.isInfinite(lat) || Double.isInfinite(lon)) return null;
            if (lat == 0.0 && lon == 0.0) return null; // Null-Island yer tutucu
            if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return null;
            return new double[]{lat, lon};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String locateResult(double[] pos) {
        String lat = String.format(Locale.US, "%.6f", pos[0]);
        String lon = String.format(Locale.US, "%.6f", pos[1]);
        return "ok " + lat + "," + lon + " https://maps.google.com/?q=" + lat + "," + lon;
    }

    // =====================================================================
    // Uzaktan kumanda
    // =====================================================================

    private static String climateParams() {
        Map<String, Object> m = new TreeMap<>();
        m.put("airAccuracy", 1);
        m.put("airConditioningMode", 1);
        m.put("airSet", null);
        m.put("copilotSettingTemp", 7); // 21 C (scale = C - 14)
        m.put("cycleMode", 2);
        m.put("mainSettingTemp", 7);
        m.put("remoteMode", 4);
        m.put("timeSpan", 3); // 20 dk
        return json(m);
    }

    private static void verifyPinOnce(Creds cr, String vin, String pwdHash) throws Exception {
        String key = cr.user + "|" + vin + "|" + pwdHash;
        if (key.equals(sPinVerifiedKey)) return;
        Object data = tokenCall(cr, ENV_VERIFY_PIN, vin, true, () -> {
            Map<String, Object> m = innerBase(cr);
            m.put("vin", vin);
            m.put("commandPwd", pwdHash);
            m.put("functionType", "remoteControl");
            return m;
        });
        if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            if (d.has("ok") && !d.isNull("ok") && !d.optBoolean("ok", true)) {
                throw new BydException("pin", "kontrol PINi dogrulanamadi");
            }
        }
        sPinVerifiedKey = key;
        Log.d(TAG, "control PIN verified");
    }

    private static String runCommand(Creds cr, String vin, String pin, String action,
                                     String cmdType, String paramsJson) throws Exception {
        final String pwdHash = md5Hex(pin);
        verifyPinOnce(cr, vin, pwdHash);

        JSONObject res = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                res = asObject(tokenCall(cr, ENV_CONTROL, vin, true, () -> {
                    Map<String, Object> m = innerBase(cr);
                    m.put("vin", vin);
                    m.put("commandPwd", pwdHash);
                    m.put("commandType", cmdType);
                    if (paramsJson != null) m.put("controlParamsMap", paramsJson);
                    return m;
                }));
                break;
            } catch (BydException e) {
                if ("6024".equals(e.code) && attempt < 2) {
                    Thread.sleep(5000);
                    continue;
                }
                throw e;
            }
        }
        if (res == null) throw new BydException("control", "komut gonderilemedi");
        if (isControlReady(res)) return controlResult(action, res);

        String serial = res.optString("requestSerial", "");
        if (serial.isEmpty()) {
            throw new BydException("no_serial", "komut onaylanamadi (arac requestSerial dondurmedi)");
        }
        JSONObject latest = res;
        boolean reached = false;
        for (int i = 0; i < POLL_DELAYS_MS.length; i++) {
            Thread.sleep(POLL_DELAYS_MS[i]);
            try {
                final String fs = serial;
                JSONObject p = asObject(tokenCall(cr, ENV_CONTROL_RESULT, vin, true, () -> {
                    Map<String, Object> m = innerBase(cr);
                    m.put("vin", vin);
                    m.put("commandPwd", pwdHash);
                    m.put("commandType", cmdType);
                    m.put("requestSerial", fs);
                    return m;
                }));
                latest = p;
                String ns = p.optString("requestSerial", "");
                if (!ns.isEmpty()) serial = ns;
                if (isControlReady(p)) {
                    reached = true;
                    break;
                }
            } catch (BydException e) {
                if (isSessionExpired(e.code)) throw e;
            } catch (Throwable ignored) {
            }
        }
        if (reached) return controlResult(action, latest);
        throw new BydException("timeout", "komut zaman asimina ugradi (arac uykuda veya cevrimdisi olabilir)");
    }

    private static boolean isControlReady(JSONObject o) {
        if (o == null) return false;
        if (o.has("controlState") && !o.isNull("controlState")) {
            try {
                if (Integer.parseInt(o.optString("controlState", "0").trim()) != 0) return true;
            } catch (Throwable ignored) {
            }
        }
        if (o.has("res") && !o.isNull("res")) {
            try {
                if (Integer.parseInt(o.optString("res", "0").trim()) >= 2) return true;
            } catch (Throwable ignored) {
            }
        }
        return o.has("result") && !o.isNull("result");
    }

    private static String controlResult(String action, JSONObject o) {
        int state = -1;
        if (o.has("controlState") && !o.isNull("controlState")) {
            try {
                state = Integer.parseInt(o.optString("controlState", "-1").trim());
            } catch (Throwable ignored) {
            }
        } else if (o.has("res") && !o.isNull("res")) {
            try {
                int r = Integer.parseInt(o.optString("res", "0").trim());
                if (r == 2 || r == 4) state = 1;
                else if (r >= 2) state = 2;
            } catch (Throwable ignored) {
            }
        }
        if (state == 1) return "ok " + action + " komutu tamamlandi";
        if (state == 2) {
            String m = o.optString("message", o.optString("msg", ""));
            return "hata: arac komutu reddetti" + (m.isEmpty() ? "" : " (" + m + ")");
        }
        return "ok " + action + " komutu gonderildi";
    }

    // =====================================================================
    // HTTP + zarf
    // =====================================================================

    private static JSONObject postSecure(String endpoint, Map<String, Object> outer) throws Exception {
        HttpURLConnection conn = null;
        try {
            String envelope = encodeEnvelope(json(outer));
            Map<String, Object> bodyMap = new LinkedHashMap<>();
            bodyMap.put("request", envelope);
            byte[] body = json(bodyMap).getBytes(StandardCharsets.UTF_8);

            conn = (HttpURLConnection) new URL(BASE + endpoint).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("accept-encoding", "identity");
            conn.setRequestProperty("content-type", "application/json; charset=UTF-8");
            conn.setRequestProperty("user-agent", UA);
            OutputStream os = conn.getOutputStream();
            os.write(body);
            os.close();

            int status = conn.getResponseCode();
            syncClock(conn.getHeaderField("Date"));
            InputStream is = null;
            try {
                is = (status >= 200 && status < 300) ? conn.getInputStream() : conn.getErrorStream();
            } catch (Throwable ignored) {
                is = conn.getErrorStream();
            }
            String text = readAll(is);
            if (status < 200 || status >= 300) {
                throw new BydException("http_" + status, "BYD HTTP " + status + " " + snippet(text));
            }
            JSONObject top = new JSONObject(text);
            String enc = top.optString("response", "");
            if (enc.trim().isEmpty()) {
                throw new BydException("bad_response", "BYD yanitinda response alani yok");
            }
            String plain = envelopeDecode(enc).trim();
            if (plain.startsWith("F{") || plain.startsWith("F[")) plain = plain.substring(1);
            JSONObject resp = new JSONObject(plain);
            Log.d(TAG, endpoint + " code=" + resp.optString("code", "?"));
            return resp;
        } catch (BydException e) {
            throw e;
        } catch (Throwable t) {
            throw new BydException("", "BYD baglanti hatasi: " + msg(t));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String snippet(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    private static void syncClock(String dateHeader) {
        if (dateHeader == null || dateHeader.trim().isEmpty()) return;
        try {
            SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("GMT"));
            Date d = f.parse(dateHeader.trim());
            if (d == null) return;
            long drift = d.getTime() - System.currentTimeMillis();
            if (Math.abs(drift) > 30000L) sClockOffsetMs = drift;
            else sClockOffsetMs = 0;
        } catch (Throwable ignored) {
        }
    }

    private static long nowMs() {
        return System.currentTimeMillis() + sClockOffsetMs;
    }

    private static String encodeEnvelope(String plaintext) throws Exception {
        byte[] key = hexToBytes(ENVELOPE_KEY_HEX);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        return "F" + Base64.getEncoder().encodeToString(ct);
    }

    private static String envelopeDecode(String encoded) throws Exception {
        String s = encoded == null ? "" : encoded.trim();
        s = s.replaceAll("\\s+", "");
        s = s.replace('-', '+').replace('_', '/');
        if (s.length() > 1 && (s.charAt(0) == 'F' || s.charAt(0) == 'S')) s = s.substring(1);
        while (s.length() % 4 != 0) s = s + "=";
        byte[] ct = Base64.getDecoder().decode(s);
        byte[] key = hexToBytes(ENVELOPE_KEY_HEX);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        return new String(c.doFinal(ct), StandardCharsets.UTF_8);
    }

    // =====================================================================
    // Kripto / imza / JSON yardimcilari
    // =====================================================================

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return hex(md.digest(s.getBytes(StandardCharsets.UTF_8)), true);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static String md5Lower(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return hex(md.digest(s.getBytes(StandardCharsets.UTF_8)), false);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static String pwdLoginKey(String password) {
        return md5Hex(md5Hex(password));
    }

    private static String sha1Mixed(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder mixed = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                String h = String.format(Locale.US, "%02x", d[i] & 0xff);
                mixed.append(i % 2 == 0 ? h.toUpperCase(Locale.US) : h);
            }
            StringBuilder out = new StringBuilder();
            for (int j = 0; j < mixed.length(); j++) {
                char ch = mixed.charAt(j);
                if (ch == '0' && j % 2 == 0) continue;
                out.append(ch);
            }
            return out.toString();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static String buildSignString(Map<String, Object> fields, String password) {
        TreeMap<String, Object> sorted = new TreeMap<>(fields);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : sorted.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=');
            sb.append(e.getValue() == null ? "null" : String.valueOf(e.getValue()));
        }
        sb.append("&password=").append(password);
        return sb.toString();
    }

    /** checkcode: outer'in checkcode'suz kompakt JSON MD5'i, parcalari yeniden sirali. */
    private static String computeCheckcode(Map<String, Object> outerWithoutCheckcode) {
        String md5 = md5Lower(json(outerWithoutCheckcode));
        return md5.substring(24, 32) + md5.substring(8, 16) + md5.substring(16, 24) + md5.substring(0, 8);
    }

    private static String aesEncryptHex(String plaintext, String keyHex) throws Exception {
        byte[] key = hexToBytes(keyHex);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        return hex(ct, true);
    }

    private static String aesDecryptHex(String cipherHex, String keyHex) throws Exception {
        byte[] key = hexToBytes(keyHex);
        byte[] ct = hexToBytes(cipherHex);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        return new String(c.doFinal(ct), StandardCharsets.UTF_8);
    }

    private static String hex(byte[] data, boolean upper) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            String h = String.format(Locale.US, "%02x", b & 0xff);
            sb.append(upper ? h.toUpperCase(Locale.US) : h);
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(String s) {
        String t = s == null ? "" : s.trim();
        if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2);
        int n = t.length();
        if (n % 2 != 0) throw new IllegalArgumentException("hex uzunlugu cift olmali");
        byte[] out = new byte[n / 2];
        for (int i = 0; i < n; i += 2) {
            int hi = Character.digit(t.charAt(i), 16);
            int lo = Character.digit(t.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("gecersiz hex");
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String randomHex() {
        byte[] b = new byte[16];
        RND.nextBytes(b);
        return hex(b, true);
    }

    /** Kompakt JSON (LinkedHashMap sirasi korunur; org.json'a bagli degil). */
    private static String json(Object v) {
        if (v == null) return "null";
        if (v instanceof String) return quote((String) v);
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        if (v instanceof Map) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(String.valueOf(e.getKey()))).append(':').append(json(e.getValue()));
            }
            return sb.append('}').toString();
        }
        if (v instanceof List) {
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (Object o : (List<?>) v) {
                if (!first) sb.append(',');
                first = false;
                sb.append(json(o));
            }
            return sb.append(']').toString();
        }
        return quote(String.valueOf(v));
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    else sb.append(ch);
                    break;
            }
        }
        return sb.append('"').toString();
    }

    // =====================================================================
    // Hata / yardimcilar
    // =====================================================================

    private static boolean isSessionExpired(String code) {
        return "1002".equals(code) || "1005".equals(code) || "1010".equals(code)
                || "1011".equals(code) || "3001".equals(code) || "3003".equals(code);
    }

    private static BydException apiError(String code, String message) {
        String c = code == null ? "" : code;
        String m = message == null ? "" : message;
        String f;
        if ("5005".equals(c)) f = "kontrol PINi yanlis";
        else if ("5006".equals(c)) f = "kontrol PINi bugun icin kilitli";
        else if ("5011".equals(c)) f = "BYD uygulamasinda uzaktan kumanda PINi ayarli degil";
        else if ("6024".equals(c)) f = "onceki komut hala suruyor veya cok sik istek";
        else if ("1008".equals(c)) f = "BYD servisi mesgul, biraz sonra tekrar dene";
        else if ("6002".equals(c)) f = "arac cevrimdisi veya uykuda (T-Box)";
        else if ("1009".equals(c)) f = "arac cevrimdisi veya T-Box yanit vermiyor";
        else if ("6051".equals(c)) f = "GPS konumu su an yok";
        else if ("8002".equals(c)) f = "paylasilan hesapta konum izni yok";
        else if ("1001".equals(c)) f = "arac bu islemi desteklemiyor veya yetki yok";
        else if ("8003".equals(c)) f = "arac yetkilendirme gecersiz";
        else if ("1003".equals(c)) f = "sunucu saat farki";
        else if ("1007".equals(c)) f = "istek imzasi gecersiz";
        else f = "BYD API hatasi (kod " + c + ")";
        if (!m.isEmpty()) f = f + " - " + m;
        return new BydException(c, f);
    }

    private static String msg(Throwable t) {
        if (t == null) return "bilinmeyen hata";
        String m = t.getMessage();
        return (m == null || m.trim().isEmpty()) ? t.getClass().getSimpleName() : m;
    }
}
