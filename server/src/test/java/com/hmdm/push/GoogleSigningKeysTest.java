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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.hmdm.push.WorkerTokenTest.*;
import static org.junit.Assert.*;

public class GoogleSigningKeysTest {
    private volatile long now = NOW;
    private int requests;
    private String id = "first";
    private final Clock clock = new Clock() {
        public Instant instant() { return Instant.ofEpochSecond(now); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
    };

    private GoogleSigningKeys keys(int age) {
        RSAPublicKey key = (RSAPublicKey) KEY.getPublic();
        return new GoogleSigningKeys(clock, onTimeout -> {
            requests++;
            if (id == null) throw new IOException("synthetic-network-error");
            String json = "{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\"" + id
                    + "\",\"n\":\"" + encode(key.getModulus().toByteArray())
                    + "\",\"e\":\"" + encode(key.getPublicExponent().toByteArray()) + "\"}]}";
            return GoogleSigningKeys.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                    "public, max-age=120, must-revalidate", age);
        });
    }

    @Test
    public void refreshesOnRotationThrottlesMissesAndNeverUsesExpiredKeys() {
        RSAPublicKey key = (RSAPublicKey) KEY.getPublic();
        GoogleSigningKeys keys = keys(10);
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

    @Test
    public void healthyShortLivedKeysAreAvailableAtEveryExpiry() throws Exception {
        id = "synthetic-key";
        GoogleSigningKeys keys = keys(110);
        WorkerToken verifier = new WorkerToken(clock, keys::get);
        String token = sign(claims());
        for (int second : new int[]{0, 10, 59, 60}) {
            now = NOW + second;
            assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        }
        assertEquals(3, requests);
    }

    @Test
    public void arbitraryMissesCannotDisruptAValidTokenOrForceContinuousRefresh() throws Exception {
        id = "synthetic-key";
        GoogleSigningKeys keys = keys(0);
        WorkerToken verifier = new WorkerToken(clock, keys::get);
        String token = sign(claims());
        assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        for (int second = 0; second < 120; second++) {
            now = NOW + second;
            assertTrue(keys.get("unknown-" + second) == null);
            assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
            assertEquals(1 + second / 60, requests);
        }
    }

    @Test
    public void concurrentRequestsAtExpiryShareOneRefresh() throws Exception {
        GoogleSigningKeys keys = keys(110);
        assertTrue(KEY.getPublic().equals(keys.get(id)));
        now += 10;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 32; i++) {
                results.add(pool.submit(() -> {
                    assertTrue(start.await(2, TimeUnit.SECONDS));
                    return KEY.getPublic().equals(keys.get(id));
                }));
            }
            start.countDown();
            for (Future<Boolean> result : results) assertTrue(result.get(5, TimeUnit.SECONDS));
            assertEquals(2, requests);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void failedEarlyRefreshBlocksEvenExpiryUntilTheMinuteEnds() throws Exception {
        id = "synthetic-key";
        GoogleSigningKeys keys = keys(0);
        WorkerToken verifier = new WorkerToken(clock, keys::get);
        String token = sign(claims());
        assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        now += 119;
        id = null;
        assertTrue(keys.get("unknown") == null);
        id = "synthetic-key";
        assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        now = NOW + 120;
        assertFalse(verifier.valid(token, AUDIENCE, SUBJECT));
        now = NOW + 178;
        assertFalse(verifier.valid(token, AUDIENCE, SUBJECT));
        assertEquals(2, requests);
        now++;
        assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        assertEquals(3, requests);
    }

    private static class PausedSource implements GoogleSigningKeys.Source {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        final CountDownLatch disconnected = new CountDownLatch(1);
        Thread fetcher;

        @Override public GoogleSigningKeys.Keys fetch(Consumer<Runnable> onTimeout) throws IOException {
            if (calls.incrementAndGet() == 2) {
                fetcher = Thread.currentThread();
                onTimeout.accept(disconnected::countDown);
                started.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IOException();
                } catch (InterruptedException stop) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                    // A late result must not be published even if the source returns normally.
                }
            }
            GoogleSigningKeys.Keys keys = new GoogleSigningKeys.Keys(120);
            keys.byId.put("synthetic-key", KEY.getPublic());
            return keys;
        }
    }

    @Test
    public void freshKeysStayAvailableDuringAnEarlyRefresh() throws Exception {
        PausedSource source = new PausedSource();
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, source);
        WorkerToken verifier = new WorkerToken(clock, keys::get);
        String token = sign(claims());
        assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        now += 60;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> miss = pool.submit(() -> keys.get("unknown") == null);
            assertTrue(source.started.await(2, TimeUnit.SECONDS));
            Future<Boolean> hit = pool.submit(() -> verifier.valid(token, AUDIENCE, SUBJECT));
            assertTrue(hit.get(1, TimeUnit.SECONDS));
            Future<Boolean> interrupted = pool.submit(() -> {
                Thread.currentThread().interrupt();
                return keys.get("another") == null && Thread.currentThread().isInterrupted();
            });
            assertTrue(interrupted.get(1, TimeUnit.SECONDS));
            assertFalse(miss.isDone());
            source.release.countDown();
            assertTrue(miss.get(2, TimeUnit.SECONDS));
            assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
            assertEquals(2, source.calls.get());
        } finally {
            source.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void stalledFetchHasOneDeadlineAndCannotReviveExpiredKeys() throws Exception {
        PausedSource source = new PausedSource();
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, source);
        WorkerToken verifier = new WorkerToken(clock, keys::get);
        String token = sign(claims());
        assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
        now += 120;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> verifier.valid(token, AUDIENCE, SUBJECT));
            assertTrue(source.started.await(2, TimeUnit.SECONDS));
            Future<Boolean> second = pool.submit(() -> verifier.valid(token, AUDIENCE, SUBJECT));
            assertFalse(first.get(3500, TimeUnit.MILLISECONDS));
            assertFalse(second.get(500, TimeUnit.MILLISECONDS));
            assertEquals(2, source.calls.get());
            assertTrue(source.interrupted.await(2, TimeUnit.SECONDS));
            assertTrue(source.disconnected.await(1, TimeUnit.SECONDS));
            source.fetcher.join(1000);
            assertFalse(source.fetcher.isAlive());
            now += 59;
            assertFalse(verifier.valid(token, AUDIENCE, SUBJECT));
            assertEquals(2, source.calls.get());
            now++;
            assertTrue(verifier.valid(token, AUDIENCE, SUBJECT));
            assertEquals(3, source.calls.get());
        } finally {
            source.release.countDown();
            pool.shutdownNow();
        }
    }
}
