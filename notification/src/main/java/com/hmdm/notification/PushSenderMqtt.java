package com.hmdm.notification;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.hmdm.notification.PushLog.Code;
import com.hmdm.notification.PushLog.Outcome;
import com.hmdm.notification.PushLog.Stage;
import com.hmdm.notification.guice.module.NotificationMqttTaskModule;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.util.BackgroundTaskRunnerService;
import com.hmdm.util.CryptoUtil;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.logging.JSR47Logger;
import org.eclipse.paho.client.mqttv3.logging.LoggerFactory;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.fusesource.mqtt.client.MQTTException;

import javax.jms.*;
import java.util.HashMap;
import java.util.Map;

@Singleton
public class PushSenderMqtt implements PushSender {
    private String serverUri;
    private String clientTag;
    private boolean mqttAuth;
    private String mqttAdminPassword;
    private UnsecureDAO unsecureDAO;
    private IMqttClient client;
    private MqttThrottledSender throttledSender;
    private BackgroundTaskRunnerService taskRunner;
    private MemoryPersistence persistence = new MemoryPersistence();
    private long mqttDelay;
    private final PushExpiry expiry;

    @Inject
    public PushSenderMqtt(@Named("mqtt.server.uri") String serverUri,
                          @Named("mqtt.client.tag") String clientTag,
                          @Named("mqtt.auth") boolean mqttAuth,
                          @Named("mqtt.admin.password") String mqttAdminPassword,
                          @Named("mqtt.message.delay") long mqttDelay,
                          MqttThrottledSender throttledSender,
                          BackgroundTaskRunnerService taskRunner,
                          UnsecureDAO unsecureDAO,
                          PushExpiry expiry) {
        this.expiry = expiry;
        this.serverUri = serverUri;
        this.clientTag = clientTag;
        this.mqttAuth = mqttAuth;
        this.mqttAdminPassword = mqttAdminPassword;
        this.mqttDelay = mqttDelay;
        this.throttledSender = throttledSender;
        this.taskRunner = taskRunner;
        this.unsecureDAO = unsecureDAO;
    }

    // Paho bypasses SLF4J and can trace topics and wire data through java.util.logging.
    // Its factory instantiates this adapter by name before creating the client.
    public static final class QuietPahoLogger extends JSR47Logger {
        @Override public boolean isLoggable(int level) { return false; }

        @Override
        public void log(int level, String source, String method, String message, Object[] args, Throwable cause) {}

        @Override
        public void trace(int level, String source, String method, String message, Object[] args, Throwable cause) {}
    }

    IMqttClient createClient() throws MqttException {
        LoggerFactory.setLogger(QuietPahoLogger.class.getName());
        return new MqttClient("tcp://" + serverUri, "HMDMServer" + clientTag, persistence);
    }

    @Override
    public void init() {
        try {
            client = createClient();
            MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(true);
            options.setAutomaticReconnect(true);
            if (mqttAuth) {
                options.setUserName(NotificationMqttTaskModule.MQTT_ADMIN_USERNAME);
                options.setPassword(mqttAdminPassword.toCharArray());
            }
            client.connect(options);

            if (mqttDelay > 0) {
                throttledSender.setClient(client);
                taskRunner.submitTask(throttledSender);
            }
        } catch (Exception e) {
            PushLog.failed(null, Stage.BROKER, null, Code.CONNECT_FAILED);
        }
    }

    @Override
    public int send(PushMessage message) {
        String id = message.getCorrelationId();
        Device device;
        try {
            if (client == null || !client.isConnected()) {
                if (serverUri != null && !serverUri.isEmpty()) {
                    PushLog.skipped(id, Stage.PUBLISH, 1, Code.UNAVAILABLE);
                }
                return 0;
            }
            // Since this method is used by scheduled task service which is impersonated,
            // we use UnsecureDAO here (which doesn't check the signed user).
            device = unsecureDAO.getDeviceById(message.getDeviceId());
        } catch (RuntimeException e) {
            throw PushLog.failure(id, Stage.PUBLISH, 1, Code.LOOKUP_FAILED);
        }
        if (device == null) {
            PushLog.skipped(id, Stage.PUBLISH, 1, Code.DEVICE_NOT_FOUND);
            return 0;
        }
        try {
            String strMessage = "{messageType: \"" + message.getMessageType() + "\"";
            if (message.getPayload() != null) {
                strMessage += ", payload: " + message.getPayload();
            }
            strMessage += "}";

            MqttMessage mqttMessage = new MqttMessage(strMessage.getBytes());
            mqttMessage.setQos(2);
            String number = device.getOldNumber() == null ? device.getNumber() : device.getOldNumber();
            if (expiry.skip(message, Stage.PUBLISH)) return 0;
            if (mqttDelay == 0) {
                client.publish(number, mqttMessage);
                PushLog.info(id, Stage.PUBLISH, 1, Outcome.PUBLISHED);
            } else {
                throttledSender.send(new MqttEnvelope(number, mqttMessage, id, message.getDeadline()));
            }

        } catch (Exception e) {
            PushLog.failed(id, Stage.PUBLISH, 1, Code.PUBLISH_FAILED);
        }
        return 0;
    }
}
