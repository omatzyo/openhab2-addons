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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Offline fixtures for optional, disconnected and changing Protect devices.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class ProtectAlarmDiagnosticsTest {
    private static JsonArray rows(String data) {
        return JsonParser.parseString(data).getAsJsonArray();
    }

    private static JsonObject row(String data) {
        return JsonParser.parseString(data).getAsJsonObject();
    }

    private static JsonArray service() {
        return rows(
                """
                        [{"vendor":"noonlight","id":"service","unifiApplication":"protect","status":"active","vendorDetails":{"mode":"test"}}]
                        """);
    }

    private static Map<String, State> observe(String type, JsonObject data) {
        Map<String, State> values = new HashMap<>();
        ProtectTelemetry.publish(type, data, true, false, values::put);
        return values;
    }

    @Test
    void distinguishesTestModeFromProfileLinkAndPending() {
        var profiles = rows("""
                [{"id":"p","dispatch_service":{"id":"other"}},{"id":"q","dispatch_service":{"id":"service"}}]
                """);
        var data = new ProtectAlarmDiagnostics.Snapshot(service(), profiles, null, new JsonArray());
        var v = data.states("p");
        assertEquals("test", v.getOrDefault("monitoring-mode", UnDefType.UNDEF).toString());
        assertEquals("active", v.getOrDefault("monitoring-status", UnDefType.UNDEF).toString());
        assertEquals(OnOffType.OFF, v.get("monitoring-linked"));
        assertEquals(OnOffType.ON, data.states("q").get("monitoring-linked"));
        assertFalse(data.states("r").containsKey("monitoring-linked"));
        assertEquals("0", v.getOrDefault("dispatch-pending", UnDefType.UNDEF).toString());
        assertFalse(v.containsKey("co-dispatch-count"));
    }

    @Test
    void ambiguousOrMissingIntegrationDoesNotFabricateAvailability() {
        var s = service();
        s.addAll(service());
        assertTrue(new ProtectAlarmDiagnostics.Snapshot(s, null, null, null).states("p").isEmpty());
        assertTrue(new ProtectAlarmDiagnostics.Snapshot(null, null, null, null).states("p").isEmpty());
    }

    @Test
    void countsEnabledDestinationsOnlyAndConvertsTime() {
        var alarms = rows(
                """
                        [{"trigger_categories":[{"triggers":[{"id":"protect:sensors.smoke"}]}],
                        "scope":{"mode":"include","data":{"scope_all_smoke_sensors":["one","two","one"]}},
                        "action_categories":[{"actions":[{"id":"protect:dispatch.trigger","data":{"alarmIntegrationId":{"variant":"noonlight:service"},
                        "confirmationWindow":{"primaryInput":"3","primarySelector":"minutes"},"noResponseAction":"confirm"}}]}]}]
                        """);
        var data = new ProtectAlarmDiagnostics.Snapshot(service(), null, alarms, null);
        var v = data.states("p");
        assertEquals("2", v.getOrDefault("smoke-dispatch-count", UnDefType.UNDEF).toString());
        assertEquals("0", v.getOrDefault("co-dispatch-count", UnDefType.UNDEF).toString());
        assertEquals("180", v.getOrDefault("smoke-dispatch-delay", UnDefType.UNDEF).toString());
        assertEquals("confirm", v.getOrDefault("smoke-no-response", UnDefType.UNDEF).toString());
        alarms.get(0).getAsJsonObject().addProperty("is_paused", true);
        assertEquals("0", data.states("p").getOrDefault("smoke-dispatch-count", UnDefType.UNDEF).toString());
        alarms.get(0).getAsJsonObject().addProperty("is_paused", false);
        alarms.get(0).getAsJsonObject().remove("scope");
        assertFalse(data.states("p").containsKey("smoke-dispatch-count"));
        assertTrue(data.states("p").containsKey("monitoring-status"));
    }

    @Test
    void pairingDoesNotArmCameraAndUnknownTargetsOnlyInvalidateCameraScope() {
        var rules = rows("""
                [{"id":"linked","scope":{"mode":"include","data":{"scope_all_smart_cameras_with_zones":["ref"]}},
                "trigger_categories":[{"triggers":[{"id":"protect:objects.person"}]}]}]
                """);
        var sensor = row("""
                {"camera":"front"}
                """);
        var data = new ProtectAlarmDiagnostics.Coverage(Map.of(), rules, Map.of("s1", sensor, "s2", sensor),
                Map.of("ref", "garden"), Map.of("front", "1/2", "garden", "5"));
        var links = List.of("linked");
        var groups = Map.of("entry-sensors", "s1,s2", "tamper-sensors", "s2");
        var v = data.cameras(links, groups);
        assertEquals("1", v.getOrDefault("paired-camera-count", UnDefType.UNDEF).toString());
        assertEquals("front", v.getOrDefault("paired-cameras", UnDefType.UNDEF).toString());
        assertEquals("garden", v.getOrDefault("trigger-cameras", UnDefType.UNDEF).toString());
        assertEquals("front=1/2,garden=5", v.getOrDefault("camera-zones", UnDefType.UNDEF).toString());
        assertEquals("protect:objects.person", v.getOrDefault("camera-triggers", UnDefType.UNDEF).toString());
        rules.get(0).getAsJsonObject().getAsJsonObject("scope").getAsJsonObject("data")
                .getAsJsonArray("scope_all_smart_cameras_with_zones").add("unknown");
        assertFalse(data.cameras(links, groups).containsKey("trigger-camera-count"));
        assertTrue(data.cameras(links, groups).containsKey("paired-camera-count"));
    }

    @Test
    void regularGatewayDoesNotClaimBackupAndRecoversFromDisconnect() {
        var gateway = row("""
                {"state":"CONNECTED","uptime":180,"power":null,"cellular":null}
                """);
        assertEquals(UnDefType.UNDEF, observe("linkstation", gateway).get("backup-battery"));
        assertEquals(UnDefType.UNDEF, observe("linkstation", gateway).get("cellular-connected"));
        gateway.add("power", row("""
                {"battery":{"percentage":85}}
                """));
        gateway.add("cellular", row("""
                {"isConnected":true,"signalStrength":-89,"signalQuality":101}
                """));
        var v = observe("linkstation", gateway);
        assertEquals(UnDefType.UNDEF, v.get("cellular-quality"));
        assertEquals("85", v.getOrDefault("backup-battery", UnDefType.UNDEF).toString());
        gateway.addProperty("state", "DISCONNECTED");
        assertEquals(UnDefType.UNDEF, observe("linkstation", gateway).get("cellular-connected"));
        gateway.addProperty("state", "CONNECTED");
        assertEquals(OnOffType.ON, observe("linkstation", gateway).get("cellular-connected"));
    }

    @Test
    void terminalsRequireHubFlag() {
        var hub = row(
                """
                        {"state":"CONNECTED","isAlarmHub":true,"alarmHub":{"inputTerminalStatus":{"2":{"terminalStatus":"idle","idleSubState":"closed"},"1":{"terminalStatus":"cut"}}}}
                        """);
        assertEquals("1=cut,2=idle/closed",
                observe("linkstation", hub).getOrDefault("hub-inputs", UnDefType.UNDEF).toString());
        hub.addProperty("isAlarmHub", false);
        assertEquals(UnDefType.UNDEF, observe("linkstation", hub).get("hub-inputs"));
    }

    @Test
    void publicFobsDoNotRequirePrivateAdoptionFlags() {
        var fobs = rows(
                """
                        [{"id":"pad","modelKey":"fob","state":"CONNECTED","featureFlags":{"hasKeypad":true},"keypadSettings":{"beepVolume":18}}]
                        """);
        var v = observe("fob", java.util.Objects.requireNonNull(ProtectTelemetry.index(fobs, "fob").get("pad")));
        assertEquals(OnOffType.ON, v.get("has-keypad"));
        assertEquals("18", v.getOrDefault("keypad-volume", UnDefType.UNDEF).toString());
        assertTrue(ProtectTelemetry.index(fobs, "sensor").isEmpty());
        fobs.add(fobs.get(0));
        assertThrows(IllegalArgumentException.class, () -> ProtectTelemetry.index(fobs, "fob"));
    }
}
