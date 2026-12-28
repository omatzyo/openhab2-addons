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
package org.openhab.binding.unifi.internal.protect.notification;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Offline exercises for notification membership and scope changes.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class SpeakingPolicyTest {
    private static final String PROFILE = "00000000-0000-4000-8000-000000000000";
    private static final String SHARED = "00000000-0000-4000-8000-000000000001";
    private static final String ROOM = "00000000-0000-4000-8000-000000000002";
    private static final String OUT = "00000000-0000-4000-8000-000000000003";
    private static final String FIRST = "000000000001";
    private static final String SECOND = "000000000002";
    private final SpeakingPolicy policy = new SpeakingPolicy(PROFILE, SHARED, FIRST, SECOND);

    private static JsonObject rule(String id, String camera, boolean paused) {
        return JsonParser.parseString(
                """
                        {"title":"Speech","id":"%s","is_paused":%s,
                         "scope":{"mode":"include","data":{"scope_all_smart_cameras_with_microphone":["%s"]}},
                         "trigger_categories":[{"triggers":[{"id":"protect:activity.audioAlarmSpeak"}]}],
                         "action_categories":[{"actions":[{"id":"protect:notify","data":{"is_critical":false,"receivers":["one","two"]}}]}]}
                        """
                        .formatted(id, paused, camera))
                .getAsJsonObject();
    }

    private static JsonArray rows(boolean active) {
        JsonArray rules = new JsonArray();
        rules.add(rule(SHARED, active ? SECOND : "ALL_ITEMS", false));
        rules.add(rule(ROOM, FIRST, active));
        rules.add(rule(OUT, SECOND, false));
        return rules;
    }

    @Test
    void restrictAndRestore() {
        var normal = policy.inspect(rows(false));
        var quiet = policy.inspect(rows(true));
        assertTrue(normal.matches(false));
        assertTrue(quiet.matches(true));
        assertEquals(normal.definitions(), quiet.definitions());
        assertEquals(2, quiet.recipients());
        assertEquals(Set.of(ROOM), quiet.paused().keySet());
        assertEquals(rows(true).get(0).getAsJsonObject().get("scope"), normal.sharedBody().get("scope"));
        assertEquals(rows(false).get(0).getAsJsonObject().get("scope"), quiet.sharedBody().get("scope"));
        assertEquals(2, normal.sharedBody().getAsJsonArray("actions_data").get(0).getAsJsonArray().get(0)
                .getAsJsonObject().getAsJsonObject("data").getAsJsonArray("receivers").size());
    }

    @Test
    void interruptedChangeIsVisible() {
        var rules = rows(false);
        rules.set(1, rule(ROOM, FIRST, true));
        var partial = policy.inspect(rules);
        assertFalse(partial.matches(false));
        assertFalse(partial.matches(true));
        assertEquals(1, partial.count());
    }

    @Test
    void refusesUnexpectedMembership() {
        var rules = rows(false);
        rules.remove(2);
        assertThrows(IllegalArgumentException.class, () -> policy.inspect(rules));
        rules.add(rule(OUT, FIRST, false));
        assertThrows(IllegalArgumentException.class, () -> policy.inspect(rules));
        assertThrows(IllegalArgumentException.class, () -> new SpeakingPolicy(PROFILE, SHARED, FIRST, FIRST));
    }

    @Test
    void refusesOtherActions() {
        var rules = rows(false);
        var action = rules.get(1).getAsJsonObject().getAsJsonArray("action_categories").get(0).getAsJsonObject()
                .getAsJsonArray("actions").get(0).getAsJsonObject();
        action.addProperty("id", "protect:sound.siren");
        assertThrows(IllegalArgumentException.class, () -> policy.inspect(rules));
        action.addProperty("id", "protect:notify");
        action.getAsJsonObject("data").addProperty("is_critical", true);
        assertThrows(IllegalArgumentException.class, () -> policy.inspect(rules));
    }

    @Test
    void confirmsProfileAndRejectsBreachOrLinkedRules() {
        var data = JsonParser.parseString("""
                [{"id":"%s","state":"armed","alarm_ids":[]}]
                """.formatted(PROFILE)).getAsJsonArray();
        assertTrue(policy.active(data, Set.of(ROOM)));
        var p = data.get(0).getAsJsonObject();
        p.addProperty("state", "breached");
        assertThrows(IllegalArgumentException.class, () -> policy.active(data, Set.of(ROOM)));
        p.addProperty("state", "disarmed");
        assertFalse(policy.active(data, Set.of(ROOM)));
        p.getAsJsonArray("alarm_ids").add(ROOM);
        assertThrows(IllegalArgumentException.class, () -> policy.active(data, Set.of(ROOM)));
    }
}
