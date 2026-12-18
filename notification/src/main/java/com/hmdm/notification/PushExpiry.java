package com.hmdm.notification;

import com.hmdm.notification.persistence.domain.PushMessage;

import javax.inject.Singleton;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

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

    public boolean removeExpired(List<PushMessage> messages, PushLog.Stage stage) {
        return removeExpired(messages, message ->
                PushLog.skipped(message.getCorrelationId(), stage, 1, PushLog.Code.EXPIRED));
    }

    // Prepare first, then sample time once for the whole batch. If anything was
    // removed, the caller must rebuild and check again before handing it off.
    public boolean removeExpired(List<PushMessage> messages, Consumer<PushMessage> onSkip) {
        BigDecimal earliest = null;
        for (PushMessage message : messages) {
            BigDecimal deadline = message.getDeadline();
            if (deadline != null && (earliest == null || deadline.compareTo(earliest) < 0)) {
                earliest = deadline;
            }
        }
        if (earliest == null) return false;
        BigDecimal cutoff = now();
        if (earliest.compareTo(cutoff) > 0) return false;
        return messages.removeIf(message -> {
            BigDecimal deadline = message.getDeadline();
            if (deadline == null || deadline.compareTo(cutoff) > 0) return false;
            onSkip.accept(message);
            return true;
        });
    }
}
