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
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class GoogleSigningKeys {
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_WORKERS = 2;
    private static final long REFRESH_INTERVAL = TimeUnit.MINUTES.toMillis(1);
    private static final Pattern MAX_AGE = Pattern.compile("(?i)(?:^|,)\\s*max-age=(\\d+)\\s*(?:,|$)");
    private final Clock clock;
    private final Source source;
    private final ThreadFactory threads;
    private final int waitMillis;
    private final int fetchMillis;
    private final int ioMillis;

    // All mutable cache state is guarded by this instance. Only inFlight may publish a result.
    private final Set<Thread> workers = new HashSet<>();
    private Keys cached = new Keys(0);
    private long expires;
    private long nextMissRefresh;
    private long retryAfterFailure;
    private Refresh inFlight;
    private boolean closed;

    interface Source {
        Keys fetch(Deadline deadline) throws IOException, GeneralSecurityException;
    }

    static final class Keys {
        final long lifetime;
        final Map<String, PublicKey> byId = new HashMap<>();

        Keys(long lifetime) {
            this.lifetime = lifetime;
        }
    }

    GoogleSigningKeys(Clock clock, Source source) {
        this(clock, source, 3000, 4000, 2000);
    }

    GoogleSigningKeys(Clock clock, Source source, int waitMillis, int fetchMillis, int ioMillis) {
        this(clock, source, waitMillis, fetchMillis, ioMillis, Thread::new);
    }

    GoogleSigningKeys(Clock clock, Source source, int waitMillis, int fetchMillis, int ioMillis, ThreadFactory threads) {
        this.threads = threads;
        this.clock = clock;
        this.source = source;
        this.waitMillis = waitMillis;
        this.fetchMillis = fetchMillis;
        this.ioMillis = ioMillis;
    }

    void shutdown() {
        Thread[] live;
        synchronized (this) {
            closed = true;
            if (inFlight != null) {
                inFlight.done.countDown();
                inFlight = null;
            }
            live = workers.toArray(new Thread[0]);
        }
        for (Thread worker : live) worker.interrupt();
    }

    PublicKey get(String id) {
        Refresh refresh;
        synchronized (this) {
            if (closed) return null;
            long now = clock.millis();
            if (now < expires && cached.byId.containsKey(id)) return cached.byId.get(id);
            expireIfNeeded();
            if (now < retryAfterFailure) return null;
            if (inFlight == null) {
                if (now < expires && now < nextMissRefresh) return null;
                if (workers.size() >= MAX_WORKERS) {
                    retryAfterFailure = now + REFRESH_INTERVAL;
                    return null;
                }
                Refresh starting = new Refresh(now);
                inFlight = starting;
                workers.add(starting.worker);
                try {
                    starting.worker.start();
                } catch (Throwable failure) {
                    workers.remove(starting.worker);
                    if (inFlight == starting) starting.complete(null, clock.millis());
                    throw failure;
                }
            }
            refresh = inFlight;
        }

        boolean ready;
        try {
            long wait = Math.min(TimeUnit.MILLISECONDS.toNanos(waitMillis), refresh.deadline.remaining());
            ready = refresh.done.await(wait, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        synchronized (this) {
            expireIfNeeded();
            return ready && !closed && clock.millis() < expires ? cached.byId.get(id) : null;
        }
    }

    // A caller can retire an overdue refresh even if its worker is still blocked in I/O.
    private void expireIfNeeded() {
        if (inFlight != null && inFlight.deadline.remaining() <= 0) {
            inFlight.complete(null, inFlight.deadline.endMillis);
        }
    }

    final class Deadline {
        final long endMillis;
        private final long endNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(fetchMillis);

        Deadline(long started) {
            endMillis = started + fetchMillis;
        }

        long remaining() {
            return Math.min(endNanos - System.nanoTime(), TimeUnit.MILLISECONDS.toNanos(endMillis - clock.millis()));
        }

        int timeout() throws IOException {
            long left = remaining();
            if (left <= 0 || Thread.currentThread().isInterrupted()) throw new IOException();
            return (int) Math.min(ioMillis, Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
        }
    }

    private final class Refresh implements Runnable {
        final CountDownLatch done = new CountDownLatch(1);
        final Thread worker = threads.newThread(this);
        final long started;
        final Deadline deadline;

        Refresh(long started) {
            this.started = started;
            deadline = new Deadline(started);
            worker.setName("push-key-fetch");
            worker.setDaemon(true);
            worker.setContextClassLoader(null);
        }

        @Override public void run() {
            Keys fresh = null;
            try {
                deadline.timeout();
                fresh = source.fetch(deadline);
            } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                // A source failure never extends or evicts previously cached keys.
            } finally {
                synchronized (GoogleSigningKeys.this) {
                    workers.remove(worker);
                    if (inFlight == this) {
                        if (deadline.remaining() <= 0) complete(null, deadline.endMillis);
                        else complete(fresh, clock.millis());
                    }
                }
            }
        }

        // Called under the cache lock. Deadline failures are timed from the deadline, not discovery.
        void complete(Keys fresh, long at) {
            if (fresh == null || fresh.byId.isEmpty() || started + TimeUnit.SECONDS.toMillis(fresh.lifetime) <= at) {
                retryAfterFailure = at + REFRESH_INTERVAL;
            } else {
                cached = fresh;
                expires = started + TimeUnit.SECONDS.toMillis(fresh.lifetime);
                nextMissRefresh = at + REFRESH_INTERVAL;
            }
            inFlight = null;
            done.countDown();
        }
    }

    static Keys fetch(Deadline deadline) throws IOException, GeneralSecurityException {
        HttpURLConnection connection = (HttpURLConnection)
                new URL("https://www.googleapis.com/oauth2/v3/certs").openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        try {
            connection.setConnectTimeout(deadline.timeout());
            connection.setReadTimeout(deadline.timeout());
            if (connection.getResponseCode() != 200) throw new IOException();
            deadline.timeout();
            try (InputStream body = connection.getInputStream()) {
                return read(body, connection.getHeaderField("Cache-Control"), connection.getHeaderFieldInt("Age", 0), deadline);
            }
        } finally {
            connection.disconnect();
        }
    }

    static Keys read(InputStream body, String cacheControl, int age, Deadline deadline)
            throws IOException, GeneralSecurityException {
        Matcher maxAge = MAX_AGE.matcher(cacheControl == null ? "" : cacheControl);
        if (!maxAge.find()) throw new IOException();
        Keys keys = new Keys(Math.min(86400, Long.parseLong(maxAge.group(1)) - Math.max(0, age)));
        byte[] bytes = new byte[MAX_RESPONSE_BYTES + 1];
        int length = 0;
        while (length <= MAX_RESPONSE_BYTES) {
            deadline.timeout();
            int count = body.read(bytes, length, bytes.length - length);
            if (count < 0) break;
            length += count;
        }
        if (length > MAX_RESPONSE_BYTES) throw new IOException();
        deadline.timeout();
        JsonNode entries = WorkerToken.JSON.readTree(bytes, 0, length).path("keys");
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
