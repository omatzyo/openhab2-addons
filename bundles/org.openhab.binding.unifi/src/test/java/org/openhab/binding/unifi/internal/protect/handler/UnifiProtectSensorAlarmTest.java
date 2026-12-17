/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.unifi.internal.protect.handler;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.unifi.internal.protect.UnifiProtectBindingConstants.*;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.BaseEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.gson.EventTypeAdapterFactory;
import org.openhab.binding.unifi.internal.protect.handler.UnifiProtectAbstractDeviceHandler.WSEventType;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelTypeUID;
import org.openhab.core.thing.type.ThingTypeRegistry;

import com.google.gson.GsonBuilder;

/**
 * Verify sensor alarm decoding and event delivery in both Protect namespaces.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class UnifiProtectSensorAlarmTest {
    @Test
    void smokeHasItsOwnPayload() {
        verifyDelivery("""
                {"alarmType":{"text":"smoke"}}
                """, "smoke");
    }

    @Test
    void carbonMonoxidePreservesCase() {
        verifyDelivery("""
                {"alarmType":{"text":"CO"}}
                """, "CO");
    }

    @Test
    void missingMetadataKeepsTheContactButDoesNotInferTheHazard() {
        verifyDelivery("null", "");
    }

    @Test
    void unknownAlarmTypeDoesNotIdentifySmokeOrCarbonMonoxide() {
        verifyDelivery("""
                {"alarmType":{"text":"other"}}
                """, "");
    }

    private void verifyDelivery(String metadata, String expected) {
        var gson = new GsonBuilder().registerTypeAdapterFactory(new EventTypeAdapterFactory()).create();
        String json = """
                {"device":"detector","type":"sensorAlarm","metadata":%s}
                """.formatted(metadata);
        for (boolean legacy : List.of(false, true)) {
            ThingUID nvr = new ThingUID(legacy ? THING_TYPE_NVR_LEGACY : THING_TYPE_NVR, "nvr");
            var type = legacy ? THING_TYPE_SENSOR_LEGACY : THING_TYPE_SENSOR;
            ThingUID uid = new ThingUID(type, nvr, "detector");
            ChannelUID trigger = new ChannelUID(uid, CHANNEL_ALARM);
            ChannelUID contact = new ChannelUID(uid, CHANNEL_ALARM_CONTACT);
            Channel alarm = ChannelBuilder.create(trigger, null)
                    .withType(new ChannelTypeUID(uid.getBindingId(), CHANNEL_ALARM)).withKind(ChannelKind.TRIGGER)
                    .build();
            Channel state = ChannelBuilder.create(contact, "Contact")
                    .withType(new ChannelTypeUID(uid.getBindingId(), CHANNEL_ALARM_CONTACT)).build();
            Thing thing = ThingBuilder.create(type, uid).withBridge(nvr).withChannels(List.of(alarm, state))
                    .withConfiguration(new Configuration(Map.of("deviceId", "detector"))).build();
            UnifiProtectSensorHandler handler = new UnifiProtectSensorHandler(thing, mock(ThingTypeRegistry.class));
            ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
            handler.setCallback(callback);

            BaseEvent event = gson.fromJson(json, BaseEvent.class);
            if (event == null) {
                throw new AssertionError("Expected a sensor alarm event");
            }
            handler.handleEvent(event, WSEventType.ADD);

            verify(callback).channelTriggered(any(), eq(trigger), eq(expected));
            verify(callback).stateUpdated(contact, OpenClosedType.OPEN);
            verify(callback, never()).stateUpdated(contact, OpenClosedType.CLOSED);
        }
    }
}
