package com.hmdm.notification;

import org.eclipse.paho.client.mqttv3.MqttMessage;

public class MqttEnvelope {
    private String address;
    private MqttMessage message;

    private final String correlationId;

    public MqttEnvelope() {
        this(null, null, null);
    }

    public MqttEnvelope(String address, MqttMessage message) {
        this(address, message, null);
    }

    public MqttEnvelope(String address, MqttMessage message, String correlationId) {
        this.address = address;
        this.message = message;
        this.correlationId = PushLog.correlationId(correlationId);
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public MqttMessage getMessage() {
        return message;
    }

    public void setMessage(MqttMessage message) {
        this.message = message;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }
}
