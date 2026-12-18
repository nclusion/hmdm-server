package com.hmdm.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.regex.Pattern;

/** The same allowlist applies to every message type, including unknown ones. */
public final class PushLog {
    private static final Pattern UUID_V4 = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);

    private static final Logger LOG = LoggerFactory.getLogger(PushLog.class);

    public enum Stage {
        API("HTTP"), QUEUE("POLLING"), POLL("POLLING"), LONG_POLL("LONG_POLLING"),
        BROKER("MQTT"), PUBLISH("MQTT"), DELAYED_PUBLISH("MQTT"),
        ADMIN("HTTP"), TEXT("HTTP"), SCHEDULE("INTERNAL"), SETTINGS("INTERNAL"), HISTORY("HTTP"), PURGE("INTERNAL");

        private final String transport;

        Stage(String transport) {
            this.transport = transport;
        }
    }

    public enum Outcome { SUBMITTED, RETURNED, WRITTEN, REQUEUED, STARTED, EXTERNAL, DISABLED, PUBLISHED, QUEUED, PURGED }

    public enum Code {
        INVALID_TOKEN, WORKER_DISABLED, FORBIDDEN, GROUP_NOT_FOUND, DEVICE_NOT_FOUND, NO_TARGETS, SEND_FAILED, LOOKUP_FAILED,
        INVALID_PATH, INVALID_SIGNATURE, MISSING_SIGNATURE, ASYNC_FAILED, WRITE_FAILED, REQUEUE_FAILED,
        CONNECT_FAILED, UNAVAILABLE, PUBLISH_FAILED, INTERRUPTED, INVALID_CONFIGURATION,
        INVALID_TARGET, INVALID_DEADLINE, EXPIRED, SCHEDULE_FAILED, HISTORY_FAILED, PURGE_FAILED, TRANSACTION_FAILED
    }

    private PushLog() {}

    /** Authentication precedes body parsing and has no request correlation ID. */
    public static void rejected(Code code) {
        LOG.info("stage=AUTH transport=HTTP outcome=REJECTED errorCode={}", code);
    }

    public static void workerAccessChanged(boolean enabled) {
        LOG.info("stage=WORKER_ACCESS outcome={}", enabled ? "RESTORED" : "DENIED");
    }

    public static void info(String id, Stage stage, Integer targets, Outcome outcome) {
        LOG.info("{} outcome={}", metadata(id, stage, targets), outcome);
    }

    public static void skipped(String id, Stage stage, Integer targets, Code code) {
        LOG.warn("{} outcome=SKIPPED errorCode={}", metadata(id, stage, targets), code);
    }

    public static void failed(String id, Stage stage, Integer targets, Code code) {
        LOG.error("{} outcome=FAILED errorCode={}", metadata(id, stage, targets), code);
    }

    // Keep the original failure boundary without giving upstream loggers a raw cause or stack.
    public static Failure failure(String id, Stage stage, Integer targets, Code code) {
        String event = metadata(id, stage, targets) + " outcome=FAILED errorCode=" + code;
        LOG.error(event);
        return new Failure(event, code);
    }

    public static final class Failure extends RuntimeException {
        public final Code code;

        private Failure(String event, Code code) {
            super(event, null, false, false);
            this.code = code;
        }
    }

    private static String metadata(String id, Stage stage, Integer targets) {
        return "correlationId=" + correlationId(id) + " stage=" + stage + " transport=" + stage.transport
                + (targets == null ? "" : " targetCount=" + targets);
    }

    /** Accept only canonical random UUIDs. Never echo invalid input, even on rejection paths. */
    public static String correlationId(String candidate) {
        return candidate != null && UUID_V4.matcher(candidate).matches()
                ? candidate : UUID.randomUUID().toString();
    }
}
