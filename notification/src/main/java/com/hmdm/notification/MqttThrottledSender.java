package com.hmdm.notification;

import com.google.inject.Inject;
import com.google.inject.name.Named;
import com.hmdm.notification.PushLog.Code;
import com.hmdm.notification.PushLog.Outcome;
import com.hmdm.notification.PushLog.Stage;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttException;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

public class MqttThrottledSender implements Runnable {

    private BlockingQueue<MqttEnvelope> queue = new LinkedBlockingQueue<>();
    private long mqttDelay;
    private IMqttClient mqttClient;
    private final PushExpiry expiry;

    public MqttThrottledSender() {
        this(0);
    }

    public MqttThrottledSender(long mqttDelay) {
        this(mqttDelay, new PushExpiry());
    }

    @Inject
    public MqttThrottledSender(@Named("mqtt.message.delay") long mqttDelay, PushExpiry expiry) {
        this.expiry = expiry;
        this.mqttDelay = mqttDelay;
    }

    public void setClient(IMqttClient mqttClient) {
        this.mqttClient = mqttClient;
    }

    public void send(MqttEnvelope msg) {
        try {
            queue.put(msg);
            PushLog.info(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Outcome.QUEUED);
        } catch (InterruptedException e) {
            PushLog.failed(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Code.INTERRUPTED);
        }
    }

    @Override
    public void run() {
        while (true) {
            try {
                MqttEnvelope msg = queue.take();
                if (expiry.skip(msg.getDeadline(), msg.getCorrelationId(), Stage.DELAYED_PUBLISH)) continue;
                if (mqttClient != null) {
                    try {
                        mqttClient.publish(msg.getAddress(), msg.getMessage());
                        PushLog.info(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Outcome.PUBLISHED);
                    } catch (MqttException e) {
                        PushLog.failed(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Code.PUBLISH_FAILED);
                        continue;
                    } catch (RuntimeException e) {
                        throw PushLog.failure(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Code.PUBLISH_FAILED);
                    }
                } else {
                    PushLog.failed(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Code.UNAVAILABLE);
                }
                Thread.sleep(mqttDelay);
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
