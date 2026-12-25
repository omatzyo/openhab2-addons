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
package org.openhab.binding.unifi.internal.network.handler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.network.api.UniFiController;
import org.openhab.binding.unifi.internal.network.api.cache.UniFiControllerCache;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiDevice;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Checks outlet identity, units, bad samples and recovery.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class UniFiPduThingHandlerTest {
    private final Instant now = Instant.ofEpochSecond(1800000000);
    private final JsonObject raw = new JsonObject();
    private final JsonArray rows = new JsonArray();

    UniFiPduThingHandlerTest() {
        raw.addProperty("model", "USPPDUP");
        raw.addProperty("last_seen", now.getEpochSecond());
        raw.addProperty("state", 1);
        raw.addProperty("outlet_ac_power_consumption", "717.25");
        raw.addProperty("outlet_ac_power_budget", "1875.0");
        for (int i = 20; i >= 1; i--) {
            JsonObject o = new JsonObject();
            o.addProperty("index", i);
            o.addProperty("outlet_type", i <= 4 ? 1 : 0);
            o.addProperty("name", i == 3 ? "" : " Port " + i + " ");
            o.addProperty("relay_state", i != 2);
            if (i > 4) {
                o.addProperty("outlet_power", i == 20 ? "0.000" : "25.500");
                o.addProperty("outlet_current", "0.231");
                o.addProperty("outlet_voltage", "117.5");
                o.addProperty("outlet_power_factor", "0.940");
            }
            rows.add(o);
        }
        raw.add("outlet_table", rows);
    }

    private UniFiDevice device() {
        return java.util.Objects
                .requireNonNull(new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                        .create().fromJson(raw, UniFiDevice.class));
    }

    @Test
    void mapsByIndex() {
        var values = UniFiPduThingHandler.snapshot(device(), now);
        assertEquals(108, values.size());
        assertEquals("Online", String.valueOf(values.get("status")));
        assertEquals("Port 5", String.valueOf(values.get("outlet05-name")));
        assertEquals("USB 3", String.valueOf(values.get("outlet03-name")));
        assertEquals("OFF", String.valueOf(values.get("outlet02-relay")));
        assertFalse(values.containsKey("outlet02-power"));
        assertEquals("0 W", String.valueOf(values.get("outlet20-power")));
        assertEquals("0.231 A", String.valueOf(values.get("outlet05-current")));
        assertEquals("117.5 V", String.valueOf(values.get("outlet05-voltage")));
        assertEquals("717.25 W", String.valueOf(values.get("total")));
    }

    @Test
    void rejectsStaleAndRecovers() {
        var d = device();
        assertEquals(1, UniFiPduThingHandler.snapshot(null, now).size());
        assertEquals(1, UniFiPduThingHandler.snapshot(d, now.plusSeconds(121)).size());
        assertEquals(1, UniFiPduThingHandler.snapshot(d, now.minusSeconds(11)).size());
        raw.addProperty("state", 0);
        assertEquals(1, UniFiPduThingHandler.snapshot(device(), now).size());
        assertEquals(108, UniFiPduThingHandler.snapshot(d, now).size());
    }

    @Test
    void isolatesMalformedSamples() {
        for (String v : new String[] { "NaN", "-1", "Infinity", "", "abc" }) {
            rows.get(0).getAsJsonObject().addProperty("outlet_power", v);
            var values = UniFiPduThingHandler.snapshot(device(), now);
            assertSame(UnDefType.UNDEF, values.get("outlet20-power"));
            assertEquals("Partial", String.valueOf(values.get("status")));
            assertEquals("25.5 W", String.valueOf(values.get("outlet19-power")));
        }
    }

    @Test
    void rejectsAmbiguousIdentity() {
        rows.get(0).getAsJsonObject().addProperty("index", 19);
        assertEquals(1, UniFiPduThingHandler.snapshot(device(), now).size());
        rows.remove(0);
        assertEquals(1, UniFiPduThingHandler.snapshot(device(), now).size());
    }

    @Test
    void confirmationIsSingleUseAndScopedToOutletAndAction() throws Exception {

        var host = mock(Thing.class);
        var id = new ThingUID("unifi:pduPro:home:rack");
        when(host.getUID()).thenReturn(id);
        var cb = mock(ThingHandlerCallback.class);
        var handler = new UniFiPduThingHandler(host);
        handler.setCallback(cb);
        var config = new UniFiPduThingHandler.Config();
        config.macAddress = "aa:bb:cc:dd:ee:ff";
        assertTrue(handler.initialize(config));
        var c = mock(UniFiController.class);
        var cache = mock(UniFiControllerCache.class);
        var device = mock(UniFiDevice.class);
        var now = Instant.now();
        when(device.getLastSeen()).thenReturn(now);
        when(c.getCache()).thenReturn(cache);
        when(cache.getDevice(config.macAddress)).thenReturn(device);
        when(c.setPduOutlet(any(), anyInt(), anyBoolean(), any())).thenReturn(true);
        when(c.cyclePduOutlet(any(), anyInt(), any())).thenReturn(true);
        Map<String, State> state = new HashMap<>();
        state.put("status", new StringType("Online"));
        state.put("seen", new DateTimeType(now));
        for (int i = 1; i <= 20; i++) {
            var key = String.format(java.util.Locale.ROOT, "outlet%02d-", i);
            var sw = new ChannelUID(id, key + "relay");
            var unlock = new ChannelUID(id, key + "unlock");
            state.put(key + "relay", OnOffType.ON);
            state.put(key + "name", new StringType("Outlet " + i));
            var cycle = new ChannelUID(id, key + "cycle");
            var request = new StringType("REQUEST");
            var confirm = new StringType("CONFIRM");
            var cancel = new StringType("CANCEL");
            assertFalse(handler.handleCommand(c, state, cycle, confirm));
            assertTrue(handler.handleCommand(c, state, cycle, request));
            assertTrue(handler.handleCommand(c, state, cycle, cancel));
            assertFalse(handler.handleCommand(c, state, cycle, confirm));
            assertTrue(handler.handleCommand(c, state, cycle, request));
            assertFalse(handler.handleCommand(c, state, sw, OnOffType.OFF));
            assertTrue(handler.handleCommand(c, state, unlock, OnOffType.ON));
            assertFalse(handler.handleCommand(c, state, cycle, confirm));
            assertTrue(handler.handleCommand(c, state, cycle, request));
            assertFalse(handler.handleCommand(c, state,
                    new ChannelUID(id, i != 1 ? "outlet01-cycle" : "outlet02-cycle"), confirm));
            assertFalse(handler.handleCommand(c, state, cycle, confirm));
            assertTrue(handler.handleCommand(c, state, cycle, request));
            assertTrue(handler.handleCommand(c, state, cycle, confirm));
            assertFalse(handler.handleCommand(c, state, cycle, confirm));
            assertFalse(handler.handleCommand(c, state, cycle, request));
            verify(c, times(1)).cyclePduOutlet(eq(device), eq(i), any());
            assertFalse(handler.handleCommand(c, state, sw, OnOffType.OFF));
            assertTrue(handler.handleCommand(c, state, unlock, OnOffType.ON));
            assertTrue(handler.handleCommand(c, state, unlock, OnOffType.OFF));
            assertFalse(handler.handleCommand(c, state, sw, OnOffType.OFF));
            assertTrue(handler.handleCommand(c, state, unlock, OnOffType.ON));
            assertFalse(handler.handleCommand(c, state,
                    new ChannelUID(id, i != 1 ? "outlet01-relay" : "outlet02-relay"), OnOffType.OFF));
            assertFalse(handler.handleCommand(c, state, sw, OnOffType.OFF));
            assertTrue(handler.handleCommand(c, state, unlock, OnOffType.ON));
            assertTrue(handler.handleCommand(c, state, sw, OnOffType.OFF));
            assertFalse(handler.handleCommand(c, state, sw, OnOffType.OFF));
            state.put(key + "relay", OnOffType.OFF);
            assertTrue(handler.handleCommand(c, state, sw, OnOffType.ON));
            verify(c, times(1)).setPduOutlet(eq(device), eq(i), eq(true), any());
            verify(c, times(1)).setPduOutlet(eq(device), eq(i), eq(false), any());
        }
        verify(c, times(20)).cyclePduOutlet(any(), anyInt(), any());
        verify(c, times(40)).setPduOutlet(any(), anyInt(), anyBoolean(), any());
    }
}
