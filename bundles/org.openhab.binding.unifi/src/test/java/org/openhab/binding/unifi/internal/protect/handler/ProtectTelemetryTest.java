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

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Protect state, scope and command boundaries.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class ProtectTelemetryTest {
    private JsonObject device() {
        return JsonParser
                .parseString(
                        """
                                {"modelKey":"sensor","id":"one","isAdopted":true,"state":"CONNECTED","isOpened":false,"type":"USL-Entry-US",
                                "tamperingDetectedAt":1797000000000,"smokeStatus":{"coAlarm":false},
                                "wirelessConnectionState":{"signalState":{"signalStrength":-73},"batteryStatus":{"isLow":true}}}
                                """)
                .getAsJsonObject();
    }

    @Test
    void sparseAndRetained() {
        var outs = new HashMap<String, State>();
        var d = device();
        ProtectTelemetry.publish("sensor", d, true, false, outs::put);
        assertEquals(OnOffType.ON, outs.get("tamper-pending"));
        assertEquals(OnOffType.ON, outs.get("battery-low"));
        assertEquals("-73", String.valueOf(outs.get("radio-rssi")));
        assertEquals(UnDefType.UNDEF, outs.get("co-alarm"));
        ProtectTelemetry.publish("sensor", new JsonObject(), false, false, outs::put);
        assertEquals(OnOffType.ON, outs.get("tamper-pending"));
        d.add("tamperingDetectedAt", com.google.gson.JsonNull.INSTANCE);
        ProtectTelemetry.publish("sensor", d, true, true, outs::put);
        assertEquals(OnOffType.OFF, outs.get("tamper-pending"));
        assertEquals(OnOffType.OFF, outs.get("co-alarm"));
        d.remove("tamperingDetectedAt");
        d.addProperty("state", "DISCONNECTED");
        ProtectTelemetry.publish("sensor", d, true, true, outs::put);
        assertEquals(UnDefType.UNDEF, outs.get("tamper-pending"));
        assertEquals(UnDefType.UNDEF, outs.get("co-alarm"));
        assertEquals(OnOffType.OFF, outs.get("connected"));
    }

    @Test
    void onlyMatchingIntrusionEvent() {
        var d = device();
        long ms = 1797000000000L;
        assertTrue(UnifiProtectSensorHandler.eligible(d, "one", ms));
        assertFalse(UnifiProtectSensorHandler.eligible(d, "other", ms));
        assertFalse(UnifiProtectSensorHandler.eligible(d, "one", ms + 1));
        for (var flag : List.of("isOpened", "isTestModeActive", "isAdoptedByOther", "isMountedIncorrectly")) {
            d.addProperty(flag, true);
            assertFalse(UnifiProtectSensorHandler.eligible(d, "one", ms));
            d.addProperty(flag, false);
        }
        d.addProperty("type", "USL-Smoke-US");
        assertFalse(UnifiProtectSensorHandler.eligible(d, "one", ms));
    }

    @Test
    void scopeFailsClosed() {
        var rules = JsonParser.parseString("""
                [{"id":"link","scope":{"mode":"include","data":{"scope_all_entry_sensors":["aa"]}}}]
                """).getAsJsonArray();
        var devices = Map.of("aa", "s1");
        var ids = List.of("link");
        assertEquals("s1", ProtectTelemetry.scope(rules, ids, devices).get("entry-sensors"));
        assertThrows(IllegalArgumentException.class, () -> ProtectTelemetry.scope(rules, ids, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> ProtectTelemetry.scope(rules, List.of("other"), devices));
        rules.get(0).getAsJsonObject().addProperty("is_paused", true);
        assertThrows(IllegalArgumentException.class, () -> ProtectTelemetry.scope(rules, ids, devices));
    }

    @Test
    void noFalseQuiet() {
        Map<String, State> states = new HashMap<>();
        var d = device();
        d.addProperty("modelKey", "siren");
        ProtectTelemetry.publish("siren", d, true, false, states::put);
        assertEquals(UnDefType.UNDEF, states.get("sounding"));
        JsonArray rows = new JsonArray();
        rows.add(d);
        rows.add(d);
        assertThrows(IllegalArgumentException.class, () -> ProtectTelemetry.index(rows, "siren"));
    }

    @Test
    void dedicatedChannelsAndRanges() {
        var play = UnifiProtectAccessoryHandler.change("alarm-signal", OnOffType.ON);
        var stop = UnifiProtectAccessoryHandler.change("alarm-signal", OnOffType.OFF);
        assertNotNull(play);
        assertNotNull(stop);
        assertEquals("PLAY", java.util.Objects.requireNonNull(play).operation());
        assertEquals("STOP", java.util.Objects.requireNonNull(stop).operation());
        assertNull(UnifiProtectAccessoryHandler.change("sounding", OnOffType.ON));
        assertNull(UnifiProtectAccessoryHandler.change("volume", new DecimalType(55)));
        assertNull(UnifiProtectAccessoryHandler.change("alarm-signal", RefreshType.REFRESH));
        for (String value : List.of("0", "-1", "1.1", "101", "4294967297")) {
            assertNull(UnifiProtectAccessoryHandler.change("set-volume", new DecimalType(value)));
        }
        for (int level : List.of(1, 50, 100)) {
            assertEquals(level, java.util.Objects
                    .requireNonNull(UnifiProtectAccessoryHandler.change("set-volume", new DecimalType(level))).level());
        }
    }

    @Test
    void requireExactDisarmedInventory() {
        for (var state : ExternalArmProfile.State.values()) {
            var row = new ExternalArmProfile("p", "Stay", List.of(), state, false, null);
            assertEquals(state == ExternalArmProfile.State.DISARMED,
                    UnifiProtectAccessoryHandler.safeProfiles(List.of(row), Set.of("p")));
            assertFalse(UnifiProtectAccessoryHandler.safeProfiles(List.of(row), Set.of("x")));
            assertFalse(UnifiProtectAccessoryHandler.safeProfiles(List.of(), Set.of("p")));
        }
    }

    @Test
    void noDetectorAlarmFaultTestOrMissingStatus() {
        String fixture = """
                [{"id":"sm","modelKey":"sensor","isAdopted":true,"state":"CONNECTED","smokeStatus":{"enabled":true,"ready":true,
                "smokeAlarm":false,"coAlarm":false,"testing":false,"smokeSensorFault":false,"coSensorFault":false}}]
                """;
        var rows = JsonParser.parseString(fixture).getAsJsonArray();
        assertTrue(UnifiProtectAccessoryHandler.safeDetectors(rows, Set.of("sm")));
        assertFalse(UnifiProtectAccessoryHandler.safeDetectors(rows, Set.of()));
        assertFalse(UnifiProtectAccessoryHandler.safeDetectors(rows, Set.of("sm", "other")));
        for (String key : List.of("smokeAlarm", "coAlarm", "testing", "smokeSensorFault", "coSensorFault")) {
            var copy = rows.deepCopy();
            var smoke = copy.get(0).getAsJsonObject().getAsJsonObject("smokeStatus");
            smoke.addProperty(key, true);
            assertFalse(UnifiProtectAccessoryHandler.safeDetectors(copy, Set.of("sm")));
            smoke.remove(key);
            assertFalse(UnifiProtectAccessoryHandler.safeDetectors(copy, Set.of("sm")));
        }
    }

    @Test
    void verifySirenReadback() {
        var row = JsonParser.parseString("""
                {"id":"hall","modelKey":"siren","state":"CONNECTED","volume":50,"sirenStatus":{"isActive":false}}
                """).getAsJsonObject();
        var change = new UnifiProtectAccessoryHandler.Change("VOLUME", 50, 0);
        assertTrue(UnifiProtectAccessoryHandler.matches(change, row, "hall"));
        assertFalse(UnifiProtectAccessoryHandler.matches(change, row, "other"));
        assertFalse(UnifiProtectAccessoryHandler.matches(new UnifiProtectAccessoryHandler.Change("PLAY", 0, 0), row,
                "hall"));
        assertTrue(UnifiProtectAccessoryHandler.matches(new UnifiProtectAccessoryHandler.Change("STOP", 0, 0), row,
                "hall"));
        row.addProperty("state", "DISCONNECTED");
        assertFalse(UnifiProtectAccessoryHandler.matches(change, row, "hall"));
        row.addProperty("state", "CONNECTED");
        row.remove("sirenStatus");
        assertFalse(UnifiProtectAccessoryHandler.matches(change, row, "hall"));
    }

    @Test
    void cellularSummaryRequiresOneConnectedSnapshot() {
        Map<String, State> out = new HashMap<>();
        var row = JsonParser.parseString("""
                {"state":"CONNECTED","cellular":{"isConnected":true},"failover":{"isActive":true}}
                """).getAsJsonObject();
        for (String expected : List.of("CELLULAR_ACTIVE", "FAILOVER_WITHOUT_CELLULAR", "CELLULAR_CONNECTED",
                "CELLULAR_DISCONNECTED")) {
            row.getAsJsonObject("cellular").addProperty("isConnected",
                    expected.equals("CELLULAR_ACTIVE") || expected.equals("CELLULAR_CONNECTED"));
            row.getAsJsonObject("failover").addProperty("isActive",
                    expected.equals("CELLULAR_ACTIVE") || expected.equals("FAILOVER_WITHOUT_CELLULAR"));
            ProtectTelemetry.publish("linkstation", row, true, false, out::put);
            assertEquals(new StringType(expected), out.get("backup-status"));
        }
        ProtectTelemetry.publish("linkstation", new JsonObject(), false, false, out::put);
        assertEquals(new StringType("CELLULAR_DISCONNECTED"), out.get("backup-status"));
        ProtectTelemetry.publish("linkstation", row, false, false, out::put);
        assertEquals(UnDefType.UNDEF, out.get("backup-status"));
        row.addProperty("state", "DISCONNECTED");
        ProtectTelemetry.publish("linkstation", row, true, false, out::put);
        assertEquals(UnDefType.UNDEF, out.get("backup-status"));
        row.addProperty("state", "CONNECTED");
        row.getAsJsonObject("cellular").addProperty("isConnected", "true");
        ProtectTelemetry.publish("linkstation", row, true, false, out::put);
        assertEquals(UnDefType.UNDEF, out.get("backup-status"));
        row.remove("cellular");
        ProtectTelemetry.publish("linkstation", row, true, false, out::put);
        assertEquals(UnDefType.UNDEF, out.get("backup-status"));
    }
}
