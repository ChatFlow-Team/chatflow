package com.chaflow.server.config;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ServerConfigTest {
    @Test
    void createsUserScopedExpiringCoturnRestCredentials() throws Exception {
        String secret = "test-only-turn-secret";
        long now = 1_700_000_000L;

        Map<String,Object> config = ServerConfig.iceConfig(" turn:relay.example:3478 ", secret, 42, now);
        String username = (now + 24 * 60 * 60) + ":42";
        Mac hmac = Mac.getInstance("HmacSHA1");
        hmac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        String expectedPassword = Base64.getEncoder()
                .encodeToString(hmac.doFinal(username.getBytes(StandardCharsets.UTF_8)));

        assertEquals("turn:relay.example:3478", config.get("turnUrls"));
        assertEquals(username, config.get("username"));
        assertEquals(expectedPassword, config.get("password"));
    }

    @Test
    void omitsTurnWhenConfigurationIsIncomplete() {
        assertTrue(ServerConfig.iceConfig("", "secret", 42, 1_700_000_000L).isEmpty());
        assertTrue(ServerConfig.iceConfig("turn:relay.example:3478", " ", 42, 1_700_000_000L).isEmpty());
    }
}
