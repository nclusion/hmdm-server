package com.hmdm.push;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static com.hmdm.push.WorkerTokenTest.*;
import static org.junit.Assert.*;

public class GoogleSigningKeysTest {
    private long now = NOW;
    private int requests;
    private String id = "first";
    private final Clock clock = new Clock() {
        public Instant instant() { return Instant.ofEpochSecond(now); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
    };

    @Test
    public void refreshesOnRotationThrottlesMissesAndNeverUsesExpiredKeys() {
        RSAPublicKey key = (RSAPublicKey) KEY.getPublic();
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, () -> {
            requests++;
            if (id == null) throw new IOException("synthetic-network-error");
            String json = "{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\"" + id
                    + "\",\"n\":\"" + encode(key.getModulus().toByteArray())
                    + "\",\"e\":\"" + encode(key.getPublicExponent().toByteArray()) + "\"}]}";
            return GoogleSigningKeys.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                    "public, max-age=120, must-revalidate", 10);
        });
        assertTrue(key.equals(keys.get("first")));
        id = "second";
        assertTrue(keys.get("second") == null);
        assertEquals(1, requests);
        now += 60;
        assertTrue(key.equals(keys.get("second")));
        assertTrue(keys.get("first") == null);
        assertEquals(2, requests);
        now += 60;
        id = null;
        assertTrue(keys.get("unknown") == null);
        assertTrue(key.equals(keys.get("second")));
        now += 50;
        assertTrue(keys.get("second") == null);
        assertTrue(keys.get("another") == null);
        assertEquals(3, requests);
        now += 10;
        id = "third";
        assertTrue(key.equals(keys.get("third")));
        assertEquals(4, requests);
    }
}
