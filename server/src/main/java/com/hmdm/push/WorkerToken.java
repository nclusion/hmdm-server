package com.hmdm.push;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Clock;
import java.util.Base64;
import java.util.function.Function;

/** Verifies a compact Google ID token. No token field selects an algorithm or a key URL. */
public final class WorkerToken {
    static final int MAX_LENGTH = 8192;
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Clock clock;
    private final Function<String, PublicKey> keys;

    public WorkerToken(Clock clock, Function<String, PublicKey> keys) {
        this.clock = clock;
        this.keys = keys;
    }

    public boolean valid(String token, String audience, String subject) {
        if (token == null || token.length() > MAX_LENGTH) return false;
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 3) return false;
            JsonNode header = JSON.readTree(decode(parts[0]));
            String kid = header.path("kid").textValue();
            if (!"RS256".equals(header.path("alg").textValue()) || header.has("crit")
                    || header.has("b64") || kid == null || kid.trim().isEmpty()) return false;
            PublicKey key = keys.apply(kid);
            if (key == null) return false;
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(key);
            signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(decode(parts[2]))) return false;

            JsonNode claims = JSON.readTree(decode(parts[1]));
            String issuer = claims.path("iss").textValue();
            return ("accounts.google.com".equals(issuer) || "https://accounts.google.com".equals(issuer))
                    && audience.equals(claims.path("aud").textValue())
                    && subject.equals(claims.path("sub").textValue())
                    && current(claims);
        } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
            // Parser and verifier exceptions can contain token material.
            return false;
        }
    }

    private boolean current(JsonNode claims) {
        long now = clock.instant().getEpochSecond();
        long issued = seconds(claims.path("iat"));
        long expires = seconds(claims.path("exp"));
        return issued <= now + 60 && expires > now && expires > issued && expires - issued <= 3600
                && (!claims.has("nbf") || seconds(claims.get("nbf")) <= now + 60);
    }

    private static long seconds(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IllegalArgumentException();
        }
        return value.longValue();
    }

    private static byte[] decode(String segment) {
        byte[] bytes = Base64.getUrlDecoder().decode(segment);
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(segment)) {
            throw new IllegalArgumentException();
        }
        return bytes;
    }
}
