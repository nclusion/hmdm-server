package com.hmdm.push;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdm.notification.PushLog;
import com.hmdm.rest.json.PushRequest;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.Consumes;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.MultivaluedMap;
import javax.ws.rs.ext.MessageBodyReader;
import javax.ws.rs.ext.Provider;
import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Iterator;

/** Inspect JSON types and duplicates before the ordinary DTO binding can coerce or discard them. */
@Provider
@Consumes(MediaType.APPLICATION_JSON)
public final class WorkerPushReader implements MessageBodyReader<PushRequest> {
    public static final class Validated extends PushRequest {
        private final Instant deadline;

        private Validated(Instant deadline) {
            this.deadline = deadline;
        }

        public Instant getDeadline() {
            return deadline;
        }
    }

    @Override
    public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType media) {
        return type == PushRequest.class && PushWorkerFilter.isAuthenticatedWorker();
    }

    @Override
    public PushRequest readFrom(Class<PushRequest> type, Type generic, Annotation[] annotations, MediaType media,
                                MultivaluedMap<String, String> headers, InputStream stream) {
        String id = null;
        PushLog.Code error = PushLog.Code.INVALID_TARGET;
        try {
            JsonNode body = WorkerToken.JSON.readTree(stream);
            id = body.path("correlationId").textValue();
            JsonNode devices = body.path("deviceNumbers");
            String number = devices.path(0).textValue();
            String payload = body.path("payload").textValue();
            if ("broadcast".equals(body.path("messageType").textValue())
                    && !body.hasNonNull("broadcast") && !body.hasNonNull("groups")
                    && devices.isArray() && devices.size() == 1 && number != null && !number.trim().isEmpty()
                    && payload != null && validPayload(WorkerToken.JSON.readTree(payload))) {
                error = PushLog.Code.INVALID_DEADLINE;
                String value = body.path("deadline").textValue();
                if (value == null) throw new IllegalArgumentException();
                OffsetDateTime deadline = OffsetDateTime.parse(value);
                if (!ZoneOffset.UTC.equals(deadline.getOffset())) throw new IllegalArgumentException();
                PushRequest request = new Validated(deadline.toInstant());
                request.setCorrelationId(id);
                request.setMessageType("broadcast");
                request.setDeviceNumbers(Collections.singletonList(number));
                request.setPayload(payload);
                return request;
            }
        } catch (IOException | RuntimeException ignored) {
            // Never return a Jackson exception or its source excerpt to the caller.
        }
        PushLog.failed(id, PushLog.Stage.API, null, error);
        throw new BadRequestException();
    }

    private boolean validPayload(JsonNode payload) {
        if (!payload.isObject() || !PushWorkerFilter.currentPolicy().approves(payload.path("pkg").textValue())) {
            return false;
        }
        Iterator<String> fields = payload.fieldNames();
        while (fields.hasNext()) {
            String name = fields.next();
            if (!"pkg".equals(name) && "pkg".equalsIgnoreCase(name.trim())) return false;
        }
        if (payload.has("action") && !"com.nclusion.launcher.action.APP_PUSH".equals(payload.get("action").textValue())) {
            return false;
        }
        if (payload.has("extra")) {
            JsonNode extra = payload.get("extra");
            if (!extra.isObject()) return false;
            for (JsonNode value : extra) {
                if (!value.isTextual() && !value.isBoolean() && !(value.isNumber() && Double.isFinite(value.doubleValue()))) {
                    return false;
                }
            }
        }
        return true;
    }
}
