package com.hmdm.notification;

import com.hmdm.notification.persistence.domain.PushMessage;

import javax.inject.Singleton;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;

/** Exact epoch seconds, including fractional seconds, across memory and the database. */
@Singleton
public final class PushExpiry {
    private final Clock clock;

    public PushExpiry() {
        this(Clock.systemUTC());
    }

    PushExpiry(Clock clock) {
        this.clock = clock;
    }

    public static BigDecimal epochSeconds(Instant instant) {
        return BigDecimal.valueOf(instant.getEpochSecond()).add(BigDecimal.valueOf(instant.getNano(), 9));
    }

    public BigDecimal now() {
        return epochSeconds(clock.instant());
    }

    public boolean skip(PushMessage message, PushLog.Stage stage) {
        return message.getDeadline() != null && skip(message.getDeadline(), message.getCorrelationId(), stage);
    }

    public boolean skip(BigDecimal deadline, String id, PushLog.Stage stage) {
        if (deadline == null || deadline.compareTo(now()) > 0) return false;
        PushLog.skipped(id, stage, 1, PushLog.Code.EXPIRED);
        return true;
    }
}
