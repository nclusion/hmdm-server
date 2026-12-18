/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.rest.resource;

import com.hmdm.notification.PushExpiry;
import com.hmdm.notification.PushLog;
import com.hmdm.notification.PushLog.Code;
import com.hmdm.notification.PushLog.Outcome;
import com.hmdm.notification.PushLog.Stage;
import com.hmdm.notification.PushService;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.GroupDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.persistence.domain.Group;
import com.hmdm.push.PushWorkerFilter;
import com.hmdm.push.WorkerPushReader;
import com.hmdm.rest.json.PushRequest;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.Authorization;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.ws.rs.*;
import javax.ws.rs.core.MediaType;
import java.math.BigDecimal;
import java.util.LinkedList;
import java.util.List;

/**
 * <p>A resource providing interface to send Push messages.</p>
 *
 * @author isv
 */
@Api(tags = {"Push API"})
@Path("/private/push")
@Singleton
public class PushApiResource {

    /**
     * <p>An interface to notification services.</p>
     */
    private PushService pushService;

    private DeviceDAO deviceDAO;

    private GroupDAO groupDAO;
    private PushExpiry expiry;

    public PushApiResource() {
    }

    /**
     * <p>Constructs new <code>PushApiResource</code> instance. This implementation does nothing.</p>
     */
    @Inject
    public PushApiResource(PushService pushService, DeviceDAO deviceDAO, GroupDAO groupDAO, PushExpiry expiry) {
        this.expiry = expiry;
        this.pushService = pushService;
        this.deviceDAO = deviceDAO;
        this.groupDAO = groupDAO;
    }

    private DeviceSearchRequest initDsr() {
        DeviceSearchRequest dsr = new DeviceSearchRequest();
        dsr.setPageSize(1000000); // No page limitations
        dsr.setCustomerId(SecurityContext.get().getCurrentCustomerId().get());
        dsr.setUserId(SecurityContext.get().getCurrentUser().get().getId());
        return dsr;
    }

    private void createPushMessages(DeviceSearchRequest dsr, String messageType, String payload, List<PushMessage> messages) {
        List<Device> devices = deviceDAO.getAllDevices(dsr).getItems();
        for (Device device : devices) {
            PushMessage pushMessage = new PushMessage(messageType, payload, device.getId());
            messages.add(pushMessage);
        }
    }

    /**
     * <p>Sends a Push message to devices.</p>
     *
     * @param pushRequest A command to send a Push message.
     * @return a response to client.
     */
    // =================================================================================================================
    @ApiOperation(
            value = "Send a Push message",
            notes = "Sends a Push message to specified devices.",
            authorizations = {@Authorization("Bearer Token")}
    )
    @POST
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response sendPush(PushRequest pushRequest) {
        String id = PushLog.correlationId(pushRequest == null ? null : pushRequest.getCorrelationId());
        if (PushWorkerFilter.isAuthenticatedWorker()) {
            return sendWorkerPush(pushRequest, id);
        }
        try {
            if (!SecurityContext.get().hasPermission("push_api")) {
                PushLog.failed(id, Stage.API, null, Code.FORBIDDEN);
                return Response.PERMISSION_DENIED();
            }
            List<PushMessage> messages = resolveTargets(pushRequest, id);
            if (messages.isEmpty()) {
                PushLog.skipped(id, Stage.API, 0, Code.NO_TARGETS);
            } else {
                for (PushMessage message : messages) {
                    message.setCorrelationId(id);
                    pushService.send(message);
                }
                PushLog.info(id, Stage.API, messages.size(), Outcome.SUBMITTED);
            }
            return Response.OK();
        } catch (Exception e) {
            throw PushLog.failure(id, Stage.API, null, Code.SEND_FAILED);
        }
    }

    private Response sendWorkerPush(PushRequest request, String id) {
        // Fail closed if a different entity provider ever binds this request.
        if (!(request instanceof WorkerPushReader.Validated)) {
            PushLog.failed(id, Stage.API, null, Code.INVALID_TARGET);
            throw new BadRequestException();
        }
        BigDecimal deadline = PushExpiry.epochSeconds(((WorkerPushReader.Validated) request).getDeadline());
        requireFresh(deadline, id);
        Device device;
        try {
            device = deviceDAO.getDeviceByNumber(request.getDeviceNumbers().get(0));
        } catch (com.hmdm.security.SecurityException denied) {
            device = null;
        } catch (RuntimeException failure) {
            PushLog.failed(id, Stage.API, null, Code.LOOKUP_FAILED);
            throw new InternalServerErrorException();
        }
        if (device == null) {
            PushLog.failed(id, Stage.API, null, Code.DEVICE_NOT_FOUND);
            throw new BadRequestException();
        }
        requireFresh(deadline, id);
        try {
            PushMessage message = new PushMessage("broadcast", request.getPayload(), device.getId());
            message.setCorrelationId(id);
            message.setDeadline(deadline);
            pushService.send(message);
            PushLog.info(id, Stage.API, 1, Outcome.SUBMITTED);
            return Response.OK();
        } catch (Exception failure) {
            PushLog.failed(id, Stage.API, null, Code.SEND_FAILED);
            throw new InternalServerErrorException();
        }
    }

    private void requireFresh(BigDecimal deadline, String id) {
        if (expiry.skip(deadline, id, Stage.API)) {
            throw new BadRequestException(javax.ws.rs.core.Response.status(400)
                    .type(MediaType.APPLICATION_JSON).entity("{\"errorCode\":\"EXPIRED\"}").build());
        }
    }

    private List<PushMessage> resolveTargets(PushRequest pushRequest, String id) {
        List<PushMessage> messages = new LinkedList<>();
        if (pushRequest.getBroadcast() != null && pushRequest.getBroadcast()) {
            // send to all devices, ignoring groups and devices
            DeviceSearchRequest dsr = initDsr();
            createPushMessages(dsr, pushRequest.getMessageType(), pushRequest.getPayload(), messages);
        } else {
            if (pushRequest.getGroups() != null) {
                for (String groupName : pushRequest.getGroups()) {
                    Group group = groupDAO.getGroupByName(groupName);
                    if (group != null) {
                        DeviceSearchRequest dsr = initDsr();
                        dsr.setGroupId(group.getId());
                        createPushMessages(dsr, pushRequest.getMessageType(), pushRequest.getPayload(), messages);
                    } else {
                        PushLog.skipped(id, Stage.API, null, Code.GROUP_NOT_FOUND);
                    }
                }
            }
            if (pushRequest.getDeviceNumbers() != null) {
                for (String deviceNumber : pushRequest.getDeviceNumbers()) {
                    Device device = deviceDAO.getDeviceByNumber(deviceNumber);
                    if (device != null) {
                        PushMessage pushMessage = new PushMessage(pushRequest.getMessageType(),
                                pushRequest.getPayload(), device.getId());
                        messages.add(pushMessage);
                    } else {
                        PushLog.skipped(id, Stage.API, null, Code.DEVICE_NOT_FOUND);
                    }
                }
            }
        }
        return messages;
    }
}
