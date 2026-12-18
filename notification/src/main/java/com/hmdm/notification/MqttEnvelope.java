package com.hmdm.notification;

import org.eclipse.paho.client.mqttv3.MqttMessage;

import java.math.BigDecimal;

public class MqttEnvelope {
    private String address;
    private MqttMessage message;

    private final String correlationId;
    private final BigDecimal deadline;

    public MqttEnvelope() {
        this(null, null, null);
    }

    public MqttEnvelope(String address, MqttMessage message) {
        this(address, message, null);
    }

    public MqttEnvelope(String address, MqttMessage message, String correlationId) {
        this(address, message, correlationId, null);
    }

    MqttEnvelope(String address, MqttMessage message, String correlationId, BigDecimal deadline) {
        this.deadline = deadline;
        this.address = address;
        this.message = message;
        this.correlationId = PushLog.correlationId(correlationId);
    }

    BigDecimal getDeadline() {
        return deadline;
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
