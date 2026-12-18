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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class GoogleSigningKeys {
    private static final int REQUEST_WAIT_SECONDS = 3;
    private static final int FETCH_SECONDS = 4;
    private static final int REFRESH_INTERVAL = 60;
    private static final Pattern MAX_AGE = Pattern.compile("(?i)(?:^|,)\\s*max-age=(\\d+)\\s*(?:,|$)");
    private final Clock clock;
    private final Source source;
    private Keys cached = new Keys(0);
    private long expires;
    private long nextMissRefresh;
    private long retryAfterFailure;
    private Refresh inFlight;

    interface Source {
        Keys fetch(Consumer<Runnable> onTimeout) throws IOException, GeneralSecurityException;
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

    PublicKey get(String id) {
        Refresh refresh;
        synchronized (this) {
            long now = clock.instant().getEpochSecond();
            if (now < expires && cached.byId.containsKey(id)) return cached.byId.get(id);
            if (now < retryAfterFailure) return null;
            if (inFlight == null) {
                if (now < expires && now < nextMissRefresh) return null;
                inFlight = new Refresh(now);
                inFlight.start();
            }
            refresh = inFlight;
        }

        try {
            if (!refresh.done.await(REQUEST_WAIT_SECONDS, TimeUnit.SECONDS)) return null;
        } catch (InterruptedException interrupted) {
            // Other requests may still need this refresh.
            Thread.currentThread().interrupt();
            return null;
        }
        synchronized (this) {
            return clock.instant().getEpochSecond() < expires ? cached.byId.get(id) : null;
        }
    }

    private final class Refresh {
        final CountDownLatch done = new CountDownLatch(1);
        final long started;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FETCH_SECONDS);
        final Thread worker = daemon("push-key-fetch", this::load);
        volatile Runnable abort;

        Refresh(long started) {
            this.started = started;
        }

        void start() {
            daemon("push-key-deadline", this::watch).start();
            worker.start();
        }

        void load() {
            Keys fresh = null;
            try {
                if (deadline - System.nanoTime() > 0) {
                    fresh = source.fetch(cancel -> abort = cancel);
                }
            } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                // Leave the previous keys and their original expiration untouched.
            } finally {
                synchronized (GoogleSigningKeys.this) {
                    if (done.getCount() != 0) {
                        complete(deadline - System.nanoTime() > 0 ? fresh : null);
                    }
                    inFlight = null;
                }
            }
        }

        void watch() {
            try {
                if (done.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) return;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            synchronized (GoogleSigningKeys.this) {
                if (done.getCount() == 0) return;
                complete(null);
            }
            // HTTPS reads may ignore interruption. Abort outside the cache lock.
            worker.interrupt();
            Runnable cancel = abort;
            try {
                if (cancel != null) cancel.run();
            } catch (RuntimeException ignored) {
                // The timeout already failed closed. Keep connection errors off the daemon's stderr.
            }
        }

        // Called once under the cache lock. A timed-out worker retains its slot until it exits.
        void complete(Keys fresh) {
            long now = clock.instant().getEpochSecond();
            if (fresh == null || started + fresh.lifetime <= now) {
                retryAfterFailure = now + REFRESH_INTERVAL;
            } else {
                cached = fresh;
                expires = started + fresh.lifetime;
                nextMissRefresh = now + REFRESH_INTERVAL;
            }
            done.countDown();
        }
    }

    private static Thread daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    static Keys fetch(Consumer<Runnable> onTimeout) throws IOException, GeneralSecurityException {
        HttpURLConnection connection = (HttpURLConnection)
                new URL("https://www.googleapis.com/oauth2/v3/certs").openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(2000);
        onTimeout.accept(connection::disconnect);
        try {
            if (Thread.currentThread().isInterrupted() || connection.getResponseCode() != 200) throw new IOException();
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
