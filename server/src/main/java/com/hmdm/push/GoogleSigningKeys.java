package com.hmdm.push;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class GoogleSigningKeys {
    private static final int REFRESH_INTERVAL = 60;
    private static final Pattern MAX_AGE = Pattern.compile("(?i)(?:^|,)\\s*max-age=(\\d+)\\s*(?:,|$)");
    private final Clock clock;
    private final Source source;
    private Keys cached = new Keys(0);
    private long expires;
    private long nextMissRefresh;
    private long retryAfterFailure;

    interface Source {
        Keys fetch() throws IOException, GeneralSecurityException;
    }

    static final class Keys {
        final long lifetime;
        final Map<String, PublicKey> byId = new HashMap<>();

        Keys(long lifetime) {
            this.lifetime = lifetime;
        }
    }

    GoogleSigningKeys(Clock clock, Source source) {
        this.clock = clock;
        this.source = source;
    }

    synchronized PublicKey get(String id) {
        long now = clock.instant().getEpochSecond();
        boolean unknown = !cached.byId.containsKey(id) && now >= nextMissRefresh;
        // Normal expiry can precede the miss cooldown. Only a failed fetch delays a retry.
        if (now >= retryAfterFailure && (now >= expires || unknown)) {
            try {
                Keys fresh = source.fetch();
                if (fresh.lifetime <= 0) throw new IOException();
                cached = fresh;
                expires = now + fresh.lifetime;
                nextMissRefresh = now + REFRESH_INTERVAL;
            } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                retryAfterFailure = now + REFRESH_INTERVAL;
            }
        }
        return clock.instant().getEpochSecond() < expires ? cached.byId.get(id) : null;
    }

    static Keys fetch() throws IOException, GeneralSecurityException {
        HttpURLConnection connection = (HttpURLConnection)
                new URL("https://www.googleapis.com/oauth2/v3/certs").openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(2000);
        try {
            if (connection.getResponseCode() != 200) throw new IOException();
            try (InputStream body = connection.getInputStream()) {
                return read(body, connection.getHeaderField("Cache-Control"), connection.getHeaderFieldInt("Age", 0));
            }
        } finally {
            connection.disconnect();
        }
    }

    static Keys read(InputStream body, String cacheControl, int age) throws IOException, GeneralSecurityException {
        Matcher maxAge = MAX_AGE.matcher(cacheControl == null ? "" : cacheControl);
        if (!maxAge.find()) throw new IOException();
        Keys keys = new Keys(Math.min(86400, Long.parseLong(maxAge.group(1)) - Math.max(0, age)));
        JsonNode entries = WorkerToken.JSON.readTree(body).path("keys");
        if (!entries.isArray()) throw new IOException();
        KeyFactory rsa = KeyFactory.getInstance("RSA");
        for (JsonNode entry : entries) {
            if (!"RSA".equals(entry.path("kty").textValue()) || !"RS256".equals(entry.path("alg").textValue())
                    || !"sig".equals(entry.path("use").textValue())) continue;
            String kid = entry.path("kid").textValue();
            BigInteger modulus = unsigned(entry.get("n"));
            if (kid == null || modulus.bitLength() < 2048 || keys.byId.containsKey(kid)) throw new IOException();
            keys.byId.put(kid, rsa.generatePublic(new RSAPublicKeySpec(modulus, unsigned(entry.get("e")))));
        }
        if (keys.byId.isEmpty()) throw new IOException();
        return keys;
    }

    private static BigInteger unsigned(JsonNode node) {
        return new BigInteger(1, Base64.getUrlDecoder().decode(node.textValue()));
    }
}
