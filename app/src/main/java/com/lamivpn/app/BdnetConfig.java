package com.lamivpn.app;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Parser and serializer for BD Net VPN (.bdnet) configuration files.
 * The format is a lowercase hexadecimal string encoding UTF-8 JSON XOR'd with a 12-byte key.
 * The optional "sausage" field uses the same XOR+hex encoding to store the SNI / bug host.
 */
public class BdnetConfig {
    private static final byte[] XOR_KEY = "4%PdXch>fkP]".getBytes(StandardCharsets.US_ASCII);

    public String sourceFileName = "abdo New.bdnet";
    public String friendlyName = "abdo New";
    public String payload = "";
    public String sni = "";
    public String host = "";
    public String port = "";
    public String dotHost = "";
    public String message = "";
    public String method = "ssl";
    public boolean sslws = false;
    public String query = "normal";
    public String category = "ocskpnormal";
    public boolean isHostResolve = true;
    public boolean isHostSni = false;
    public boolean isAutoSelect = true;
    public boolean allowInsecure = true;
    public String tlsVersion = "3"; // "2" = TLS 1.2, "3" = TLS 1.3
    public boolean isProxyProtected = false;
    public int reconnectSeconds = 5;
    public String tweakExpiry = "";
    public String hwidLock = "";
    public boolean mobileDataOnly = false;
    public boolean blockRooted = false;
    public String tweakPassword = "";
    public String customDns = "1.1.1.1";

    public boolean hasServer() {
        return host != null && !host.trim().isEmpty() && getPortInt() > 0 && getPortInt() <= 65535;
    }

    public int getPortInt() {
        if (port == null || port.trim().isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(port.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public String getTlsLabel() {
        if ("3".equals(tlsVersion) || "1.3".equals(tlsVersion)) {
            return "TLS 1.3";
        } else if ("2".equals(tlsVersion) || "1.2".equals(tlsVersion)) {
            return "TLS 1.2";
        } else if ("1".equals(tlsVersion) || "1.1".equals(tlsVersion)) {
            return "TLS 1.1";
        }
        return "TLS Auto";
    }

    public String getEffectiveMethodLabel() {
        String m = method == null ? "ssl" : method.trim().toUpperCase(Locale.US);
        if (sslws) {
            return m + " + WS";
        }
        if (payload != null && !payload.trim().isEmpty()) {
            return m + " + Payload";
        }
        return m;
    }

    public static String xorHexDecode(String hex) {
        if (hex == null) {
            return "";
        }
        String clean = hex.trim().replaceAll("\\s+", "");
        if (clean.isEmpty() || clean.length() % 2 != 0) {
            return "";
        }
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(clean.charAt(i * 2), 16);
            int lo = Character.digit(clean.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hexadecimal content in .bdnet file");
            }
            int b = (hi << 4) | lo;
            out[i] = (byte) (b ^ XOR_KEY[i % XOR_KEY.length]);
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    public static String xorHexEncode(String plain) {
        if (plain == null || plain.isEmpty()) {
            return "";
        }
        byte[] data = plain.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (int i = 0; i < data.length; i++) {
            int enc = (data[i] ^ XOR_KEY[i % XOR_KEY.length]) & 0xFF;
            sb.append(String.format(Locale.US, "%02x", enc));
        }
        return sb.toString();
    }

    public static BdnetConfig parse(String rawContent, String fileName) throws JSONException {
        if (rawContent == null || rawContent.trim().isEmpty()) {
            throw new IllegalArgumentException("الملف فارغ");
        }
        String trimmed = rawContent.trim();
        String jsonStr;
        if (trimmed.startsWith("{")) {
            jsonStr = trimmed;
        } else {
            jsonStr = xorHexDecode(trimmed);
        }
        JSONObject obj = new JSONObject(jsonStr);
        BdnetConfig cfg = new BdnetConfig();
        cfg.sourceFileName = (fileName == null || fileName.isEmpty()) ? "config.bdnet" : fileName;
        cfg.friendlyName = obj.optString("friendly_name", cfg.sourceFileName.replace(".bdnet", ""));
        cfg.payload = obj.optString("payload", "");
        String rawSausage = obj.optString("sausage", "");
        if (!rawSausage.isEmpty()) {
            try {
                cfg.sni = xorHexDecode(rawSausage);
            } catch (Exception ignored) {
                cfg.sni = rawSausage;
            }
        }
        cfg.host = obj.optString("host", "").trim();
        cfg.port = obj.optString("port", "").trim();
        cfg.dotHost = obj.optString("dothost", "").trim();
        cfg.message = obj.optString("message", "");
        cfg.method = obj.optString("method", "ssl");
        cfg.sslws = parseBool(obj.optString("sslws", "false"));
        cfg.query = obj.optString("query", "normal");
        cfg.category = obj.optString("category", "ocskpnormal");
        cfg.isHostResolve = parseBool(obj.optString("isHostResolve", "true"));
        cfg.isHostSni = parseBool(obj.optString("isHostSni", "false"));
        cfg.isAutoSelect = parseBool(obj.optString("isAutoSelect", "false"));
        cfg.allowInsecure = parseBool(obj.optString("allowInsecure", "true"));
        cfg.tlsVersion = obj.optString("tlsVersion", "3");
        cfg.isProxyProtected = parseBool(obj.optString("isProxyProtected", "false"));
        try {
            cfg.reconnectSeconds = Math.max(1, Integer.parseInt(obj.optString("reconnectSeconds", "5").trim()));
        } catch (NumberFormatException ignored) {
            cfg.reconnectSeconds = 5;
        }
        cfg.tweakExpiry = obj.optString("tweak_expiry", "");
        cfg.hwidLock = obj.optString("hwid_lock", "");
        cfg.mobileDataOnly = parseBool(obj.optString("mobile_data_only", "false"));
        cfg.blockRooted = parseBool(obj.optString("block_rooted", "false"));
        cfg.tweakPassword = obj.optString("tweak_password", "");
        cfg.customDns = obj.optString("custom_dns", "1.1.1.1");
        return cfg;
    }

    public String toJsonString() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("friendly_name", friendlyName == null ? "" : friendlyName);
        obj.put("payload", payload == null ? "" : payload);
        obj.put("sausage", (sni == null || sni.isEmpty()) ? "" : xorHexEncode(sni.trim()));
        obj.put("host", host == null ? "" : host.trim());
        obj.put("port", port == null ? "" : port.trim());
        obj.put("dothost", dotHost == null ? "" : dotHost.trim());
        obj.put("message", message == null ? "" : message);
        obj.put("method", method == null ? "ssl" : method.trim().toLowerCase(Locale.US));
        obj.put("sslws", String.valueOf(sslws));
        obj.put("query", query == null ? "normal" : query);
        obj.put("category", category == null ? "ocskpnormal" : category);
        obj.put("isHostResolve", String.valueOf(isHostResolve));
        obj.put("isHostSni", String.valueOf(isHostSni));
        obj.put("isAutoSelect", String.valueOf(isAutoSelect));
        obj.put("allowInsecure", String.valueOf(allowInsecure));
        obj.put("tlsVersion", tlsVersion == null ? "3" : tlsVersion);
        obj.put("isProxyProtected", String.valueOf(isProxyProtected));
        obj.put("reconnectSeconds", String.valueOf(Math.max(1, reconnectSeconds)));
        obj.put("tweak_expiry", tweakExpiry == null ? "" : tweakExpiry);
        obj.put("hwid_lock", hwidLock == null ? "" : hwidLock);
        obj.put("mobile_data_only", String.valueOf(mobileDataOnly));
        obj.put("block_rooted", String.valueOf(blockRooted));
        obj.put("tweak_password", tweakPassword == null ? "" : tweakPassword);
        return obj.toString();
    }

    public String toBdnetHex() throws JSONException {
        return xorHexEncode(toJsonString());
    }

    public String toStorageJson() throws JSONException {
        JSONObject obj = new JSONObject(toJsonString());
        obj.put("source_file_name", sourceFileName);
        obj.put("custom_dns", customDns == null ? "1.1.1.1" : customDns);
        return obj.toString();
    }

    public static BdnetConfig fromStorageJson(String raw) throws JSONException {
        JSONObject obj = new JSONObject(raw);
        BdnetConfig cfg = parse(raw, obj.optString("source_file_name", "abdo New.bdnet"));
        cfg.customDns = obj.optString("custom_dns", "1.1.1.1");
        return cfg;
    }

    private static boolean parseBool(String value) {
        return "true".equalsIgnoreCase(value) || "1".equals(value);
    }
}
