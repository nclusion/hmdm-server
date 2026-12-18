package com.hmdm.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.junit.Assert.*;

public class WorkerTokenTest {
    public static final String AUDIENCE = "https://synthetic.example.invalid/push";
    public static final String SUBJECT = "synthetic-worker";
    public static final long NOW = 1800000000L;
    public static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final KeyPair KEY = generateKey();

    static KeyPair generateKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new AssertionError();
        }
    }

    public static ObjectNode claims() {
        return JSON.createObjectNode().put("iss", "https://accounts.google.com")
                .put("aud", AUDIENCE).put("sub", SUBJECT).put("iat", NOW).put("exp", NOW + 3600);
    }

    static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sign(String header, String claims, KeyPair key) throws Exception {
        String input = encode(header.getBytes(StandardCharsets.UTF_8)) + "." + encode(claims.getBytes(StandardCharsets.UTF_8));
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(key.getPrivate());
        signer.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + encode(signer.sign());
    }

    public static String sign(ObjectNode claims) throws Exception {
        return sign("{\"alg\":\"RS256\",\"kid\":\"synthetic-key\"}", claims.toString(), KEY);
    }

    public static String sizedToken(int length) throws Exception {
        String header = "{\"alg\":\"RS256\",\"kid\":\"synthetic-key\"}";
        String json = claims().put("optional", "").toString();
        // Adjust by a byte when the unpadded Base64 length skips the requested size.
        for (int i = 0; i < 3; i++, header += " ") {
            int missing = length - sign(header, json, KEY).length();
            for (int size = missing * 3 / 4; size <= missing * 3 / 4 + 1; size++) {
                String value = new String(new char[size]).replace('\0', 'x');
                String token = sign(header, claims().put("optional", value).toString(), KEY);
                if (token.length() == length) return token;
            }
        }
        throw new AssertionError("Cannot construct fixture at requested length");
    }

    @Test
    public void rejectsOversizedCredentialsBeforeSelectingAKey() throws Exception {
        WorkerToken verifier = new WorkerToken(CLOCK, id -> KEY.getPublic());
        assertTrue(verifier.valid(sizedToken(8191), AUDIENCE, SUBJECT));
        assertTrue(verifier.valid(sizedToken(8192), AUDIENCE, SUBJECT));
        WorkerToken noLookup = new WorkerToken(CLOCK, id -> { throw new AssertionError(); });
        assertFalse(noLookup.valid(sizedToken(8193), AUDIENCE, SUBJECT));
    }

    @Test
    public void requiresGoogleSignatureAndExactEnvironmentIdentity() throws Exception {
        WorkerToken verifier = new WorkerToken(CLOCK, id -> "synthetic-key".equals(id) ? KEY.getPublic() : null);
        assertTrue(verifier.valid(sign(claims()), AUDIENCE, SUBJECT));
        assertTrue(verifier.valid(sign(claims().put("iss", "accounts.google.com")), AUDIENCE, SUBJECT));
        assertFalse(verifier.valid(sign(claims()), AUDIENCE + "/", SUBJECT));
        assertFalse(verifier.valid(sign(claims()), AUDIENCE, SUBJECT + "-other"));
        assertFalse(verifier.valid(sign(claims().put("iss", "synthetic.invalid")), AUDIENCE, SUBJECT));
        ObjectNode array = claims();
        array.putArray("aud").add(AUDIENCE);
        assertFalse(verifier.valid(sign(array), AUDIENCE, SUBJECT));
    }

    @Test
    public void requiresBoundedLifetimeAndUnambiguousSignedClaims() throws Exception {
        WorkerToken verifier = new WorkerToken(CLOCK, id -> "synthetic-key".equals(id) ? KEY.getPublic() : null);
        for (String name : new String[]{"iss", "aud", "sub", "iat", "exp"}) {
            ObjectNode missing = claims();
            missing.remove(name);
            assertFalse(verifier.valid(sign(missing), AUDIENCE, SUBJECT));
        }
        for (ObjectNode invalid : new ObjectNode[]{
                claims().put("iat", NOW - 3600).put("exp", NOW),
                claims().put("exp", NOW + 3601), claims().put("exp", String.valueOf(NOW + 1)),
                claims().put("iat", NOW + 61), claims().put("nbf", NOW + 61),
                claims().put("exp", Long.MAX_VALUE), claims().put("iat", Long.MIN_VALUE),
                claims().put("iat", NOW + 1).put("exp", NOW + 1)}) {
            assertFalse(verifier.valid(sign(invalid), AUDIENCE, SUBJECT));
        }
        String header = "{\"alg\":\"RS256\",\"kid\":\"synthetic-key\"}";
        for (String invalid : new String[]{header.replace("RS256", "none"), header.replace("RS256", "HS256"),
                header.replace("synthetic-key", "synthetic-other"), "{\"alg\":\"RS256\"}",
                header.replace("{", "{\"alg\":\"none\","), header + "{}"}) {
            assertFalse(verifier.valid(sign(invalid, claims().toString(), KEY), AUDIENCE, SUBJECT));
        }
        assertFalse(verifier.valid(sign(header, claims().toString(), generateKey()), AUDIENCE, SUBJECT));
        assertFalse(verifier.valid(sign(header, "{\"sub\":\"other\"," + claims().toString().substring(1), KEY), AUDIENCE, SUBJECT));
        assertFalse(verifier.valid(sign(claims()) + "=", AUDIENCE, SUBJECT));
        assertFalse(verifier.valid("synthetic.invalid", AUDIENCE, SUBJECT));
    }

    @Test
    public void neverUsesRsaPublicBytesAsAHmacSecret() throws Exception {
        WorkerToken verifier = new WorkerToken(CLOCK, id -> KEY.getPublic());
        String input = encode("{\"alg\":\"HS256\",\"kid\":\"synthetic-key\"}".getBytes(StandardCharsets.UTF_8))
                + "." + encode(JSON.writeValueAsBytes(claims()));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY.getPublic().getEncoded(), "HmacSHA256"));
        assertFalse(verifier.valid(input + "." + encode(mac.doFinal(input.getBytes(StandardCharsets.US_ASCII))),
                AUDIENCE, SUBJECT));
    }
}
