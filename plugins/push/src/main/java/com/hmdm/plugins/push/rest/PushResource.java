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

package com.hmdm.plugins.push.rest;

import com.hmdm.notification.PushLog;
import com.hmdm.notification.PushLog.Code;
import com.hmdm.notification.PushLog.Outcome;
import com.hmdm.notification.PushLog.Stage;
import com.hmdm.notification.PushService;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.push.persistence.PushDAO;
import com.hmdm.plugins.push.persistence.PushScheduleDAO;
import com.hmdm.plugins.push.persistence.domain.PluginPushMessage;
import com.hmdm.plugins.push.persistence.domain.PluginPushSchedule;
import com.hmdm.plugins.push.rest.json.PushMessageFilter;
import com.hmdm.plugins.push.rest.json.PushScheduleFilter;
import com.hmdm.plugins.push.rest.json.PushSendRequest;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.Authorization;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.ws.rs.*;
import javax.ws.rs.core.MediaType;
import java.util.LinkedList;
import java.util.List;

/**
 * <p>A resource to be used for managing the <code>Push</code> plugin data for customer account associated
 * with current user.</p>
 *
 * @author isv
 */
@Singleton
@Path("/plugins/push")
@Api(tags = {"Push messaging plugin"})
public class PushResource {

    /**
     * <p>An interface to push message records persistence.</p>
     */
    private PushDAO pushDAO;

    /**
     * <p>An interface to scheduled task records persistence.</p>
     */
    private PushScheduleDAO pushScheduleDAO;

    /**
     * <p>An interface to persistence without security checks.</p>
     */
    private UnsecureDAO unsecureDAO;

    /**
     * <p>An interface to device records persistence.</p>
     */
    private DeviceDAO deviceDAO;

    /**
     * <p>An interface to notification services.</p>
     */
    private PushService pushService;

    private PluginStatusCache pluginStatusCache;

    /**
     * <p>A constructor required by swagger.</p>
     */
    public PushResource() {
    }

    /**
     * <p>Constructs new <code>PushResource</code> instance. This implementation does nothing.</p>
     */
    @Inject
    public PushResource(PushDAO pushDAO,
                             PushScheduleDAO pushScheduleDAO,
                             UnsecureDAO unsecureDAO,
                             DeviceDAO deviceDAO,
                             PushService pushService,
                             PluginStatusCache pluginStatusCache) {
        this.pushDAO = pushDAO;
        this.pushScheduleDAO = pushScheduleDAO;
        this.unsecureDAO = unsecureDAO;
        this.deviceDAO = deviceDAO;
        this.pushService = pushService;
        this.pluginStatusCache = pluginStatusCache;
    }

    // =================================================================================================================

    /**
     * <p>Gets the list of push message records matching the specified filter.</p>
     *
     * @param filter a filter to be used for filtering the records.
     * @return a response with list of device log records matching the specified filter.
     */
    @ApiOperation(
            value = "Search Push messages",
            notes = "Gets the list of message records matching the specified filter",
            response = PaginatedData.class,
            authorizations = {@Authorization("Bearer Token")}
    )
    @POST
    @Path("/private/search")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getMessages(PushMessageFilter filter) {
        try {
            List<PluginPushMessage> records = this.pushDAO.findAll(filter);
            long count = this.pushDAO.countAll(filter);

            return Response.OK(new PaginatedData<>(records, count));
        } catch (Exception e) {
            PushLog.failed(null, Stage.HISTORY, null, Code.HISTORY_FAILED);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Send new Push message",
            notes = "Sends a new Push message to a specified device.",
            authorizations = {@Authorization("Bearer Token")}
    )
    @POST
    @Path("/private/send")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response sendMessage(PushSendRequest sendRequest) {
        String id = PushLog.correlationId(null);
        try {
            final boolean canSendMessages = SecurityContext.get().hasPermission("plugin_push_send");

            if (!canSendMessages) {
                PushLog.failed(id, Stage.ADMIN, null, Code.FORBIDDEN);
                return Response.PERMISSION_DENIED();
            }

            List<PluginPushMessage> messages = new LinkedList<>();

            if (sendRequest.getScope().equals("device")) {
                // Send by device number
                if (sendRequest.getDeviceNumber() != null) {
                    PluginPushMessage message = new PluginPushMessage();
                    Device device = deviceDAO.getDeviceByNumber(sendRequest.getDeviceNumber());
                    if (device == null) {
                        String error = "Attempt to send Push message to wrong device number " + sendRequest.getDeviceNumber();
                        PushLog.failed(id, Stage.ADMIN, null, Code.INVALID_TARGET);
                        return Response.ERROR(error);
                    }
                    message.setDeviceId(device.getId());
                    messages.add(message);
                } else {
                    String error = "Empty device number while trying to send a Push message!";
                    PushLog.failed(id, Stage.ADMIN, null, Code.INVALID_TARGET);
                    return Response.ERROR(error);
                }
            } else {
                DeviceSearchRequest dsr = new DeviceSearchRequest();
                dsr.setPageSize(1000000); // No page limitations
                dsr.setCustomerId(SecurityContext.get().getCurrentCustomerId().get());
                dsr.setUserId(SecurityContext.get().getCurrentUser().get().getId());
                if (sendRequest.getScope().equals("group")) {
                    if (sendRequest.getGroupId() == null || sendRequest.getGroupId() == 0) {
                        String error = "Empty group id while trying to send a Push message to group!";
                        PushLog.failed(id, Stage.ADMIN, null, Code.INVALID_TARGET);
                        return Response.ERROR(error);
                    }
                    dsr.setGroupId(sendRequest.getGroupId());
                }
                else if (sendRequest.getScope().equals("configuration")) {
                    if (sendRequest.getConfigurationId() == null || sendRequest.getConfigurationId() == 0) {
                        String error = "Empty configuration id while trying to send a Push message to configuration!";
                        PushLog.failed(id, Stage.ADMIN, null, Code.INVALID_TARGET);
                        return Response.ERROR(error);
                    }
                    dsr.setConfigurationId(sendRequest.getConfigurationId());

                }

                List<Device> devices = deviceDAO.getAllDevices(dsr).getItems();
                for (Device device : devices) {
                    PluginPushMessage message = new PluginPushMessage();
                    message.setDeviceId(device.getId());
                    messages.add(message);
                }
            }

            if (messages.isEmpty()) {
                PushLog.skipped(id, Stage.ADMIN, 0, Code.NO_TARGETS);
            }
            for (PluginPushMessage message : messages) {
                message.setMessageType(sendRequest.getMessageType());
                if (sendRequest.getPayload() != null && !sendRequest.getPayload().trim().equals("")) {
                    message.setPayload(sendRequest.getPayload());
                }
                message.setTs(System.currentTimeMillis());
                sendSingleMessage(message, id);
            }

            return Response.OK();
        } catch (Exception e) {
            PushLog.failed(id, Stage.ADMIN, null, Code.SEND_FAILED);
            return Response.ERROR();
        }
    }

    private boolean sendSingleMessage(PluginPushMessage message, String id) {
         try {
             this.pushDAO.insertMessage(message);

             PushMessage pushMessage = new PushMessage();
             pushMessage.setCorrelationId(id);
             pushMessage.setDeviceId(message.getDeviceId());
             pushMessage.setMessageType(message.getMessageType());
             pushMessage.setPayload(message.getPayload());

             this.pushService.send(pushMessage);

             PushLog.info(id, Stage.ADMIN, 1, Outcome.SUBMITTED);
             return true;

         } catch (Exception e) {
             PushLog.failed(id, Stage.ADMIN, 1, Code.SEND_FAILED);
             return false;
         }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Delete Push message",
            notes = "Delete an existing Push message"
    )
    @DELETE
    @Path("/private/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response removeMessage(@PathParam("id") @ApiParam("Message ID") Integer id) {
        final boolean canSendMessages = SecurityContext.get().hasPermission("plugin_push_delete");

        if (!(canSendMessages)) {
            PushLog.failed(null, Stage.HISTORY, null, Code.FORBIDDEN);
            return Response.PERMISSION_DENIED();
        }

        try {
            this.pushDAO.deleteMessage(id);
            return Response.OK();
        } catch (Exception e) {
            throw PushLog.failure(null, Stage.HISTORY, null, Code.HISTORY_FAILED);
        }
    }


    // =================================================================================================================
    @ApiOperation(
            value = "Purge old Push messages",
            notes = "Deletes all Push messages older than a specified number of days.",
            authorizations = {@Authorization("Bearer Token")}
    )
    @GET
    @Path("/private/purge/{days}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response purgeMessages(@PathParam("days") Integer days) {
        try {
            final boolean canPurgeMessages = SecurityContext.get().hasPermission("plugin_push_delete");

            if (!canPurgeMessages) {
                PushLog.failed(null, Stage.HISTORY, null, Code.FORBIDDEN);
                return Response.PERMISSION_DENIED();
            }

            this.pushDAO.purgeOldMessages(days);

            return Response.OK();
        } catch (Exception e) {
            PushLog.failed(null, Stage.HISTORY, null, Code.HISTORY_FAILED);
            return Response.ERROR();
        }
    }


    // =================================================================================================================

    /**
     * <p>Gets the list of scheduled task records matching the specified filter.</p>
     *
     * @param filter a filter to be used for filtering the records.
     * @return a response with list of scheduled task records matching the specified filter.
     */
    @ApiOperation(
            value = "Search scheduled tasks",
            notes = "Gets the list of scheduled task records matching the specified filter",
            response = PaginatedData.class,
            authorizations = {@Authorization("Bearer Token")}
    )
    @POST
    @Path("/private/searchTasks")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getTasks(PushScheduleFilter filter) {
        try {
            List<PluginPushSchedule> records = this.pushScheduleDAO.findAll(filter);
            long count = this.pushScheduleDAO.countAll(filter);

            return Response.OK(new PaginatedData<>(records, count));
        } catch (Exception e) {
            PushLog.failed(null, Stage.SCHEDULE, null, Code.SCHEDULE_FAILED);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Create or update a scheduled task",
            notes = "Creates a new scheduled task record (if id is not provided) or updates existing one otherwise",
            authorizations = {@Authorization("Bearer Token")}
    )
    @PUT
    @Path("/private/task")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response saveTask(PluginPushSchedule task) {
        if (!SecurityContext.get().hasPermission("plugin_push_delete")) {
            PushLog.failed(null, Stage.SCHEDULE, null, Code.FORBIDDEN);
            return Response.PERMISSION_DENIED();
        }
        try {
            if (task.getScope().equals("device")) {
                // Autocomplete returns device number
                Device dbDevice = deviceDAO.getDeviceByNumber(task.getDeviceNumber());
                if (dbDevice == null) {
                    PushLog.failed(null, Stage.SCHEDULE, null, Code.INVALID_TARGET);
                    return Response.INTERNAL_ERROR();
                }
                task.setDeviceId(dbDevice.getId());
            }
            if (task.getId() == null || task.getId() == 0) {
                pushScheduleDAO.insert(task);
            } else {
                pushScheduleDAO.update(task);
            }

            return Response.OK();
        } catch (Exception e) {
            PushLog.failed(null, Stage.SCHEDULE, null, Code.SCHEDULE_FAILED);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Delete a scheduled task",
            notes = "Delete an existing scheduled task"
    )
    @DELETE
    @Path("/private/task/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response removeTask(@PathParam("id") @ApiParam("Task ID") Integer id) {
        if (!SecurityContext.get().hasPermission("plugin_push_delete")) {
            PushLog.failed(null, Stage.SCHEDULE, null, Code.FORBIDDEN);
            return Response.PERMISSION_DENIED();
        }
        try {
            this.pushScheduleDAO.delete(id);
            return Response.OK();
        } catch (SecurityException e) {
            PushLog.failed(null, Stage.SCHEDULE, null, Code.FORBIDDEN);
            return Response.PERMISSION_DENIED();
        } catch (Exception e) {
            PushLog.failed(null, Stage.SCHEDULE, null, Code.SCHEDULE_FAILED);
            return Response.INTERNAL_ERROR();
        }
    }


}
