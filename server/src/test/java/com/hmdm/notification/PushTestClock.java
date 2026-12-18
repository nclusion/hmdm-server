package com.hmdm.notification;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

final class PushTestClock extends Clock {
    static final BigDecimal DEADLINE = BigDecimal.TEN;
    private Instant time = Instant.ofEpochSecond(9);

    void atDeadline() {
        time = Instant.ofEpochSecond(10);
    }

    void afterDeadline() {
        time = Instant.ofEpochSecond(10, 1);
    }

    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
    @Override public Instant instant() { return time; }
}
