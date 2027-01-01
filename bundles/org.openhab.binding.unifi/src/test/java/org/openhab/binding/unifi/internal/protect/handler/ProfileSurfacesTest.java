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
import static org.mockito.Mockito.*;
import static org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.protect.api.hybrid.UniFiProtectHybridClient;
import org.openhab.binding.unifi.internal.protect.api.priv.client.UniFiProtectPrivateClient;
import org.openhab.binding.unifi.internal.protect.api.pub.client.UniFiProtectPublicClient;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Exercises the assignment controller with synthetic profile and keypad snapshots only.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class ProfileSurfacesTest {
    private static final List<String> BASE = List.of("stay", "away");
    private static final List<String> SHOWN = List.of("stay", "away", "yard");

    private static Policy policy(int count, boolean shared) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < count; i++)
            keys.add("pad" + i);
        return new Policy(Mode.MANAGE, "viewer", BASE, List.of("yard"), keys, shared);
    }

    private static Snapshot fixture(Policy p, String active, boolean pin, List<String> layout, int temporary) {
        Map<String, Panel> pads = new HashMap<>();
        Panel viewer = new Panel("panel", layout, true);
        for (String key : p.pads())
            pads.put(key, new Panel(key, List.of("away", temporary-- > 0 ? "yard" : "stay"), true));
        Map<String, Profile> profiles = new HashMap<>();
        for (String key : p.profiles()) {
            Set<String> interfaces = new HashSet<>(Set.of("web", "app"));
            if (layout.contains(key))
                interfaces.add(viewer.mac());
            for (var pad : pads.values())
                if (pad.slots().contains(key))
                    interfaces.add(pad.mac());
            profiles.put(key, new Profile(key.equals(active) ? "armed" : "disarmed", !"yard".equals(key) || pin,
                    interfaces, false));
        }
        return new Snapshot(profiles, viewer, pads, true);
    }

    @Test
    void viewerBeforeKeypadsAndLastOnReturn() {
        for (int count = 0; count <= 6; count++) {
            Policy policy = policy(count, true);
            assertEquals("NORMAL_VERIFIED", decide(policy, fixture(policy, "", false, BASE, 0)).status());
            assertEquals(Kind.ENROLL, decide(policy, fixture(policy, "yard", false, BASE, 0)).kind());
            var show = decide(policy, fixture(policy, "yard", true, BASE, 0));
            assertEquals(Kind.VIEWER, show.kind());
            assertEquals(SHOWN, show.slots());
            assertTrue(ProfileSurfaceController.applied(show, fixture(policy, "yard", true, SHOWN, 0)));
            for (int i = 0; i < count; i++) {
                var step = decide(policy, fixture(policy, "yard", true, SHOWN, i));
                assertEquals("pad" + i, step.device());
                assertEquals(List.of("away", "yard"), step.slots());
                assertTrue(ProfileSurfaceController.applied(step, fixture(policy, "yard", true, SHOWN, i + 1)));
                var restore = decide(policy, fixture(policy, "", true, SHOWN, count - i));
                assertEquals(List.of("away", "stay"), restore.slots());
            }
            assertEquals("SPECIAL_VERIFIED", decide(policy, fixture(policy, "yard", true, SHOWN, count)).status());
            var reset = decide(policy, fixture(policy, "", true, SHOWN, 0));
            assertEquals(BASE, reset.slots());
            assertTrue(ProfileSurfaceController.applied(reset, fixture(policy, "", false, BASE, 0)));
        }
    }

    @Test
    void protectsNormalArmingAndOrder() {
        var policy = policy(4, true);
        for (String n : BASE)
            assertFalse(decide(policy, fixture(policy, n, false, BASE, 0)).edit());
        assertEquals(BASE, decide(policy, fixture(policy, "", false, List.of("away", "stay"), 0)).slots());
        for (var slots : List.of(List.of("yard", "stay", "away"), List.of("away", "stay", "yard"),
                List.of("stay", "yard", "away"))) {
            assertEquals(SHOWN, decide(policy, fixture(policy, "yard", true, slots, 0)).slots());
        }
        for (var slots : List.of(List.of("stay"), List.of("stay", "away", "unrelated"), List.of("stay", "stay")))
            assertFalse(decide(policy, fixture(policy, "yard", true, slots, 0)).edit());
        assertThrows(IllegalArgumentException.class,
                () -> new Policy(Mode.MANAGE, "viewer", BASE, List.of("stay"), List.of(), true));
        assertThrows(IllegalArgumentException.class,
                () -> new Policy(Mode.MANAGE, "viewer", BASE, List.of("yard"), List.of("pad", "pad"), true));
    }

    @Test
    void refusesAmbiguity() {
        var p = policy(4, true);
        var initial = fixture(p, "yard", true, BASE, 0);
        var states = new HashMap<>(initial.profiles());
        for (String phase : List.of("armed", "arming", "breached", "breaching", "unexpected", "disarmed")) {
            states.put("stay", new Profile(phase, true, Set.of("panel"), "disarmed".equals(phase)));
            assertFalse(decide(p, new Snapshot(states, initial.viewer(), initial.pads(), true)).edit());
        }
        states.remove("away");
        assertFalse(decide(p, new Snapshot(states, initial.viewer(), initial.pads(), true)).edit());
        assertFalse(decide(p, new Snapshot(initial.profiles(), initial.viewer(), initial.pads(), false)).edit());
        assertFalse(decide(p, new Snapshot(initial.profiles(), new Panel("panel", SHOWN, true), initial.pads(), true))
                .edit());
        assertFalse(decide(p, new Snapshot(initial.profiles(), new Panel("panel", BASE, false), initial.pads(), true))
                .edit());
    }

    @Test
    void reconnectAndUnexpectedChanges() {
        var p = policy(4, true);
        var initial = fixture(p, "yard", true, SHOWN, 0);
        var pads = new HashMap<>(initial.pads());
        pads.remove("pad0");
        assertEquals("pad1", decide(p, new Snapshot(initial.profiles(), initial.viewer(), pads, true)).device());
        assertEquals("pad0", decide(p, initial).device());
        pads.put("pad0", new Panel("pad0", List.of("away", "custom"), true));
        assertFalse(decide(p, new Snapshot(initial.profiles(), initial.viewer(), pads, true)).edit());
        var idle = fixture(p, "", true, SHOWN, 0);
        assertFalse(decide(p, new Snapshot(idle.profiles(), idle.viewer(), Map.of(), true)).edit());
    }

    @Test
    void noSilentPinReplacement() {
        var p = policy(0, false);
        assertEquals("PIN_REQUIRED", decide(p, fixture(p, "yard", false, BASE, 0)).status());
        assertEquals("PIN_RETENTION_UNPROVEN", decide(p, fixture(p, "", true, SHOWN, 0)).status());
        var profile = policy(0, true);
        var rows = JsonParser.parseString("""
                [{"id":"stay","has_pin":true,"pin_codes":[{"code":"0123"}]},
                 {"id":"away","has_pin":true,"pin_codes":[{"code":"0123"}]},
                 {"id":"yard","has_pin":false,"arms_without_pin":false,"arming_interface_ids":["web","app"]}]
                """).getAsJsonArray();
        var snap = fixture(profile, "yard", false, BASE, 0);
        var plan = decide(profile, snap);
        assertFalse(ProfileSurfaceController.matchingCode(p, rows, "yard"));
        assertTrue(ProfileSurfaceController.matchingCode(profile, rows, "yard"));
        assertEquals(Set.of("arming_interface_ids", "pin_codes"),
                ProfileSurfaceController.body(profile, plan, snap, rows).keySet());
        assertFalse(plan.toString().contains("0123"));
        assertFalse(ProfileSurfaceController.target(plan).contains("0123"));
        var pin = rows.get(1).getAsJsonObject().getAsJsonArray("pin_codes").get(0).getAsJsonObject();
        pin.addProperty("code", "9876");
        assertFalse(ProfileSurfaceController.matchingCode(profile, rows, "yard"));
        assertThrows(IllegalArgumentException.class, () -> ProfileSurfaceController.body(profile, plan, snap, rows));
        pin.addProperty("code", "****");
        assertFalse(ProfileSurfaceController.matchingCode(profile, rows, "yard"));
    }

    @Test
    void keypadIsNotAnOrdinaryFob() {
        JsonObject pad = JsonParser.parseString("""
                {"modelKey":"fob","state":"CONNECTED","mac":"aabbccddeeff","featureFlags":{"hasKeypad":false},
                 "armControlSettings":{"enabled":true,"armProfileId":"away","nightProfileId":"stay"}}
                """).getAsJsonObject();
        assertThrows(IllegalArgumentException.class, () -> ProfileSurfaceController.panel(pad, true));
        pad.getAsJsonObject("featureFlags").addProperty("hasKeypad", true);
        assertEquals(List.of("away", "stay"), ProfileSurfaceController.panel(pad, true).slots());
    }

    @Test
    void readOnlyObservationMatchesProtect() {
        var observed = JsonParser.parseString("""
                {
                  "keypads": 0,
                  "panel": {
                    "armControlSettings": {
                      "armProfileIds": [
                        "stay",
                        "away"
                      ],
                      "enabled": true
                    },
                    "id": "viewer",
                    "isAdopted": true,
                    "isUpdating": false,
                    "mac": "ABCDEFABCDEF",
                    "modelKey": "viewer",
                    "state": "CONNECTED",
                    "type": "UA-Intercom-Viewer"
                  },
                  "profiles": [
                    {
                      "arming_interface_ids": [
                        "ABCDEFABCDEF",
                        "external1",
                        "external2"
                      ],
                      "arms_without_pin": true,
                      "has_pin": true,
                      "id": "stay",
                      "state": "disarmed"
                    },
                    {
                      "arming_interface_ids": [
                        "ABCDEFABCDEF",
                        "external1",
                        "external2"
                      ],
                      "arms_without_pin": true,
                      "has_pin": true,
                      "id": "away",
                      "state": "armed"
                    },
                    {
                      "arming_interface_ids": [
                        "external0",
                        "external1"
                      ],
                      "arms_without_pin": false,
                      "has_pin": false,
                      "id": "yard",
                      "state": "disarmed"
                    }
                  ],
                  "sirens": 0,
                  "walkthrough": false
                }
                """).getAsJsonObject();
        var p = policy(0, false);
        var state = ProfileSurfaceController.project(p, observed.getAsJsonArray("profiles"),
                observed.getAsJsonObject("panel"), new JsonArray());
        assertEquals(BASE, state.viewer().slots());
        assertFalse(state.profile("yard").pin());
        assertTrue(state.profile("stay").pin() && state.profile("away").pin());
        assertEquals("STANDARD_ARMED", decide(p, state).status());
    }

    @Test
    void replayControllerSequenceIncludingPinLoss() throws Exception {
        var sample = JsonParser.parseString("""
                {
                  "keypads": 0,
                  "panel": {
                    "armControlSettings": {
                      "armProfileIds": [
                        "stay",
                        "away"
                      ],
                      "enabled": true
                    },
                    "id": "viewer",
                    "isAdopted": true,
                    "isUpdating": false,
                    "mac": "ABCDEFABCDEF",
                    "modelKey": "viewer",
                    "state": "CONNECTED",
                    "type": "UA-Intercom-Viewer"
                  },
                  "profiles": [
                    {
                      "arming_interface_ids": [
                        "ABCDEFABCDEF",
                        "external1",
                        "external2"
                      ],
                      "arms_without_pin": true,
                      "has_pin": true,
                      "id": "stay",
                      "state": "disarmed"
                    },
                    {
                      "arming_interface_ids": [
                        "ABCDEFABCDEF",
                        "external1",
                        "external2"
                      ],
                      "arms_without_pin": true,
                      "has_pin": true,
                      "id": "away",
                      "state": "armed"
                    },
                    {
                      "arming_interface_ids": [
                        "external0",
                        "external1"
                      ],
                      "arms_without_pin": false,
                      "has_pin": false,
                      "id": "yard",
                      "state": "disarmed"
                    }
                  ],
                  "sirens": 0,
                  "walkthrough": false
                }
                """).getAsJsonObject();
        var profiles = sample.getAsJsonArray("profiles");
        var panel = sample.getAsJsonObject("panel");
        var viewer = new JsonArray();
        viewer.add(panel);
        var buttons = panel.getAsJsonObject("armControlSettings");
        var yard = ProfileSurfaceController.one(profiles, "yard");
        var away = ProfileSurfaceController.one(profiles, "away");
        var stay = ProfileSurfaceController.one(profiles, "stay");
        for (var base : List.of(stay, away))
            base.add("pin_codes", JsonParser.parseString("[{\"code\":\"0123\"}]"));
        var api = mock(UniFiProtectHybridClient.class);
        var priv = mock(UniFiProtectPrivateClient.class);
        var pub = mock(UniFiProtectPublicClient.class);
        when(api.getPrivateClient()).thenReturn(priv);
        when(api.getPublicClient()).thenReturn(pub);
        when(priv.getSecurityDevices("viewers")).thenReturn(CompletableFuture.completedFuture(viewer));
        when(priv.getMonitoringProfiles()).thenReturn(CompletableFuture.completedFuture(profiles));
        when(priv.getPendingDispatches()).thenReturn(CompletableFuture.completedFuture(new JsonArray()));
        when(pub.alarmUpdates())
                .thenReturn(new UniFiProtectPublicClient.AlarmUpdates(true, 7L, 22L, 0L, "", 0L, "", 0L));
        when(pub.listExternalArmProfiles()).thenAnswer(i -> {
            List<ExternalArmProfile> result = new ArrayList<>();
            for (var node : profiles) {
                var row = node.getAsJsonObject();
                String key = row.get("id").getAsString();
                result.add(new ExternalArmProfile(key, key, List.of("rule-" + key),
                        ExternalArmProfile.State
                                .valueOf(row.get("state").getAsString().toUpperCase(java.util.Locale.ROOT)),
                        row.get("has_pin").getAsBoolean(), null));
            }
            return result;
        });
        for (var n : profiles) {
            var row = n.getAsJsonObject();
            String id = row.get("id").getAsString();
            row.addProperty("title", id);
            var alarms = new JsonArray();
            alarms.add("rule-" + id);
            row.add("alarm_ids", alarms);
        }
        var writes = new ArrayList<String>();
        when(priv.patchAlarmSurface(anyString(), anyMap(), anyString(), any())).thenAnswer(i -> {
            String path = i.getArgument(0);
            Map<String, ?> patch = i.getArgument(1);
            writes.add(path);
            if ("/api/v2/alarms/profiles/yard?partial=true".equals(path)) {
                assertEquals(Set.of("pin_codes", "arming_interface_ids"), patch.keySet());
                yard.add("pin_codes", stay.get("pin_codes").deepCopy());
                yard.addProperty("has_pin", true);
                yard.getAsJsonArray("arming_interface_ids").add(panel.get("mac").getAsString());
                buttons.getAsJsonArray("armProfileIds").add("yard");
            } else {
                assertEquals("/proxy/protect/api/viewers/viewer", path);
                assertEquals(Set.of("armControlSettings"), patch.keySet());
                if ("armed".equals(yard.get("state").getAsString())) {
                    assertEquals(Map.of("armControlSettings", Map.of("armProfileIds", SHOWN)), patch);
                    buttons.add("armProfileIds", JsonParser.parseString("[\"stay\",\"away\",\"yard\"]"));
                    return CompletableFuture.completedFuture(true);
                }
                buttons.getAsJsonArray("armProfileIds").remove(2);
                yard.getAsJsonArray("arming_interface_ids").remove(2);
                yard.remove("pin_codes");
                yard.addProperty("has_pin", false);
            }
            return CompletableFuture.completedFuture(true);
        });
        String certificate = "a".repeat(64);
        var controller = new ProfileSurfaceController();
        Policy rule = policy(0, true);
        assertEquals("STANDARD_ARMED", controller.run(api, rule, certificate, () -> true));
        away.addProperty("state", "disarmed");
        yard.addProperty("state", "armed");
        var preview = new Policy(Mode.PREVIEW, "viewer", BASE, List.of("yard"), List.of(), true);
        assertEquals("PREVIEW_RESTORE_PIN", controller.run(api, preview, certificate, () -> true));
        assertEquals("PIN_REQUIRED", controller.run(api, policy(0, false), certificate, () -> true));
        assertEquals("RECHECK", controller.run(api, rule, certificate, () -> false));
        assertTrue(writes.isEmpty());
        assertEquals("READBACK_OK", controller.run(api, rule, certificate, () -> true));
        assertEquals("SPECIAL_VERIFIED", new ProfileSurfaceController().run(api, rule, certificate, () -> true));
        assertEquals(1, writes.size());
        yard.addProperty("state", "disarmed");
        assertEquals("READBACK_OK", controller.run(api, rule, certificate, () -> true));
        assertEquals("NORMAL_VERIFIED", controller.run(api, rule, certificate, () -> true));
        assertEquals(2, writes.size());
        yard.addProperty("state", "armed");
        assertEquals("READBACK_OK", controller.run(api, rule, certificate, () -> true));
        assertEquals(3, writes.size());
        yard.add("pin_codes", JsonParser.parseString("[{\"code\":\"****\"}]"));
        assertEquals("PIN_CONFLICT", controller.run(api, rule, certificate, () -> true));
        yard.add("pin_codes", JsonParser.parseString("[{\"code\":\"4321\"}]"));
        assertEquals("PIN_CONFLICT", controller.run(api, rule, certificate, () -> true));
        assertEquals(3, writes.size());
        yard.add("pin_codes", stay.get("pin_codes").deepCopy());
        buttons.add("armProfileIds", JsonParser.parseString("[\"yard\",\"away\",\"stay\"]"));
        assertEquals("READBACK_OK", controller.run(api, rule, certificate, () -> true));
        assertEquals("SPECIAL_VERIFIED", controller.run(api, rule, certificate, () -> true));
        assertEquals(4, writes.size());
        assertEquals(SHOWN, ProfileSurfaceController.panel(panel, false).slots());
    }

    private static Policy single(int count) {
        return new Policy(Mode.MANAGE, "viewer", BASE, List.of("yard"), policy(count, true).pads(), true, true,
                "protect-pins-bm");
    }

    private static Snapshot loseHidden(Snapshot state) {
        var rows = new HashMap<>(state.profiles());
        rows.replaceAll(
                (id, row) -> new Profile(row.phase(), row.interfaces().size() > 2, row.interfaces(), row.testing()));
        return new Snapshot(rows, state.viewer(), state.pads(), true);
    }

    @Test
    void singleActiveLayoutAndReset() {
        var p = single(0);
        for (String active : List.of("stay", "away", "yard")) {
            var show = decide(p, fixture(p, active, true, SHOWN, 0));
            assertEquals(List.of(active), show.slots());
            var settled = loseHidden(fixture(p, active, true, List.of(active), 0));
            assertFalse(decide(p, settled).edit());
            var layout = new ArrayList<>(List.of(active));
            for (String key : BASE) {
                if (layout.contains(key))
                    continue;
                var disarmed = loseHidden(fixture(p, "", true, layout, 0));
                var next = decide(p, disarmed);
                assertEquals(Kind.ENROLL, next.kind());
                assertEquals(key, next.device());
                assertTrue(next.slots().contains(active));
                layout.add(key);
                assertTrue(ProfileSurfaceController.applied(next, loseHidden(fixture(p, "", true, layout, 0))));
            }
            var end = decide(p, loseHidden(fixture(p, "", true, layout, 0)));
            if (end.edit())
                assertEquals(BASE, end.slots());
            assertEquals("NORMAL_VERIFIED", decide(p, fixture(p, "", false, BASE, 0)).status());
        }
    }

    @Test
    void singleViewerFirstWithFourKeypads() {
        var p = single(4);
        var only = List.of("yard");
        assertEquals(Kind.ENROLL, decide(p, fixture(p, "yard", false, BASE, 0)).kind());
        var link = decide(p, fixture(p, "yard", true, BASE, 0));
        assertEquals(SHOWN, link.slots());
        var step = decide(p, fixture(p, "yard", true, SHOWN, 0));
        assertEquals(only, step.slots());
        for (int i = 0; i < 4; i++) {
            var pad = decide(p, fixture(p, "yard", true, only, i));
            assertEquals("pad" + i, pad.device());
            assertEquals(List.of("away", "yard"), pad.slots());
        }
        assertEquals("SPECIAL_VERIFIED", decide(p, loseHidden(fixture(p, "yard", true, only, 4))).status());
        var restore = decide(p, loseHidden(fixture(p, "", true, only, 4)));
        assertEquals("stay", restore.device());
        assertEquals(Kind.ENROLL, restore.kind());
        for (int i = 4; i > 0; i--)
            assertEquals(List.of("away", "stay"), decide(p, fixture(p, "", true, BASE, i)).slots());
    }

    @Test
    void privateCredentialRequiredForSingleMode() {
        assertThrows(IllegalArgumentException.class,
                () -> new Policy(Mode.MANAGE, "viewer", BASE, List.of("yard"), List.of(), true, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new Policy(Mode.MANAGE, "viewer", BASE, List.of("yard"), List.of(), true, true, "../test"));
        var p = single(0);
        assertThrows(IllegalArgumentException.class, () -> ProfileSurfaceController.Pins.read(p, new JsonArray()));
        assertEquals("LAYOUT_CONFLICT", decide(p, fixture(p, "yard", true, List.of(), 0)).status());
        assertEquals("LAYOUT_CONFLICT", decide(p, fixture(p, "yard", true, List.of("custom"), 0)).status());
        assertEquals("PIN_REQUIRED",
                decide(policy(0, false), fixture(policy(0, false), "yard", false, BASE, 0)).status());
    }

    private static ProfileSurfaceController.Pins directory() {
        return ProfileSurfaceController.Pins.parse(JsonParser.parseString("""
                [{"title":"Household","code":"0123"},{"title":"Second","code":"6789"},{"title":"Second","code":"6789"}]
                """).getAsJsonArray());
    }

    @Test
    void multiplePinMergePreservesExistingLabels() {
        var p = single(0);
        var rows = JsonParser
                .parseString(
                        """
                                [{"id":"stay","has_pin":true,"pin_codes":[{"code":"0123","title":"Existing"}]},
                                 {"id":"away","has_pin":true,"pin_codes":[{"code":"0123","title":"Existing"}]},
                                 {"id":"yard","has_pin":true,"pin_codes":[{"code":"0123","title":"Existing"}],"arming_interface_ids":["app","web","panel"]}]
                                """)
                .getAsJsonArray();
        var raw = ProfileSurfaceController.one(rows, "yard");
        var before = fixture(p, "yard", true, List.of("yard"), 0);
        var pins = directory();
        var plan = pins.ensure(p, before, rows, decide(p, before));
        assertEquals(Kind.ENROLL, plan.kind());
        var payload = ProfileSurfaceController.body(p, plan, before, rows, pins);
        assertEquals(List.of(Map.of("title", "Existing", "code", "0123"), Map.of("title", "Second", "code", "6789")),
                payload.get("pin_codes"));
        raw.add("pin_codes", JsonParser.parseString("""
                [{"title":"Existing","code":"0123"},{"title":"Second","code":"6789"}]
                """));
        assertFalse(pins.ensure(p, before, rows, decide(p, before)).edit());
        raw.getAsJsonArray("pin_codes").get(1).getAsJsonObject().addProperty("code", "4321");
        assertThrows(IllegalArgumentException.class, () -> pins.ensure(p, before, rows, decide(p, before)));
    }

    @Test
    void credentialRejectsConflictingRecords() {
        for (String spec : List.of("[]", "[{}]", "[{\"title\":\"First\",\"code\":\"****\"}]",
                "[{\"title\":\"One\",\"code\":\"0123\"},{\"title\":\"One\",\"code\":\"1234\"}]",
                "[{\"title\":\"One\",\"code\":\"0123\"},{\"title\":\"Two\",\"code\":\"0123\"}]")) {
            assertThrows(IllegalArgumentException.class,
                    () -> ProfileSurfaceController.Pins.parse(JsonParser.parseString(spec).getAsJsonArray()));
        }
    }

    @Test
    void credentialAccessMatchesSystemd() {
        assertTrue(ProfileSurfaceController.Pins.protectedFile(0440, 0, 0));
        assertTrue(ProfileSurfaceController.Pins.protectedFile(0400, 0, 0));
        for (int mode : List.of(0444, 0640, 0666, 0600, 0777))
            assertFalse(ProfileSurfaceController.Pins.protectedFile(mode, 0, 0));
        assertFalse(ProfileSurfaceController.Pins.protectedFile(0440, 1, 0));
        assertFalse(ProfileSurfaceController.Pins.protectedFile(0440, 0, 1));
    }

    @Test
    void coldStartAfterBothStandardPinsDisappear() throws Exception {
        var sample = JsonParser.parseString("""
                {
                  "keypads": 0,
                  "panel": {
                    "armControlSettings": {
                      "armProfileIds": [
                        "stay",
                        "away"
                      ],
                      "enabled": true
                    },
                    "id": "viewer",
                    "isAdopted": true,
                    "isUpdating": false,
                    "mac": "ABCDEFABCDEF",
                    "modelKey": "viewer",
                    "state": "CONNECTED",
                    "type": "UA-Intercom-Viewer"
                  },
                  "profiles": [
                    {
                      "arming_interface_ids": [
                        "ABCDEFABCDEF",
                        "external1",
                        "external2"
                      ],
                      "arms_without_pin": true,
                      "has_pin": true,
                      "id": "stay",
                      "state": "disarmed"
                    },
                    {
                      "arming_interface_ids": [
                        "ABCDEFABCDEF",
                        "external1",
                        "external2"
                      ],
                      "arms_without_pin": true,
                      "has_pin": true,
                      "id": "away",
                      "state": "armed"
                    },
                    {
                      "arming_interface_ids": [
                        "external0",
                        "external1"
                      ],
                      "arms_without_pin": false,
                      "has_pin": false,
                      "id": "yard",
                      "state": "disarmed"
                    }
                  ],
                  "sirens": 0,
                  "walkthrough": false
                }
                """).getAsJsonObject();
        var profiles = sample.getAsJsonArray("profiles");
        var panel = sample.getAsJsonObject("panel");
        var viewer = new JsonArray();
        viewer.add(panel);
        var buttons = panel.getAsJsonObject("armControlSettings");
        var yard = ProfileSurfaceController.one(profiles, "yard");
        var away = ProfileSurfaceController.one(profiles, "away");
        var stay = ProfileSurfaceController.one(profiles, "stay");
        for (var base : List.of(stay, away))
            base.add("pin_codes", JsonParser.parseString("[{\"code\":\"0123\"}]"));
        var api = mock(UniFiProtectHybridClient.class);
        var priv = mock(UniFiProtectPrivateClient.class);
        var pub = mock(UniFiProtectPublicClient.class);
        when(api.getPrivateClient()).thenReturn(priv);
        when(api.getPublicClient()).thenReturn(pub);
        when(priv.getSecurityDevices("viewers")).thenReturn(CompletableFuture.completedFuture(viewer));
        when(priv.getMonitoringProfiles()).thenReturn(CompletableFuture.completedFuture(profiles));
        when(priv.getPendingDispatches()).thenReturn(CompletableFuture.completedFuture(new JsonArray()));
        when(pub.alarmUpdates())
                .thenReturn(new UniFiProtectPublicClient.AlarmUpdates(true, 7L, 22L, 0L, "", 0L, "", 0L));
        when(pub.listExternalArmProfiles()).thenAnswer(i -> {
            List<ExternalArmProfile> result = new ArrayList<>();
            for (var node : profiles) {
                var row = node.getAsJsonObject();
                String key = row.get("id").getAsString();
                result.add(new ExternalArmProfile(key, key, List.of("rule-" + key),
                        ExternalArmProfile.State
                                .valueOf(row.get("state").getAsString().toUpperCase(java.util.Locale.ROOT)),
                        row.get("has_pin").getAsBoolean(), null));
            }
            return result;
        });
        for (var n : profiles) {
            var row = n.getAsJsonObject();
            String id = row.get("id").getAsString();
            row.addProperty("title", id);
            var alarms = new JsonArray();
            alarms.add("rule-" + id);
            row.add("alarm_ids", alarms);
        }

        var rule = single(0);
        var pins = directory();
        var writes = new ArrayList<String>();
        var coder = new com.google.gson.Gson();
        when(priv.patchAlarmSurface(anyString(), anyMap(), anyString(), any())).thenAnswer(i -> {
            String path = i.getArgument(0);
            Map<String, ?> patch = i.getArgument(1);
            writes.add(path);
            var slots = buttons.getAsJsonArray("armProfileIds");
            if (path.startsWith("/api/v2/alarms/profiles/")) {
                var id = path.split("/")[5].split("[?]")[0];
                var row = ProfileSurfaceController.one(profiles, id);
                row.addProperty("has_pin", true);
                row.add("pin_codes", coder.toJsonTree(patch.get("pin_codes")));
                row.add("arming_interface_ids", coder.toJsonTree(patch.get("arming_interface_ids")));
                // Appliance updates PIN independently of the Viewer list.
                assertEquals(slots.contains(row.get("id")),
                        row.getAsJsonArray("arming_interface_ids").contains(panel.get("mac")));
            } else {
                assertEquals("/proxy/protect/api/viewers/viewer", path);
                var ids = coder.toJsonTree(patch.get("armControlSettings")).getAsJsonObject()
                        .getAsJsonArray("armProfileIds");
                buttons.add("armProfileIds", ids);
                for (var node : profiles) {
                    var row = node.getAsJsonObject();
                    if (!ids.contains(row.get("id"))) {
                        row.getAsJsonArray("arming_interface_ids").remove(panel.get("mac"));
                        row.remove("pin_codes");
                        row.addProperty("has_pin", false);
                    } else if (!row.getAsJsonArray("arming_interface_ids").contains(panel.get("mac"))) {
                        row.getAsJsonArray("arming_interface_ids").add(panel.get("mac"));
                    }
                }
            }
            return CompletableFuture.completedFuture(true);
        });
        String certificate = "a".repeat(64);
        try (var vault = mockStatic(ProfileSurfaceController.Pins.class)) {
            vault.when(() -> ProfileSurfaceController.Pins.read(rule, profiles)).thenReturn(pins);
            away.addProperty("state", "disarmed");
            for (String key : List.of("yard", "stay", "away", "yard")) {
                var active = ProfileSurfaceController.one(profiles, key);
                active.addProperty("state", "armed");
                for (int n = 0; n < 5; n++)
                    new ProfileSurfaceController().run(api, rule, certificate, () -> true);
                assertEquals(List.of(key), ProfileSurfaceController.panel(panel, false).slots());
                assertTrue(pins.complete(active));
                active.addProperty("state", "disarmed");
                for (int n = 0; n < 5; n++)
                    new ProfileSurfaceController().run(api, rule, certificate, () -> true);
                assertEquals(BASE, ProfileSurfaceController.panel(panel, false).slots());
                assertTrue(pins.complete(stay) && pins.complete(away));
                assertFalse(yard.get("has_pin").getAsBoolean());
                int total = writes.size();
                assertEquals("NORMAL_VERIFIED", new ProfileSurfaceController().run(api, rule, certificate, () -> true));
                assertEquals(total, writes.size());
            }
        }
    }

    @Test
    void liveViewerPinEnrollmentAndOrderedRestore() {
        var p = single(0);
        var plan = decide(p, fixture(p, "yard", false, BASE, 0));
        assertTrue(ProfileSurfaceController.applied(plan, fixture(p, "yard", true, BASE, 0)));
        assertFalse(ProfileSurfaceController.applied(plan, fixture(p, "yard", false, BASE, 0)));
        var first = JsonParser.parseString("""
                {"alarm_ids":["one","two"],"state":"disarmed"}
                """).getAsJsonObject();
        var second = JsonParser.parseString("""
                {"alarm_ids":["two","one"],"state":"disarmed"}
                """).getAsJsonObject();
        assertTrue(ProfileSurfaceController.equivalent(first, second));
        second.addProperty("state", "armed");
        assertFalse(ProfileSurfaceController.equivalent(first, second));
        second.addProperty("state", "disarmed");
        second.getAsJsonArray("alarm_ids").remove(0);
        assertFalse(ProfileSurfaceController.equivalent(first, second));
    }

    @Test
    void externallyArmedViewerReconcilesOnlyKnownSingleMissingReverseLink() {
        var p = single(0);
        for (var layout : List.of(SHOWN, List.of("yard"))) {
            var v = fixture(p, "yard", true, layout, 0);
            var m = new HashMap<>(v.profiles());
            m.put("yard", new Profile("armed", true, Set.of("app", "web"), false));
            var a = decide(p, new Snapshot(m, v.viewer(), v.pads(), true));
            if (layout.equals(SHOWN)) {
                assertEquals("SHOW_ACTIVE_VIEWER", a.status());
                assertEquals(List.of("yard"), a.slots());
            } else
                assertEquals("SPECIAL_VIEWER_ONLY", a.status());
            m.put("yard", new Profile("disarmed", true, Set.of("app", "web"), false));
            assertEquals(BASE, decide(p, new Snapshot(m, v.viewer(), v.pads(), true)).slots());
            m.put("yard", new Profile("armed", false, Set.of("app", "web"), false));
            assertEquals(Kind.HOLD, decide(p, new Snapshot(m, v.viewer(), v.pads(), true)).kind());
            m.put("yard", new Profile("armed", true, Set.of("app", "web"), false));
            m.put("stay", new Profile("disarmed", true, layout.equals(SHOWN) ? Set.of("app") : Set.of("app", "panel"),
                    false));
            assertEquals(Kind.HOLD, decide(p, new Snapshot(m, v.viewer(), v.pads(), true)).kind());
        }
    }

    @Test
    void specialExitWindowThenEarlyCancel() {
        long now = 1730000000000L;
        var due = java.time.Instant.ofEpochMilli(now + 60000).toString();
        assertTrue(ProfileSurfaceController.exitWindow("arming", due, now));
        assertFalse(ProfileSurfaceController.exitWindow("arming", due, now + 58000));
        assertFalse(ProfileSurfaceController.exitWindow("arming", "", now));
        assertFalse(ProfileSurfaceController.exitWindow("armed", due, now));
        assertTrue(ProfileSurfaceController.exitWindow("disarmed", "", now));
        var p = single(0);
        for (var layout : List.of(BASE, SHOWN, List.of("yard"))) {
            var v = fixture(p, "yard", true, layout, 0);
            var m = new HashMap<>(v.profiles());
            m.put("yard", new Profile("arming", true, v.profile("yard").interfaces(), false));
            var a = decide(p, new Snapshot(m, v.viewer(), v.pads(), true));
            if (layout.equals(BASE))
                assertEquals(SHOWN, a.slots());
            else if (layout.equals(SHOWN))
                assertEquals(List.of("yard"), a.slots());
            else
                assertFalse(a.edit());
            var clear = decide(p, fixture(p, "", true, layout, 0));
            if (!layout.equals(BASE)) {
                assertTrue(clear.edit());
                assertTrue(clear.slots().containsAll(BASE));
            } else
                assertEquals("NORMAL_VERIFIED", clear.status());
        }
    }

    @Test
    void normalExitAndCancelPreserveOrder() {
        var p = single(0);
        for (String id : BASE) {
            for (var layout : List.of(BASE, List.of(id))) {
                var v = fixture(p, id, true, layout, 0);
                var m = new HashMap<>(v.profiles());
                for (String phase : List.of("arming", "breaching", "breached", "unknown")) {
                    m.put(id, new Profile(phase, true, v.profile(id).interfaces(), false));
                    var plan = decide(p, new Snapshot(m, v.viewer(), v.pads(), true));
                    if ("arming".equals(phase) && layout.equals(BASE)) {
                        assertTrue(plan.edit());
                        assertEquals(List.of(id), plan.slots());
                    } else
                        assertFalse(plan.edit());
                }
                var reset = decide(p, fixture(p, "", true, layout, 0));
                if (layout.equals(BASE))
                    assertEquals("NORMAL_VERIFIED", reset.status());
                else {
                    assertTrue(reset.edit());
                    assertTrue(reset.slots().containsAll(BASE));
                }
            }
        }
    }
}
