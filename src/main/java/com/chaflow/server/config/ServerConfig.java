package com.chaflow.server.config;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Map;

/** Centralized server runtime configuration. */
public final class ServerConfig {
    private static final long TURN_CREDENTIAL_TTL_SECONDS = 24 * 60 * 60;

    private ServerConfig(){}
    public static int port(){
        int value=Integer.parseInt(System.getenv().getOrDefault("CHAFLOW_PORT","5050"));
        if(value<1||value>65535) throw new IllegalArgumentException("CHAFLOW_PORT must be between 1 and 65535.");
        return value;
    }

    /** Generates Coturn REST credentials only for authenticated participants in an active call. */
    public static Map<String,Object> iceConfig(long userId) {
        return iceConfig(
                System.getenv().getOrDefault("CHAFLOW_TURN_URLS",""),
                System.getenv().getOrDefault("CHAFLOW_TURN_SECRET",""),
                userId,
                System.currentTimeMillis() / 1000);
    }

    static Map<String,Object> iceConfig(String urls, String secret, long userId, long nowEpochSeconds) {
        String normalizedUrls = urls == null ? "" : urls.trim();
        String normalizedSecret = secret == null ? "" : secret.trim();
        if (normalizedUrls.isEmpty() || normalizedSecret.isEmpty()) return Map.of();
        if (userId <= 0) throw new IllegalArgumentException("A valid user is required for TURN credentials.");

        long expiry = Math.addExact(nowEpochSeconds, TURN_CREDENTIAL_TTL_SECONDS);
        String username = expiry + ":" + userId;
        try {
            Mac hmac = Mac.getInstance("HmacSHA1");
            hmac.init(new SecretKeySpec(normalizedSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            String password = Base64.getEncoder().encodeToString(hmac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
            return Map.of("turnUrls", normalizedUrls, "username", username, "password", password);
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Could not generate TURN credentials.", error);
        }
    }
}
