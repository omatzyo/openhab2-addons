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
import org.openhab.core.library.types.DateTimeType;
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
        assertEquals("test", v.get("monitoring-mode").toString());
        assertEquals("active", v.get("monitoring-status").toString());
        assertEquals(OnOffType.OFF, v.get("monitoring-linked"));
        assertEquals(OnOffType.ON, data.states("q").get("monitoring-linked"));
        assertFalse(data.states("r").containsKey("monitoring-linked"));
        assertEquals("0", v.get("dispatch-pending").toString());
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
        assertEquals("2", v.get("smoke-dispatch-count").toString());
        assertEquals("0", v.get("co-dispatch-count").toString());
        assertEquals("180", v.get("smoke-dispatch-delay").toString());
        assertEquals("confirm", v.get("smoke-no-response").toString());
        alarms.get(0).getAsJsonObject().addProperty("is_paused", true);
        assertEquals("0", data.states("p").get("smoke-dispatch-count").toString());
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
        assertEquals("1", v.get("paired-camera-count").toString());
        assertEquals("front", v.get("paired-cameras").toString());
        assertEquals("garden", v.get("trigger-cameras").toString());
        assertEquals("front=1/2,garden=5", v.get("camera-zones").toString());
        assertEquals("protect:objects.person", v.get("camera-triggers").toString());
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
        assertEquals("85", v.get("backup-battery").toString());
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
        assertEquals("1=cut,2=idle/closed", observe("linkstation", hub).get("hub-inputs").toString());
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
        assertEquals("18", v.get("keypad-volume").toString());
        assertTrue(ProtectTelemetry.index(fobs, "sensor").isEmpty());
        fobs.add(fobs.get(0));
        assertThrows(IllegalArgumentException.class, () -> ProtectTelemetry.index(fobs, "fob"));
    }

    private static JsonObject ha() {
        return row(
                """
                        {"type":"USL-G2-Gateway-HA-US","state":"CONNECTED",
                        "power":{"powerSource":{"activeSource":"poe"},"battery":{"charging":"charging","percentage":24}},
                        "cellular":{"connectionType":"LTE","networkState":"ready","signalPercent":5,"signalRsrp":-114,
                          "activeSlot":2,"sims":[{"slot":1,"operatorName":"other"},{"slot":2,"operatorName":"carrier"}]},
                        "failover":{"wanState":"primary","backup":{"status":"up","checks":{"hasLink":true,"hasAddr":true,"hasRoute":true,"hasInternet":false}}}}
                        """);
    }

    @Test
    void standbyIsNotProofOfDelivery() {
        var v = observe("linkstation", ha());
        assertEquals("CELLULAR_STANDBY", v.get("backup-status").toString());
        assertEquals(OnOffType.ON, v.get("backup-charging"));
        assertEquals("24", v.get("backup-battery").toString());
        assertEquals(OnOffType.ON, v.get("external-power"));
        assertEquals(OnOffType.ON, v.get("cellular-connected"));
        assertEquals(OnOffType.OFF, v.get("failover-active"));
        assertEquals("-114", v.get("cellular-signal").toString());
        assertEquals("5", v.get("cellular-quality").toString());
        assertEquals("carrier", v.get("cellular-carrier").toString());
        assertEquals(UnDefType.UNDEF, v.get("cellular-since"));
    }

    @Test
    void haFailoverAndRecovery() {
        var d = ha();
        var net = d.getAsJsonObject("failover");
        net.addProperty("wanState", "backup");
        d.getAsJsonObject("power").getAsJsonObject("powerSource").addProperty("activeSource", "battery");
        d.getAsJsonObject("power").getAsJsonObject("battery").addProperty("charging", "discharging");
        var v = observe("linkstation", d);
        assertEquals(OnOffType.ON, v.get("failover-active"));
        assertEquals(OnOffType.OFF, v.get("external-power"));
        assertEquals(OnOffType.OFF, v.get("backup-charging"));
        assertEquals("CELLULAR_ACTIVE_UNVERIFIED", v.get("backup-status").toString());
        net.getAsJsonObject("backup").getAsJsonObject("checks").addProperty("hasInternet", true);
        assertEquals("CELLULAR_ACTIVE", observe("linkstation", d).get("backup-status").toString());
        net.getAsJsonObject("backup").addProperty("status", "down");
        assertEquals("FAILOVER_WITHOUT_CELLULAR", observe("linkstation", d).get("backup-status").toString());
        net.addProperty("wanState", "primary");
        assertEquals("CELLULAR_DISCONNECTED", observe("linkstation", d).get("backup-status").toString());
        net.getAsJsonObject("backup").addProperty("status", "up");
        assertEquals("CELLULAR_STANDBY", observe("linkstation", d).get("backup-status").toString());
    }

    @Test
    void noFalsePositiveFromMissingOrMalformedTelemetry() {
        var d = ha();
        d.getAsJsonObject("cellular").addProperty("signalPercent", 101);
        d.getAsJsonObject("cellular").addProperty("signalRsrp", 0);
        d.getAsJsonObject("cellular").remove("activeSlot");
        d.getAsJsonObject("failover").getAsJsonObject("backup").remove("checks");
        var v = observe("linkstation", d);
        for (String k : java.util.List.of("cellular-quality", "cellular-signal", "cellular-carrier",
                "cellular-connected", "backup-status")) {
            assertEquals(UnDefType.UNDEF, v.get(k));
        }
        d = ha();
        d.addProperty("state", "DISCONNECTED");
        assertEquals(UnDefType.UNDEF, observe("linkstation", d).get("backup-status"));
        assertEquals(UnDefType.UNDEF, observe("linkstation", d).get("cellular-connected"));
        d = ha();
        d.addProperty("type", "UP-SuperLink-US");
        assertEquals(UnDefType.UNDEF, observe("linkstation", d).get("backup-status"));
    }

    @Test
    void standbySeparatesInternetCheckAndBatteryCondition() {
        var d = ha();
        d.getAsJsonObject("failover").addProperty("lastUpdatedAt", 1700000000000L);
        d.getAsJsonObject("power").getAsJsonObject("battery").addProperty("state", "low");
        d.getAsJsonObject("cellular").addProperty("signalRsrq", -13);
        var v = observe("linkstation", d);
        assertEquals("low", String.valueOf(v.get("backup-battery-state")));
        assertEquals(OnOffType.ON, v.get("backup-charging"));
        assertEquals("-13", String.valueOf(v.get("cellular-rsrq")));
        assertEquals(OnOffType.ON, v.get("cellular-connected"));
        assertEquals(OnOffType.OFF, v.get("cellular-internet"));
        assertInstanceOf(DateTimeType.class, v.get("failover-updated"));
        assertEquals("CELLULAR_STANDBY", String.valueOf(v.get("backup-status")));
    }

    @Test
    void haRequiresNativeUplinkEvenWhenLegacyFlagsArePresent() {
        var d = ha();
        var net = d.getAsJsonObject("failover");
        net.remove("wanState");
        net.addProperty("isActive", true);
        d.getAsJsonObject("cellular").addProperty("isConnected", true);
        var v = observe("linkstation", d);
        assertEquals(UnDefType.UNDEF, v.get("backup-status"));
        assertEquals(UnDefType.UNDEF, v.get("failover-active"));
        net.addProperty("wanState", "primary");
        net.getAsJsonObject("backup").addProperty("status", "down");
        v = observe("linkstation", d);
        assertEquals(OnOffType.OFF, v.get("failover-active"));
        assertEquals(OnOffType.OFF, v.get("cellular-connected"));
        assertEquals("CELLULAR_DISCONNECTED", String.valueOf(v.get("backup-status")));
    }

    @Test
    void malformedInternetChecksAreUnknownAndCanRecover() {
        var d = ha();
        var net = d.getAsJsonObject("failover");
        net.addProperty("wanState", "backup");
        net.addProperty("lastUpdatedAt", System.currentTimeMillis() + 120000);
        var checks = net.getAsJsonObject("backup").getAsJsonObject("checks");
        checks.addProperty("hasInternet", "true");
        d.getAsJsonObject("cellular").addProperty("signalRsrq", 120);
        var v = observe("linkstation", d);
        assertEquals(UnDefType.UNDEF, v.get("cellular-internet"));
        assertEquals(UnDefType.UNDEF, v.get("failover-updated"));
        assertEquals(UnDefType.UNDEF, v.get("cellular-rsrq"));
        assertEquals("CELLULAR_ACTIVE_UNVERIFIED", String.valueOf(v.get("backup-status")));
        checks.remove("hasInternet");
        assertEquals(UnDefType.UNDEF, observe("linkstation", d).get("cellular-internet"));
        checks.addProperty("hasInternet", true);
        v = observe("linkstation", d);
        assertEquals(OnOffType.ON, v.get("cellular-internet"));
        assertEquals("CELLULAR_ACTIVE", String.valueOf(v.get("backup-status")));
        d.addProperty("state", "DISCONNECTED");
        assertEquals(UnDefType.UNDEF, observe("linkstation", d).get("cellular-internet"));
    }

    @Test
    void otherGatewayModelsKeepTheirOwnStateContract() {
        var d = ha();
        d.addProperty("type", "UP-SuperLink-US");
        d.getAsJsonObject("cellular").addProperty("isConnected", true);
        d.getAsJsonObject("failover").addProperty("isActive", false);
        var v = observe("linkstation", d);
        assertEquals("CELLULAR_CONNECTED", String.valueOf(v.get("backup-status")));
        for (String k : List.of("backup-battery-state", "cellular-internet", "cellular-rsrq", "failover-updated")) {
            assertEquals(UnDefType.UNDEF, v.get(k));
        }
    }

    @Test
    void radioCountsOnlyIdentifiableClientsAndClearsOnLoss() {
        var sample = row("{\"state\":\"CONNECTED\",\"maxClients\":50,\"clients\":[\"A\",\"B\"]}");
        var observed = observe("bridge", sample);
        assertEquals("2", String.valueOf(observed.get("client-count")));
        assertEquals("50", String.valueOf(observed.get("client-limit")));
        sample.add("clients", rows("[]"));
        assertEquals("0", String.valueOf(observe("bridge", sample).get("client-count")));
        for (String invalid : List.of("[\"a\",\"A\"]", "[1]", "[null]", "[\"\"]")) {
            sample.add("clients", rows(invalid));
            assertEquals(UnDefType.UNDEF, observe("bridge", sample).get("client-count"));
        }
        sample.addProperty("state", "DISCONNECTED");
        assertEquals(UnDefType.UNDEF, observe("bridge", sample).get("client-limit"));
    }

    @Test
    void haPowerAndIndependentUplinks() {
        var sample = ha();
        sample.getAsJsonObject("power").getAsJsonObject("battery").addProperty("voltageMv", 3800);
        sample.getAsJsonObject("failover").add("primary", row("{\"status\":\"up\",\"checks\":{\"hasInternet\":true}}"));
        var values = observe("linkstation", sample);
        assertEquals("3800", String.valueOf(values.get("battery-mv")));
        assertEquals("poe", String.valueOf(values.get("power-source")));
        assertEquals("primary", String.valueOf(values.get("active-uplink")));
        assertEquals("ready", String.valueOf(values.get("cellular-network")));
        assertEquals(OnOffType.ON, values.get("primary-internet"));
        assertEquals(OnOffType.OFF, values.get("cellular-internet"));
        assertEquals(OnOffType.ON, values.get("cellular-route"));
        assertEquals(UnDefType.UNDEF, values.get("cellular-snr"));
        assertEquals(UnDefType.UNDEF, values.get("forced-uplink"));
        assertEquals("2", String.valueOf(values.get("cellular-slot")));
    }

    @Test
    void malformedOptionalReadingsClearAndRecover() {
        var sample = ha();
        var cell = sample.getAsJsonObject("cellular");
        cell.addProperty("activeSlot", 1.5);
        cell.addProperty("lastUpdatedAt", -1);
        cell.addProperty("roaming", "true");
        for (String key : List.of("cellular-slot", "cellular-updated", "cellular-roaming")) {
            assertEquals(UnDefType.UNDEF, observe("linkstation", sample).get(key));
        }
        cell.addProperty("lastUpdatedAt", 1700000000000L);
        cell.addProperty("roaming", false);
        var v = observe("linkstation", sample);
        assertInstanceOf(DateTimeType.class, v.get("cellular-updated"));
        assertEquals(OnOffType.OFF, v.get("cellular-roaming"));
        sample.addProperty("type", "UP-SuperLink-US");
        assertEquals(UnDefType.UNDEF, observe("linkstation", sample).get("cellular-updated"));
        sample.addProperty("type", "USL-G2-Gateway-HA");
        sample.addProperty("state", "DISCONNECTED");
        assertEquals(UnDefType.UNDEF, observe("linkstation", sample).get("cellular-network"));
    }
}
