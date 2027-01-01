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
package org.openhab.binding.unifi.internal.protect.api.priv.dto;

import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.protect.api.priv.dto.gson.JsonUtil;
import org.openhab.binding.unifi.internal.protect.api.priv.dto.system.Bootstrap;
import org.openhab.binding.unifi.internal.protect.api.priv.dto.types.StateType;

/**
 * A non-UUID anonymous identifier must not hide an otherwise valid sensor.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class BootstrapIdentifiersTest {
    @Test
    void opaqueAndLegacyAnonymousIdentifiers() {
        Bootstrap snapshot = JsonUtil.fromJson(
                """
                        {"sensors":[
                         {"id":"sensor1","anonymousDeviceId":"1234567890abcdef12345678","state":"CONNECTED","batteryStatus":{"percentage":96}},
                         {"id":"sensor2","anonymousDeviceId":"aaaaaaaa-bbbb-cccc-dddd-000000000001","state":"DISCONNECTED"},
                         {"id":"sensor3","state":"CONNECTED"}]}
                        """,
                Bootstrap.class);
        assertEquals(3, snapshot.sensors.size());
        assertEquals(StateType.CONNECTED, snapshot.sensors.get("sensor1").state);
        assertEquals(96, snapshot.sensors.get("sensor1").batteryStatus.percentage);
        assertEquals(StateType.DISCONNECTED, snapshot.sensors.get("sensor2").state);
        assertNull(snapshot.sensors.get("sensor3").anonymousDeviceId);
    }
}
