package com.hmdm.notification;

import com.google.inject.Inject;
import com.google.inject.name.Named;
import com.hmdm.notification.PushLog.Code;
import com.hmdm.notification.PushLog.Outcome;
import com.hmdm.notification.PushLog.Stage;
import org.eclipse.paho.client.mqttv3.IMqttClient;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

public class MqttThrottledSender implements Runnable {

    private BlockingQueue<MqttEnvelope> queue = new LinkedBlockingQueue<>();
    private long mqttDelay;
    private IMqttClient mqttClient;

    public MqttThrottledSender() {}

    @Inject
    public MqttThrottledSender(@Named("mqtt.message.delay") long mqttDelay) {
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
            Thread.currentThread().interrupt();
            PushLog.failed(msg.getCorrelationId(), Stage.DELAYED_PUBLISH, 1, Code.INTERRUPTED);
        }
    }

    @Override
    public void run() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                publish(queue.take());
                Thread.sleep(mqttDelay);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void publish(MqttEnvelope msg) {
        String id = msg.getCorrelationId();
        try {
            if (mqttClient == null || !mqttClient.isConnected()) {
                PushLog.failed(id, Stage.DELAYED_PUBLISH, 1, Code.UNAVAILABLE);
                return;
            }
            mqttClient.publish(msg.getAddress(), msg.getMessage());
            PushLog.info(id, Stage.DELAYED_PUBLISH, 1, Outcome.PUBLISHED);
        } catch (Exception e) {
            PushLog.failed(id, Stage.DELAYED_PUBLISH, 1, Code.PUBLISH_FAILED);
        }
    }
}
