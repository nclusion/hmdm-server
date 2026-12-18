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

package com.hmdm.notification.persistence;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.hmdm.notification.PushExpiry;
import com.hmdm.notification.PushLog;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.persistence.mapper.NotificationMapper;
import org.mybatis.guice.transactional.Transactional;

import java.math.BigDecimal;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * <p>An interface to notification messages persistence.</p>
 *
 * @author isv
 */
@Singleton
public class NotificationDAO {

    private static final int WARNING_LIMIT = 1024;
    private final LinkedHashSet<SimpleImmutableEntry<String, BigDecimal>> warned = new LinkedHashSet<>();
    private final NotificationMapper notificationMapper;
    private final PushExpiry expiry;

    public NotificationDAO(NotificationMapper notificationMapper) {
        this(notificationMapper, new PushExpiry());
    }

    @Inject
    public NotificationDAO(NotificationMapper notificationMapper, PushExpiry expiry) {
        this.notificationMapper = notificationMapper;
        this.expiry = expiry;
    }

    @Transactional
    public List<PushMessage> getPendingMessagesForDelivery(String deviceNumber) {
        return deliver(notificationMapper.getPendingMessagesByNumber(deviceNumber, expiry.now()), PushLog.Stage.POLL);
    }

    @Transactional
    public List<PushMessage> getPendingMessagesForDelivery(int deviceId) {
        return deliver(notificationMapper.getPendingMessagesById(deviceId, expiry.now()), PushLog.Stage.LONG_POLL);
    }

    private void warnOnce(PushMessage message, PushLog.Stage stage) {
        // Expired rows expose only these two fields. Both queries share the same
        // insertion-ordered history, which never affects delivery eligibility.
        String id = message.getCorrelationId();
        SimpleImmutableEntry<String, BigDecimal> key =
                new SimpleImmutableEntry<>(id, message.getDeadline().stripTrailingZeros());
        synchronized (warned) {
            if (!warned.add(key)) return;
            if (warned.size() > WARNING_LIMIT) warned.remove(warned.iterator().next());
        }
        PushLog.skipped(id, stage, 1, PushLog.Code.EXPIRED);
    }

    private List<PushMessage> deliver(List<PushMessage> pending, PushLog.Stage stage) {
        Consumer<PushMessage> skipped = message -> warnOnce(message, stage);
        List<PushMessage> messages = new ArrayList<>();
        for (PushMessage message : pending) {
            // The lateral join omits the ID for rows already expired at selection.
            if (message.getId() == null && message.getDeadline() != null) {
                skipped.accept(message);
            } else {
                messages.add(message);
            }
        }
        while (!messages.isEmpty()) {
            List<Integer> ids = messages.stream().map(PushMessage::getId).collect(Collectors.toList());
            if (expiry.removeExpired(messages, skipped)) continue;
            notificationMapper.markMessagesAsDelivered(ids);
            break;
        }
        return messages;
    }

    /**
     * <p>Sends the specified notification message. This implementation puts it to queue to be retrieved by device later.</p>
     *
     * @param message a message to send.
     * @return an ID of a message.
     */
    @Transactional
    public int send(PushMessage message) {
        this.notificationMapper.insertPushMessage(message);
        this.notificationMapper.insertPendingPush(message.getId());
        return message.getId();
    }

    /**
     * <p>Gets the current status of delivery for the specified message.</p>
     *
     * @param messageId an ID of a message to get status for.
     * @return a status of message delivery. 0 - not sent, 1 - sent to device; or <code>null</code> if specified message
     *         is not found.
     */
    public Integer getStatus(int messageId) {
        return this.notificationMapper.getDeliveryStatus(messageId);
    }

    /**
     * <p>Deletes the messages with lifespans exceeding the specified limits.</p>
     *
     * @param nonDeliveredMessagesLifeSpan a limit for lifespan for non-delivered messages (in seconds).
     * @param deliveredMessagesLifeSpan a limit for lifespan for delivered messages (in seconds).
     */
    @Transactional
    public void purgeMessages(int nonDeliveredMessagesLifeSpan, int deliveredMessagesLifeSpan) {
        this.notificationMapper.purgeMessages(nonDeliveredMessagesLifeSpan * 1000, deliveredMessagesLifeSpan * 1000);
    }
}
