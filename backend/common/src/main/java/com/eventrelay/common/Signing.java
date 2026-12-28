package com.eventrelay.common;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public record Signing(String master) {
    public Signing {
        if (master == null || master.length() < 32) throw new IllegalArgumentException("Signing key too short");
    }

    @Override public String toString() { return "Signing[redacted]"; }

    public String secret(String endpointId) {
        return hmac(master, "endpoint:v1:" + endpointId);
    }

    public String signature(String endpointId, String eventId, long timestamp, String body) {
        return "v1=" + hmac(secret(endpointId), eventId + "." + timestamp + "." + body);
    }

    private static String hmac(String key, String message) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
