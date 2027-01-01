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
package org.openhab.binding.unifi.internal.protect.api.pub.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.ProtocolHandlers;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile.State;

import com.google.gson.Gson;

/**
 * Contract tests for the public Protect alarm profile endpoints, with no live HTTP transport.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
@Timeout(15)
class ExternalArmProfileTest {
    private static final String URL = "https://protect.invalid:443/proxy/protect/integration/v1/external/arm-profiles";
    private static final String PROFILE = """
            {"id":"profile-1","title":"Stay","alarm_ids":["a1"],"state":"disarmed","has_pin":false}
            """;
    private final Request request = mock(Request.class, RETURNS_SELF);
    private final ContentResponse response = mock(ContentResponse.class);

    @FunctionalInterface
    private interface Check {
        void run(UniFiProtectPublicClient api, HttpClient http) throws Exception;
    }

    private void withClient(Check check) throws Exception {
        HttpClient shared = mock(HttpClient.class);
        when(request.send()).thenReturn(response);
        when(response.getStatus()).thenReturn(200);
        try (var clients = mockConstruction(HttpClient.class, (http, context) -> {
            when(http.getProtocolHandlers()).thenReturn(mock(ProtocolHandlers.class));
            when(http.newRequest(any(URI.class))).thenReturn(request);
        });
                var sockets = mockConstruction(WebSocketClient.class);
                var api = new UniFiProtectPublicClient(shared, "protect.invalid", 443, new Gson(), "dummy",
                        mock(ScheduledExecutorService.class))) {
            check.run(api, clients.constructed().getFirst());
        }
    }

    @Test
    void scheduledPollsShareOneListAndRequireTheRequestedProfile() throws Exception {
        withClient((api, http) -> {
            String other = PROFILE.replace("profile-1", "profile-2").replace("disarmed", "armed");
            when(response.getContentAsString()).thenReturn("[" + PROFILE + "," + other + "]");
            assertEquals(State.DISARMED, api.pollExternalArmProfile("profile-1").state());
            assertEquals(State.ARMED, api.pollExternalArmProfile("profile-2").state());
            assertThrows(IOException.class, () -> api.pollExternalArmProfile("unknown"));
            verify(request, times(1)).send();
            verify(http).newRequest(URI.create(URL));
        });
    }

    @Test
    void failedReadIsNotReusedAndExplicitRequestsBypassPoll() throws Exception {
        withClient((api, http) -> {
            String armed = PROFILE.replace("disarmed", "armed");
            when(response.getContentAsString()).thenReturn("null", "[" + PROFILE + "]", "[" + armed + "]", armed,
                    "[" + armed + "]", PROFILE, "[" + PROFILE + "]");
            assertThrows(IOException.class, () -> api.pollExternalArmProfile("profile-1"));
            assertEquals(State.DISARMED, api.pollExternalArmProfile("profile-1").state());
            assertEquals(State.ARMED, api.listExternalArmProfiles().getFirst().state());
            assertEquals(State.ARMED, api.getExternalArmProfile("profile-1").state());
            assertEquals(State.ARMED, api.pollExternalArmProfile("profile-1").state());
            assertEquals(State.DISARMED, api.disarmExternalArmProfile("profile-1").state());
            assertEquals(State.DISARMED, api.pollExternalArmProfile("profile-1").state());
            verify(request, times(7)).send();
        });
    }

    @Test
    void failedCommandAlsoInvalidatesScheduledSnapshot() throws Exception {
        withClient((api, http) -> {
            when(response.getContentAsString()).thenReturn("[" + PROFILE + "]", "null",
                    "[" + PROFILE.replace("disarmed", "arming") + "]");
            api.pollExternalArmProfile("profile-1");
            assertThrows(IOException.class, () -> api.armExternalArmProfile("profile-1"));
            assertEquals(State.ARMING, api.pollExternalArmProfile("profile-1").state());
            verify(request, times(3)).send();
        });
    }

    @Test
    void actionWhileListIsInFlightSupersedesOldResponse() throws Exception {
        withClient((api, http) -> {
            String armed = PROFILE.replace("disarmed", "armed");
            when(response.getContentAsString()).thenAnswer(invocation -> {
                assertEquals(State.ARMED, api.armExternalArmProfile("profile-1").state());
                return "[" + PROFILE + "]";
            }).thenReturn(armed, "[" + armed + "]");
            assertThrows(IOException.class, () -> api.pollExternalArmProfile("profile-1"));
            assertEquals(State.ARMED, api.pollExternalArmProfile("profile-1").state());
            verify(request, times(3)).send();
        });
    }

    @Test
    void listAndReadProfiles() throws Exception {
        withClient((api, http) -> {
            when(response.getContentAsString()).thenReturn("[" + PROFILE + "]", PROFILE);
            ExternalArmProfile profile = api.listExternalArmProfiles().getFirst();
            assertEquals(List.of("a1"), profile.alarmIds());
            assertEquals(Boolean.FALSE, profile.hasPin());
            assertEquals(State.DISARMED, profile.state());
            assertEquals(profile, api.getExternalArmProfile("profile-1"));
            verify(http).newRequest(URI.create(URL));
            verify(http).newRequest(URI.create(URL + "/profile-1"));
            verify(request, times(2)).method(HttpMethod.GET);
        });
    }

    @Test
    void actionsReturnObservedStateWithoutAssumingSuccess() throws Exception {
        withClient((api, http) -> {
            when(response.getContentAsString()).thenReturn(PROFILE.replace("disarmed", "arming"), PROFILE);
            assertEquals(State.ARMING, api.armExternalArmProfile("profile-1").state());
            assertEquals(State.DISARMED, api.disarmExternalArmProfile("profile-1").state());
            verify(http).newRequest(URI.create(URL + "/profile-1/actions/arm"));
            verify(http).newRequest(URI.create(URL + "/profile-1/actions/disarm"));
            verify(request, times(2)).method(HttpMethod.POST);
            verify(request, times(2)).followRedirects(false);
            verify(request, times(2)).send();
            verify(request, never()).body(any());
        });
    }

    @Test
    void preserveEntryDelayAndBreachStates() throws Exception {
        withClient((api, http) -> {
            when(response.getContentAsString()).thenReturn(PROFILE.replace("disarmed", "armed"),
                    PROFILE.replace("disarmed", "breaching"), PROFILE.replace("disarmed", "breached"));
            assertEquals(State.ARMED, api.getExternalArmProfile("profile-1").state());
            assertEquals(State.BREACHING, api.getExternalArmProfile("profile-1").state());
            assertEquals(State.BREACHED, api.getExternalArmProfile("profile-1").state());
        });
    }

    @Test
    void rejectInvalidProfilesAndWrongIdentity() throws Exception {
        withClient((api, http) -> {
            for (String body : List.of("null", "invalid", PROFILE.replace("disarmed", "unknown"),
                    PROFILE.replace("alarm_ids", "missing"), PROFILE.replace("profile-1", "profile-2"))) {
                when(response.getContentAsString()).thenReturn(body);
                assertThrows(IOException.class, () -> api.getExternalArmProfile("profile-1"));
            }
            when(response.getContentAsString()).thenReturn("[" + PROFILE + "," + PROFILE + "]", "[null]");
            assertThrows(IOException.class, api::listExternalArmProfiles);
            assertThrows(IOException.class, api::listExternalArmProfiles);
        });
    }

    @Test
    void rejectUnsafeIdsBeforeSending() throws Exception {
        withClient((api, http) -> {
            for (String id : List.of("", "../other", "%2f", "one?x=two", "one#two")) {
                assertThrows(IllegalArgumentException.class, () -> api.disarmExternalArmProfile(id));
            }
            verify(request, never()).send();
        });
    }

    @Test
    void failedCommandIsNeitherRetriedNorLoggedWithBody() throws Exception {
        withClient((api, http) -> {
            when(response.getStatus()).thenReturn(400);
            IOException failure = assertThrows(IOException.class, () -> api.armExternalArmProfile("profile-1"));
            assertEquals("Protect arm profile request failed: HTTP 400", failure.getMessage());
            verify(response, never()).getContentAsString();
            verify(request).send();
        });
    }

    @Test
    void sirenOperationsUseDedicatedResourceAndNoReplay() throws Exception {
        withClient((api, http) -> {
            String root = "https://protect.invalid:443/proxy/protect/integration/v1/sirens/hall";
            when(response.getStatus()).thenReturn(204, 204, 200, 503);
            assertTrue(api.controlSiren("hall", "PLAY", 0, () -> true));
            assertTrue(api.controlSiren("hall", "STOP", 0, () -> true));
            assertTrue(api.controlSiren("hall", "VOLUME", 100, () -> true));
            assertThrows(IOException.class, () -> api.controlSiren("hall", "PLAY", 0, () -> true));
            verify(http, times(2)).newRequest(URI.create(root + "/play"));
            verify(http).newRequest(URI.create(root + "/stop"));
            verify(http).newRequest(URI.create(root));
            verify(request, times(3)).method(HttpMethod.POST);
            verify(request).method(HttpMethod.PATCH);
            verify(request, times(4)).followRedirects(false);
            verify(request, times(4)).send();
        });
    }

    @Test
    void sirenRejectsStaleOrInvalidWrites() throws Exception {
        withClient((api, http) -> {
            assertFalse(api.controlSiren("hall", "PLAY", 0, () -> false));
            assertThrows(IllegalArgumentException.class, () -> api.controlSiren("hall/other", "PLAY", 0, () -> true));
            assertThrows(IllegalArgumentException.class, () -> api.controlSiren("hall", "VOLUME", 0, () -> true));
            assertThrows(IllegalArgumentException.class, () -> api.controlSiren("hall", "VOLUME", 101, () -> true));
            assertThrows(IllegalArgumentException.class, () -> api.controlSiren("hall", "UNKNOWN", 0, () -> true));
            verify(request, never()).send();
        });
    }
}
