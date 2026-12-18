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

package com.hmdm.notification.rest;

import com.hmdm.notification.PushLog;
import com.hmdm.notification.PushLog.Code;
import com.hmdm.notification.PushLog.Outcome;
import com.hmdm.notification.PushLog.Stage;
import com.hmdm.notification.PushSenderPolling;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.rest.filter.PublicIPFilter;
import com.hmdm.util.CryptoUtil;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.util.List;
import java.util.stream.Collectors;

/**
 * <p>A resource to be used for publishing/receiving the notification messages.</p>
 *
 * @author seva
 */
@Singleton
@WebServlet(urlPatterns = "/rest/notification/polling/*", asyncSupported = true)
public class LongPollingServlet extends HttpServlet {

    private UnsecureDAO unsecureDAO;
    private NotificationDAO notificationDAO;
    private PushSenderPolling pushSenderPolling;
    private String hashSecret;
    private boolean secureEnrollment;
    private PublicIPFilter publicIPFilter;
    private long pollingTimeout;
    private static final String HEADER_SIGNATURE = "X-Request-Signature";
    public static final String BASE_PATH = "/rest/notification/polling/";

    /**
     * <p>A constructor required by Swagger.</p>
     */
    public LongPollingServlet() {
    }

    /**
     * <p>Constructs new <code>NotificationResource</code> instance. This implementation does nothing.</p>
     */
    @Inject
    public LongPollingServlet(UnsecureDAO unsecureDAO,
                              NotificationDAO notificationDAO,
                              PushSenderPolling pushSenderPolling,
                              PublicIPFilter publicIPFilter,
                              @Named("polling.timeout") long pollingTimeout,
                              @Named("secure.enrollment") boolean secureEnrollment,
                              @Named("hash.secret") String hashSecret) {
        this.unsecureDAO = unsecureDAO;
        this.notificationDAO = notificationDAO;
        this.pushSenderPolling = pushSenderPolling;
        this.publicIPFilter = publicIPFilter;
        this.hashSecret = hashSecret;
        this.pollingTimeout = pollingTimeout * 1000L;
        this.secureEnrollment = secureEnrollment;
    }

    @Override
    protected void doGet(final HttpServletRequest req, final HttpServletResponse resp) throws ServletException, IOException {
        String path;
        try {
            path = URLDecoder.decode(req.getRequestURI(), "UTF8");
        } catch (IllegalArgumentException invalidEncoding) {
            PushLog.skipped(null, Stage.LONG_POLL, null, Code.INVALID_PATH);
            resp.sendError(400);
            return;
        }
        int index = path.indexOf(BASE_PATH);
        if (index < 0) {
            PushLog.skipped(null, Stage.LONG_POLL, null, Code.INVALID_PATH);
            resp.sendError(400);
            return;
        }
        String deviceNumber = path.substring(index + BASE_PATH.length());

        if (!publicIPFilter.match(req)) {
            PushLog.skipped(null, Stage.LONG_POLL, null, Code.FORBIDDEN);
            resp.sendError(403);
            return;
        }
        if (secureEnrollment) {
            String signature = req.getHeader(HEADER_SIGNATURE);
            if (signature == null) {
                PushLog.skipped(null, Stage.LONG_POLL, null, Code.MISSING_SIGNATURE);
                resp.sendError(403);
                return;
            }
            try {
                String goodSignature = CryptoUtil.getSHA1String(hashSecret + path);
                if (!signature.equalsIgnoreCase(goodSignature)) {
                    PushLog.skipped(null, Stage.LONG_POLL, null, Code.INVALID_SIGNATURE);
                    resp.sendError(403);
                    return;
                }
            } catch (Exception e) {
                PushLog.failed(null, Stage.LONG_POLL, null, Code.INVALID_SIGNATURE);
                resp.sendError(403);
                return;
            }
        }

        Device device;
        try {
            device = unsecureDAO.getDeviceByNumber(deviceNumber);
        } catch (Exception e) {
            PushLog.failed(null, Stage.LONG_POLL, null, Code.LOOKUP_FAILED);
            resp.sendError(500);
            return;
        }
        if (device == null) {
            PushLog.skipped(null, Stage.LONG_POLL, null, Code.DEVICE_NOT_FOUND);
            resp.sendError(404);
            return;
        }

        // Unfortunately the output buffer can't be disabled or reduced (the minimal buffer size is 8192)
        // Even setting in server.xml: <Connector ... socket.appWriteBufSize="1" /> doesn't change anything!
        // Therefore, when the client is disconnected, the response is still "sent" to him without an exception.
        // This may cause message loss if a message is sent within a minute after the client's disconnection.
        // A workaround would be to use a padding so the response would exceed 8192 bytes, but this will increase
        // the traffic.
        //resp.setBufferSize(0);
        req.setAttribute("org.apache.catalina.ASYNC_SUPPORTED", true);
        final AsyncContext asyncContext = req.startAsync();
        asyncContext.setTimeout(pollingTimeout);
        asyncContext.addListener(new AsyncListener() {
            @Override
            public void onComplete(AsyncEvent event) throws IOException {
                List<PushMessage> messages = pushSenderPolling.getPendingMessages(event.getAsyncContext());
                try {
                    if (resp.getStatus() >= 400) {
                        return;
                    }
                    String body = messages.stream().map(PushMessage::toJsonString)
                            .collect(Collectors.joining(",", "{\"status\":\"OK\",\"message\":null,\"data\":[", "]}"));
                    resp.setStatus(200);
                    resp.setContentType("application/json");
                    resp.getOutputStream().write(body.getBytes("UTF-8"));
                    resp.getOutputStream().flush();
                    for (PushMessage message : messages) {
                        PushLog.info(message.getCorrelationId(), Stage.LONG_POLL, 1, Outcome.WRITTEN);
                    }
                } catch (Exception e) {
                    for (PushMessage message : messages) {
                        String id = message.getCorrelationId();
                        PushLog.failed(id, Stage.LONG_POLL, 1, Code.WRITE_FAILED);
                        try {
                            notificationDAO.send(message);
                            PushLog.info(id, Stage.LONG_POLL, 1, Outcome.REQUEUED);
                        } catch (Exception requeueFailure) {
                            PushLog.failed(id, Stage.LONG_POLL, 1, Code.REQUEUE_FAILED);
                        }
                    }
                } finally {
                    pushSenderPolling.unregister(event.getAsyncContext());
                }
            }

            @Override
            public void onTimeout(AsyncEvent event) throws IOException {
                // Timeout is followed by the Complete event, so nothing to do here
            }

            @Override
            public void onError(AsyncEvent event) throws IOException {
                List<PushMessage> pending = pushSenderPolling.getPendingMessages(event.getAsyncContext());
                if (pending.isEmpty()) {
                    PushLog.failed(null, Stage.LONG_POLL, null, Code.ASYNC_FAILED);
                }
                for (PushMessage message : pending) {
                    PushLog.failed(message.getCorrelationId(), Stage.LONG_POLL, 1, Code.ASYNC_FAILED);
                }
                pushSenderPolling.unregister(event.getAsyncContext());
            }

            @Override
            public void onStartAsync(AsyncEvent event) throws IOException {
            }
        });

        pushSenderPolling.register(device.getId(), asyncContext);
        try {
            List<PushMessage> offlineMessages = notificationDAO.getPendingMessagesForDelivery(device.getId());
            if (!offlineMessages.isEmpty()) {
                pushSenderPolling.sendPending(device.getId(), offlineMessages);
            }
        } catch (Exception e) {
            PushLog.failed(null, Stage.LONG_POLL, null, Code.LOOKUP_FAILED);
            pushSenderPolling.unregister(asyncContext);
            resp.setStatus(500);
            asyncContext.complete();
        }
    }
}
