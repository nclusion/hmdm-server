package com.hmdm.push;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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

    private byte[] document() {
        RSAPublicKey key = (RSAPublicKey) KEY.getPublic();
        String json = "{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\"" + id
                + "\",\"n\":\"" + encode(key.getModulus().toByteArray())
                + "\",\"e\":\"" + encode(key.getPublicExponent().toByteArray()) + "\"}]}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private GoogleSigningKeys keys(int age) {
        return new GoogleSigningKeys(clock, deadline -> {
            requests++;
            if (id == null) throw new IOException("synthetic-network-error");
            return GoogleSigningKeys.read(new ByteArrayInputStream(document()),
                    "public, max-age=120, must-revalidate", age, deadline);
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

    @Test
    public void emptyResultPreservesFreshKeysAndStartsBackoff() {
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, deadline -> {
            GoogleSigningKeys.Keys result = new GoogleSigningKeys.Keys(120);
            if (++requests != 2) result.byId.put(id, KEY.getPublic());
            return result;
        });
        assertTrue(KEY.getPublic().equals(keys.get(id)));
        now += 119;
        assertTrue(keys.get("unknown") == null);
        assertTrue(KEY.getPublic().equals(keys.get(id)));
        now++;
        assertTrue(keys.get(id) == null);
        assertEquals(2, requests);
        now += 59;
        assertTrue(KEY.getPublic().equals(keys.get(id)));
        assertEquals(3, requests);
    }

    private static Object field(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void refusedStartsReleaseWaitersAndLeaveCapacityForRecovery() throws Exception {
        IllegalThreadStateException refused = new IllegalThreadStateException();
        Error exhausted = new Error();
        AtomicInteger starts = new AtomicInteger();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        AtomicReference<Future<Boolean>> waiter = new AtomicReference<>();
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, deadline -> {
            requests++;
            GoogleSigningKeys.Keys result = new GoogleSigningKeys.Keys(120);
            result.byId.put(id, KEY.getPublic());
            return result;
        }, 3000, 4000, 2000, task -> new Thread(task) {
            @Override public void start() {
                assertEquals("push-key-fetch", getName());
                assertTrue(isDaemon());
                assertNull(getContextClassLoader());
                int attempt = starts.incrementAndGet();
                if (attempt > 2) {
                    super.start();
                    return;
                }
                // Other lookups cannot acquire the monitor during start. Wait directly on this refresh.
                CountDownLatch done = (CountDownLatch) field(task, "done");
                CountDownLatch waiting = new CountDownLatch(1);
                waiter.set(pool.submit(() -> {
                    waiting.countDown();
                    return done.await(2, TimeUnit.SECONDS);
                }));
                try {
                    assertTrue(waiting.await(1, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                now++; // Backoff starts at refusal, one second after the start attempt.
                if (attempt == 1) throw refused;
                throw exhausted;
            }
        });
        try {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    keys.get(id);
                    fail("Refused start returned normally");
                } catch (Throwable failure) {
                    assertSame(attempt == 1 ? refused : exhausted, failure);
                }
                assertEquals(0, ((Set<?>) field(keys, "workers")).size());
                assertTrue(waiter.get().get(1, TimeUnit.SECONDS));
                now += 59;
                assertNull(keys.get(id));
                assertEquals(attempt, starts.get());
                assertEquals(0, requests);
                now++;
            }
            assertTrue(KEY.getPublic().equals(keys.get(id)));
            assertEquals(3, starts.get());
            assertEquals(1, requests);
        } finally {
            pool.shutdownNow();
        }
    }

    private static class PausedSource implements GoogleSigningKeys.Source {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        Thread fetcher;

        @Override public GoogleSigningKeys.Keys fetch(GoogleSigningKeys.Deadline deadline) throws IOException {
            if (calls.incrementAndGet() == 2) {
                fetcher = Thread.currentThread();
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
        AtomicInteger interrupts = new AtomicInteger();
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, source, 3000, 4000, 2000, task -> new Thread(task) {
            @Override public void interrupt() {
                interrupts.incrementAndGet();
                super.interrupt();
            }
        });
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
            now += 4;
            assertFalse(verifier.valid(token, AUDIENCE, SUBJECT));
            source.release.countDown();
            source.fetcher.join(1000);
            assertEquals(0, interrupts.get());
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

    // Simulate a transport that continues to read after an interrupt. Only the test can release it.
    private static class StuckSource implements GoogleSigningKeys.Source {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch[] started;
        final CountDownLatch[] releases;
        final Thread[] workers;

        StuckSource(int count) {
            started = new CountDownLatch[count];
            releases = new CountDownLatch[count];
            workers = new Thread[count];
            for (int i = 0; i < count; i++) {
                started[i] = new CountDownLatch(1);
                releases[i] = new CountDownLatch(1);
            }
        }

        @Override public GoogleSigningKeys.Keys fetch(GoogleSigningKeys.Deadline deadline) throws IOException {
            int index = calls.getAndIncrement();
            GoogleSigningKeys.Keys result = new GoogleSigningKeys.Keys(120);
            if (index < releases.length) {
                workers[index] = Thread.currentThread();
                started[index].countDown();
                long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                for (;;) {
                    try {
                        if (!releases[index].await(limit - System.nanoTime(), TimeUnit.NANOSECONDS)) throw new IOException();
                        break;
                    } catch (InterruptedException ignored) {
                        // The fetch is still alive after cancellation.
                    }
                }
                result.byId.put("late", KEY.getPublic());
            } else {
                result.byId.put("current", KEY.getPublic());
            }
            return result;
        }

        void release(int index) throws InterruptedException {
            releases[index].countDown();
            workers[index].join(1000);
            assertFalse(workers[index].isAlive());
        }

        void releaseAll() {
            for (CountDownLatch latch : releases) latch.countDown();
        }
    }

    @Test
    public void timedOutFetchCannotBlockRecoveryOrReplaceNewerKeys() throws Exception {
        StuckSource source = new StuckSource(1);
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, source, 100, 4000, 100);
        try {
            assertTrue(keys.get("current") == null);
            assertTrue(source.started[0].await(1, TimeUnit.SECONDS));
            now += 63;
            assertTrue(keys.get("current") == null);
            assertEquals(1, source.calls.get());
            now++;
            assertTrue(KEY.getPublic().equals(keys.get("current")));
            assertTrue(source.workers[0].isAlive());
            source.release(0);
            assertTrue(KEY.getPublic().equals(keys.get("current")));
            assertTrue(keys.get("late") == null);
            assertEquals(2, source.calls.get());
        } finally {
            source.releaseAll();
        }
    }

    @Test
    public void twoStuckFetchesLimitThreadsAndRefusalStartsBackoff() throws Exception {
        StuckSource source = new StuckSource(2);
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, source, 100, 4000, 100);
        try {
            assertTrue(keys.get("current") == null);
            assertTrue(source.started[0].await(1, TimeUnit.SECONDS));
            now += 64;
            assertTrue(keys.get("current") == null);
            assertTrue(source.started[1].await(1, TimeUnit.SECONDS));
            now += 64;
            assertTrue(keys.get("current") == null);
            assertEquals(2, source.calls.get());
            source.release(0);
            now += 59;
            assertTrue(keys.get("current") == null);
            assertTrue(keys.get("late") == null);
            assertEquals(2, source.calls.get());
            now++;
            assertTrue(KEY.getPublic().equals(keys.get("current")));
            assertEquals(3, source.calls.get());
            source.release(1);
            assertTrue(KEY.getPublic().equals(keys.get("current")));
        } finally {
            source.releaseAll();
        }
    }

    @Test
    public void readingStopsAtDeadlineBetweenSmallChunks() throws Exception {
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        InputStream trickle = new ByteArrayInputStream(document()) {
            @Override public int read(byte[] bytes, int offset, int length) {
                // Each piece takes one simulated second, shorter than the two-second read timeout.
                now++;
                reads.incrementAndGet();
                return super.read(bytes, offset, Math.min(8, length));
            }
        };
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, deadline -> {
            worker.set(Thread.currentThread());
            return GoogleSigningKeys.read(trickle, "max-age=120", 0, deadline);
        });
        assertTrue(keys.get(id) == null);
        worker.get().join(1000);
        assertFalse(worker.get().isAlive());
        assertEquals(4, reads.get());
    }

    @Test
    public void responseSizeIsBoundedBeforeParsing() {
        byte[] json = document();
        byte[] padded = java.util.Arrays.copyOf(json, 65537);
        java.util.Arrays.fill(padded, json.length, padded.length, (byte) ' ');
        for (int size : new int[]{65536, 65537}) {
            GoogleSigningKeys keys = new GoogleSigningKeys(clock, deadline ->
                    GoogleSigningKeys.read(new ByteArrayInputStream(padded, 0, size), "max-age=120", 0, deadline));
            assertEquals(size == 65536, keys.get(id) != null);
        }
    }

    @Test
    public void destroyInterruptsFetchAndPermanentlyClosesCache() throws Exception {
        PausedSource source = new PausedSource();
        GoogleSigningKeys keys = new GoogleSigningKeys(clock, source);
        PushWorkerFilter filter = new PushWorkerFilter(null, null, keys);
        assertTrue(KEY.getPublic().equals(keys.get("synthetic-key")));
        now += 60;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> miss = pool.submit(() -> keys.get("unknown") == null);
            assertTrue(source.started.await(2, TimeUnit.SECONDS));
            pool.submit(filter::destroy).get(1, TimeUnit.SECONDS);
            assertTrue(miss.get(1, TimeUnit.SECONDS));
            assertTrue(source.interrupted.await(1, TimeUnit.SECONDS));
            source.fetcher.join(1000);
            assertFalse(source.fetcher.isAlive());
            assertTrue(keys.get("synthetic-key") == null);
            now += 240;
            assertTrue(keys.get("synthetic-key") == null);
            assertEquals(2, source.calls.get());
        } finally {
            source.release.countDown();
            pool.shutdownNow();
        }
    }
}
