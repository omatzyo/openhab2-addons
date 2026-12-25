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
package org.openhab.binding.unifi.internal.network.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.http.HttpMethod;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.api.UniFiSession;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiDevice;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiSite;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Exercises native outlet request construction without a physical relay.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault

class UniFiPduRequestTest {
    private final UniFiDevice expected = mock(UniFiDevice.class);
    private final JsonObject raw = new JsonObject();
    private final JsonArray rows = new JsonArray();
    private final JsonArray overrides = new JsonArray();
    private final String ident = "0123456789abcdef01234567";
    private final Instant now = Instant.now();

    UniFiPduRequestTest() {
        UniFiSite site = mock(UniFiSite.class);
        when(site.getName()).thenReturn("default");
        when(expected.getSite()).thenReturn(site);
        when(expected.getId()).thenReturn(ident);
        when(expected.getModel()).thenReturn("USPPDUP");
        when(expected.getMac()).thenReturn("aa:bb:cc:dd:ee:ff");
        raw.addProperty("_id", ident);
        raw.addProperty("mac", expected.getMac());
        raw.addProperty("model", "USPPDUP");
        raw.addProperty("last_seen", now.getEpochSecond());
        raw.addProperty("state", 1);
        raw.addProperty("adopted", true);
        raw.addProperty("outlet_enabled", true);
        for (int i = 20; i >= 1; i--) {
            JsonObject o = new JsonObject();
            o.addProperty("index", i);
            o.addProperty("name", "Port " + i);
            o.addProperty("relay_state", true);
            o.addProperty("cycle_enabled", false);
            overrides.add(o.deepCopy());
            o.addProperty("outlet_type", i <= 4 ? 1 : 0);
            rows.add(o);
        }
        raw.add("outlet_table", rows);
        raw.add("outlet_overrides", overrides);
        when(expected.getOutletOverrides()).thenReturn(overrides.deepCopy());
    }

    @Test
    void setEveryOutletAndRestore() {
        for (int i = 1; i <= 20; i++) {
            JsonArray changed = Objects.requireNonNull(UniFiController.preparePduChange(expected, raw, i, false, now));
            JsonObject target = changed.get(20 - i).getAsJsonObject();
            assertFalse(target.get("relay_state").getAsBoolean());
            target.addProperty("relay_state", true);
            assertEquals(overrides, changed);
            JsonObject o = overrides.get(20 - i).getAsJsonObject();
            JsonObject r = rows.get(20 - i).getAsJsonObject();
            o.addProperty("relay_state", false);
            r.addProperty("relay_state", false);
            when(expected.getOutletOverrides()).thenReturn(overrides.deepCopy());
            assertEquals(changed, UniFiController.preparePduChange(expected, raw, i, true, now));
            o.addProperty("relay_state", true);
            r.addProperty("relay_state", true);
            when(expected.getOutletOverrides()).thenReturn(overrides.deepCopy());
        }
    }

    @Test
    void refuseIncompleteOrStale() {
        assertNull(UniFiController.preparePduChange(expected, raw, 2, false, now.plusSeconds(91)));
        assertNull(UniFiController.preparePduChange(expected, raw, 2, true, now));
        rows.get(3).getAsJsonObject().addProperty("relay_state", false);
        assertNull(UniFiController.preparePduChange(expected, raw, 2, false, now));
        rows.get(3).getAsJsonObject().addProperty("relay_state", true);
        overrides.get(3).getAsJsonObject().addProperty("name", "changed");
        assertNull(UniFiController.preparePduChange(expected, raw, 2, false, now));
        rows.remove(3);
        assertNull(UniFiController.preparePduChange(expected, raw, 2, false, now));
    }

    @Test
    void renderedRequest() throws UniFiException {
        var controller = new UniFiController(mock(HttpClient.class), mock(UniFiSession.class), true, 5);
        try (var requests = mockConstruction(UniFiControllerRequest.class, (request, context) -> {
            if (context.arguments().get(4) == HttpMethod.GET) {
                when(request.execute()).thenReturn(new JsonObject[] { raw });
            }
        })) {
            assertTrue(controller.setPduOutlet(expected, 7, false, now.plusSeconds(10)));
            assertEquals(2, requests.constructed().size());
            verify(requests.constructed().get(0)).setAPIPath("/api/s/default/stat/device");
            var put = requests.constructed().get(1);
            verify(put).setAPIPath("/api/s/default/rest/device/" + ident);
            var changed = overrides.deepCopy();
            changed.get(13).getAsJsonObject().addProperty("relay_state", false);
            verify(put).setBodyParameter("outlet_overrides", changed);
            verify(put, times(1)).execute();
        }
    }

    @Test
    void cycleUsesOnlyDeviceManager() throws UniFiException {
        var controller = new UniFiController(mock(HttpClient.class), mock(UniFiSession.class), true, 5);
        try (var requests = mockConstruction(UniFiControllerRequest.class, (request, context) -> {
            if (context.arguments().get(4) == HttpMethod.GET) {
                when(request.execute()).thenReturn(new JsonObject[] { raw });
            } else {
                assertEquals(HttpMethod.POST, context.arguments().get(4));
            }
        })) {
            for (int i = 1; i <= 20; i++) {
                assertTrue(controller.cyclePduOutlet(expected, i, now.plusSeconds(20)));
                var post = requests.constructed().get(i * 2 - 1);
                verify(post).setAPIPath("/api/s/default/cmd/devmgr");
                verify(post).setBodyParameter("mac", expected.getMac());
                verify(post).setBodyParameter("cmd", "outlet-ctl");
                verify(post).setBodyParameter("outlet_table", java.util.List.of(java.util.Map.of("index", i)));
                verify(post, times(1)).execute();
                verifyNoMoreInteractions(post);
            }
            assertEquals(40, requests.constructed().size());
            assertFalse(controller.cyclePduOutlet(expected, 1, now.minusSeconds(1)));
            assertEquals(40, requests.constructed().size());
            raw.remove("outlet_overrides");
            assertFalse(controller.cyclePduOutlet(expected, 1, now.plusSeconds(20)));
            assertEquals(41, requests.constructed().size());
        }
    }
}
