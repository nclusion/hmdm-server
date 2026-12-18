package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Guice;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.GroupDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.persistence.domain.Group;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.rest.json.PushRequest;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.PushApiResource;
import com.hmdm.security.SecurityContext;
import org.apache.log4j.Level;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.jackson.JacksonFeature;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class PushApiLoggingTest extends PushLogCapture {
    @Test
    public void apiCorrelatesAuthorizationLookupFanOutAndFailure() throws Exception {
        List<PushMessage> sent = new ArrayList<>();
        PushService service = new PushService(null, null, null, null) {
            @Override public int send(PushMessage message) {
                sent.add(message);
                return 0;
            }
        };
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 0) {
            @Override public PaginatedData<Device> getAllDevices(DeviceSearchRequest request) {
                return new PaginatedData<>(Collections.singletonList(device()), 1);
            }
            @Override public Device getDeviceByNumber(String number) {
                if ("synthetic-failure".equals(number)) {
                    throw new IllegalStateException(CONTENT);
                }
                return DEVICE.equals(number) ? device() : null;
            }
        };
        GroupDAO groups = new GroupDAO(null) {
            @Override public Group getGroupByName(String name) {
                Group group = new Group();
                group.setId(234567);
                return "synthetic-known".equals(name) ? group : null;
            }
        };
        PushApiResource api = new PushApiResource(service, devices, groups, new PushExpiry());
        PushRequest request = new ObjectMapper().readValue("{\"correlationId\":\"" + ID + "\"}", PushRequest.class);
        request.setMessageType("synthetic-type");
        request.setPayload(CONTENT);
        request.setGroups(Collections.singletonList("synthetic-group"));
        request.setDeviceNumbers(Arrays.asList(DEVICE, "synthetic-missing", DEVICE));
        SecurityContext.init(1);
        api.sendPush(request);
        assertTrue(sent.isEmpty());
        expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=FORBIDDEN");
        asAdmin();
        assertEquals(Response.ResponseStatus.OK, api.sendPush(request).getStatus());
        assertEquals(2, sent.size());
        for (PushMessage message : sent) {
            assertEquals(CONTENT, message.getPayload());
            assertEquals(ID, message.getCorrelationId());
        }
        expect(Level.INFO, ID + " stage=API transport=HTTP targetCount=2 outcome=SUBMITTED");
        expect(Level.WARN, "errorCode=GROUP_NOT_FOUND");
        expect(Level.WARN, "errorCode=DEVICE_NOT_FOUND");
        ObjectMapper mapper = new ObjectMapper();
        for (String value : Arrays.asList("{}", "[1]", "123", "true", "null", "\"synthetic-token\\n" + ID + "\"")) {
            PushRequest invalid = mapper.readValue("{\"correlationId\":" + value
                    + ",\"deviceNumbers\":[\"" + DEVICE + "\",\"" + DEVICE + "\"]}", PushRequest.class);
            sent.clear();
            assertEquals(Response.ResponseStatus.OK, api.sendPush(invalid).getStatus());
            assertEquals(2, sent.size());
            String fallback = sent.get(0).getCorrelationId();
            assertEquals(4, java.util.UUID.fromString(fallback).version());
            assertNotEquals(ID, fallback);
            assertEquals(fallback, sent.get(1).getCorrelationId());
            expect(Level.INFO, fallback + " stage=API");
        }
        sent.clear();
        request.setDeviceNumbers(null);
        api.sendPush(request);
        expect(Level.WARN, "targetCount=0 outcome=SKIPPED errorCode=NO_TARGETS");
        request.setGroups(Collections.singletonList("synthetic-known"));
        api.sendPush(request);
        assertEquals(ID, sent.get(0).getCorrelationId());
        request.setBroadcast(true);
        api.sendPush(request);
        assertEquals(ID, sent.get(1).getCorrelationId());
        request.setBroadcast(false);
        request.setDeviceNumbers(Collections.singletonList("synthetic-failure"));
        RuntimeException failure = assertThrows(RuntimeException.class, () -> api.sendPush(request));
        assertFalse(failure.toString().contains("synthetic"));
        assertNull(failure.getCause());
        expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=SEND_FAILED");
    }

    @Test
    public void oversizedCorrelationValuesFailHttpBindingBeforeDispatch() throws Exception {
        asAdmin();
        List<PushMessage> sent = new ArrayList<>();
        PushService service = new PushService(null, null, null, null) {
            @Override public int send(PushMessage message) {
                sent.add(message);
                return 1;
            }
        };
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 0) {
            @Override public Device getDeviceByNumber(String number) { return device(); }
        };
        ApplicationHandler handler = new ApplicationHandler(new ResourceConfig()
                .registerInstances(new PushApiResource(service, devices, null, new PushExpiry())).register(JacksonFeature.class));
        byte[] padding = new byte[20_000_001];
        Arrays.fill(padding, (byte) 'x');
        for (boolean nested : new boolean[]{false, true}) {
            String prefix = "{\"deviceNumbers\":[\"" + DEVICE + "\"],\"payload\":\"synthetic-body\","
                    + "\"correlationId\":" + (nested ? "{\"value\":" : "") + "\"synthetic-token";
            String suffix = nested ? "\"}}" : "\"}";
            ContainerRequest request = new ContainerRequest(URI.create("http://localhost/"),
                    URI.create("http://localhost/private/push"), "POST", null, new MapPropertiesDelegate());
            request.header("Content-Type", "application/json");
            request.setEntityStream(new SequenceInputStream(Collections.enumeration(Arrays.asList(
                    new ByteArrayInputStream(prefix.getBytes(StandardCharsets.UTF_8)),
                    new ByteArrayInputStream(padding),
                    new ByteArrayInputStream(suffix.getBytes(StandardCharsets.UTF_8))))));
            assertEquals(400, handler.apply(request, new ByteArrayOutputStream()).get().getStatus());
            assertTrue(sent.isEmpty());
        }
    }
}
