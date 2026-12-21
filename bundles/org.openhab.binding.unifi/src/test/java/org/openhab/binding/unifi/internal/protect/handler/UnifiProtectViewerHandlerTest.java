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
import static org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile.State.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Intercom settings, capability checks and volume guards.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class UnifiProtectViewerHandlerTest {
    private JsonObject viewer() {
        return JsonParser
                .parseString(
                        """
                                {"id":"panel","type":"UA-Intercom-Viewer","modelKey":"viewer","state":"CONNECTED",
                                 "isAdopted":true,"isConnected":true,"volumeSettings":{"systemVolume":1,"callVolume":78},
                                 "featureFlags":{"supportAdjustSpeakerVolume":true,"supportAdjustBrightness":true,"supportWeather":true,"supportCameraFeeds":true},
                                 "brightnessSettings":{"brightness":94,"autoBrightness":false},"interfaceSettings":{"showWeather":true},
                                 "cameraFeedSettings":{"enabled":true},"enableContinuousMonitoring":false}
                                """)
                .getAsJsonObject();
    }

    @Test
    void readsIndependentSettings() {
        var v = viewer();
        assertTrue(UnifiProtectViewerHandler.matches(v, "panel"));
        assertTrue(UnifiProtectViewerHandler.connected(v));
        assertEquals(new PercentType(1), UnifiProtectViewerHandler.setting(v, "system-volume"));
        assertEquals(new PercentType(78), UnifiProtectViewerHandler.setting(v, "call-volume"));
        assertEquals(new PercentType(94), UnifiProtectViewerHandler.setting(v, "brightness"));
        for (String channel : List.of("camera-feeds", "weather"))
            assertSame(OnOffType.ON, UnifiProtectViewerHandler.setting(v, channel));
        for (String channel : List.of("auto-brightness", "continuous-monitoring"))
            assertSame(OnOffType.OFF, UnifiProtectViewerHandler.setting(v, channel));
    }

    @Test
    void noFallbackForMissingOrInvalidData() {
        var v = viewer();
        for (int n : List.of(-1, 101)) {
            v.getAsJsonObject("volumeSettings").addProperty("systemVolume", n);
            assertSame(UnDefType.UNDEF, UnifiProtectViewerHandler.setting(v, "system-volume"));
        }
        v.remove("featureFlags");
        assertSame(UnDefType.UNDEF, UnifiProtectViewerHandler.setting(v, "call-volume"));
        v.addProperty("state", "DISCONNECTED");
        assertFalse(UnifiProtectViewerHandler.connected(v));
        v.addProperty("type", "UP-Viewport");
        assertFalse(UnifiProtectViewerHandler.matches(v, "panel"));
    }

    @Test
    void changesOnlyRequestedLeaf() {
        for (int n : List.of(0, 1, 100)) {
            var edit = Objects.requireNonNull(UnifiProtectViewerHandler.change("system-volume", new PercentType(n)));
            assertEquals(Map.of("volumeSettings", Map.of("systemVolume", n)), edit.patch());
        }
        var edit = Objects.requireNonNull(UnifiProtectViewerHandler.change("weather", OnOffType.OFF));
        assertEquals(Map.of("interfaceSettings", Map.of("showWeather", false)), edit.patch());
        assertNull(UnifiProtectViewerHandler.change("system-volume", OnOffType.OFF));
        assertNull(UnifiProtectViewerHandler.change("arm-control", OnOffType.ON));
        assertNull(UnifiProtectViewerHandler.change("connected", OnOffType.ON));
    }

    private ExternalArmProfile row(String id, ExternalArmProfile.State state) {
        return new ExternalArmProfile(id, id, List.of("zone"), state, true, null);
    }

    @Test
    void modeChangesAndConflictsRejectStaleCommands() {
        var guard = new UnifiProtectViewerHandler.Guard(Set.of("a", "b"), 100, 1);
        var off = row("b", DISARMED);
        assertFalse(guard.allows(List.of(off), 1));
        assertFalse(guard.allows(List.of(off, off), 1));
        assertFalse(guard.allows(List.of(row("c", DISARMED), off), 1));
        for (int level : List.of(1, 100)) {
            assertFalse(guard.allows(List.of(row("a", ARMING), off), level));
            assertFalse(guard.allows(List.of(row("a", ARMED), row("b", ARMED)), level));
        }
        assertTrue(guard.allows(List.of(row("a", DISARMED), off), 1));
        assertFalse(guard.allows(List.of(row("a", DISARMED), off), 100));
        for (var phase : List.of(ARMED, BREACHING, BREACHED)) {
            assertTrue(guard.allows(List.of(row("a", phase), off), 100));
            assertFalse(guard.allows(List.of(row("a", phase), off), 1));
        }
    }
}
