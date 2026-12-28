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

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jdt.annotation.NonNullByDefault;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Validates a complete set of notification-only speech rules before any change.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class SpeakingPolicy {
    static final String EVENT = "protect:activity.audioAlarmSpeak";
    static final String SCOPE = "scope_all_smart_cameras_with_microphone";
    static final String ALL = "ALL_ITEMS";
    static final String UUID_PATTERN = "[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}";
    private final String profile;
    private final String shared;
    private final Set<String> selected;
    private final Set<String> retained;

    SpeakingPolicy(String profile, String shared, String selected, String retained) {
        this.profile = profile;
        this.shared = shared;
        this.selected = cameras(selected);
        this.retained = cameras(retained);
        require(profile.matches(UUID_PATTERN) && shared.matches(UUID_PATTERN)
                && Collections.disjoint(this.selected, this.retained));
    }

    private static Set<String> cameras(String list) {
        Set<String> result = new TreeSet<>();
        for (String mac : list.split(",", -1)) {
            String key = mac.trim().toUpperCase(Locale.ROOT);
            require(key.matches("[0-9A-F]{12}") && result.add(key));
        }
        require(!result.isEmpty() && result.size() <= 64);
        return result;
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("Invalid Protect notification configuration or response");
        }
    }

    private static JsonObject one(JsonArray values) {
        require(values.size() == 1);
        return values.get(0).getAsJsonObject();
    }

    private static boolean flag(JsonObject obj, String key) {
        if (!obj.has(key)) {
            return false;
        }
        require(obj.getAsJsonPrimitive(key).isBoolean());
        return obj.get(key).getAsBoolean();
    }

    boolean active(JsonArray profiles, Set<String> ids) {
        boolean found = false;
        boolean active = false;
        int armed = 0;
        for (JsonElement element : profiles) {
            JsonObject row = element.getAsJsonObject();
            String state = row.get("state").getAsString();
            require(("armed".equals(state) || "disarmed".equals(state))
                    && (!row.has("active_breach_id") || row.get("active_breach_id").isJsonNull()));
            if ("armed".equals(state)) {
                armed++;
            }
            for (JsonElement id : row.getAsJsonArray("alarm_ids")) {
                require(!ids.contains(id.getAsString()));
            }
            if (profile.equals(row.get("id").getAsString())) {
                require(!found);
                found = true;
                active = "armed".equals(state);
            }
        }
        require(found && armed <= 1);
        return active;
    }

    record Snapshot(Map<String, Boolean> paused, String sharedId, boolean restricted, JsonObject sharedBody,
            Set<String> ids, int recipients, Map<String, JsonObject> definitions) {
        int count() {
            return (int) paused.values().stream().filter(Boolean.TRUE::equals).count();
        }

        boolean matches(boolean target) {
            return target == restricted && paused.values().stream().allMatch(value -> value == target);
        }
    }

    private static boolean speaking(JsonObject row) {
        for (JsonElement group : row.getAsJsonArray("trigger_categories")) {
            for (JsonElement trigger : group.getAsJsonObject().getAsJsonArray("triggers")) {
                if (EVENT.equals(trigger.getAsJsonObject().get("id").getAsString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static JsonArray group(String id) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", id);
        JsonArray inner = new JsonArray();
        inner.add(obj);
        JsonArray outer = new JsonArray();
        outer.add(inner);
        return outer;
    }

    Snapshot inspect(JsonArray rules) {
        Set<String> recipients = new HashSet<>();
        Set<String> ids = new HashSet<>();
        Map<String, Boolean> paused = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        Set<String> keep = new TreeSet<>();
        Map<String, JsonObject> definitions = new HashMap<>();
        boolean restricted = false;
        JsonObject body = new JsonObject();
        for (JsonElement element : rules) {
            JsonObject row = element.getAsJsonObject();
            if (!speaking(row)) {
                continue;
            }
            String id = row.get("id").getAsString();
            require(id.matches(UUID_PATTERN) && ids.add(id));
            require(Set.of("id", "title", "trigger_categories", "action_categories", "scope", "stats", "author",
                    "created_at", "updated_at", "editor", "is_paused").containsAll(row.keySet()));
            JsonObject trigger = one(one(row.getAsJsonArray("trigger_categories")).getAsJsonArray("triggers"));
            JsonObject action = one(one(row.getAsJsonArray("action_categories")).getAsJsonArray("actions"));
            require(EVENT.equals(trigger.get("id").getAsString())
                    && "protect:notify".equals(action.get("id").getAsString()));
            require(!trigger.has("data") && !trigger.has("target_ids") && !trigger.has("precondition_config")
                    && !action.has("target_ids") && !action.has("precondition_config"));
            JsonObject data = action.getAsJsonObject("data");
            require(data.keySet().equals(Set.of("receivers", "is_critical")) && !flag(data, "is_critical"));
            JsonArray users = data.getAsJsonArray("receivers");
            require(users.size() > 0);
            users.forEach(user -> recipients.add(user.getAsString()));
            JsonObject scope = row.getAsJsonObject("scope");
            require(scope.keySet().equals(Set.of("mode", "data")) && "include".equals(scope.get("mode").getAsString())
                    && scope.getAsJsonObject("data").keySet().equals(Set.of(SCOPE)));
            JsonArray devices = scope.getAsJsonObject("data").getAsJsonArray(SCOPE);
            JsonObject stable = new JsonObject();
            stable.add("title", row.get("title"));
            stable.add("notify", data);
            definitions.put(id, stable);
            if (shared.equals(id)) {
                require(!flag(row, "is_paused"));
                Set<String> current = new HashSet<>();
                devices.forEach(device -> require(current.add(device.getAsString().toUpperCase(Locale.ROOT))));
                restricted = current.equals(retained);
                require(restricted || current.equals(Set.of(ALL)));
                body.add("title", row.get("title"));
                body.add("scope", scope.deepCopy());
                body.add("triggers_data", group(EVENT));
                JsonArray actions = group("protect:notify");
                one(actions.get(0).getAsJsonArray()).add("data", data.deepCopy());
                body.add("actions_data", actions);
            } else {
                require(devices.size() == 1);
                String device = devices.get(0).getAsString();
                String mac = device.toUpperCase(Locale.ROOT);
                require(seen.add(mac));
                stable.addProperty("camera", device);
                if (selected.contains(mac)) {
                    paused.put(id, flag(row, "is_paused"));
                } else {
                    require(retained.contains(mac));
                    keep.add(device);
                    stable.addProperty("paused", flag(row, "is_paused"));
                }
            }
        }
        require(ids.contains(shared) && paused.size() == selected.size() && keep.size() == retained.size());
        JsonArray replacement = new JsonArray();
        if (restricted) {
            replacement.add(ALL);
        } else {
            keep.forEach(replacement::add);
        }
        body.getAsJsonObject("scope").getAsJsonObject("data").add(SCOPE, replacement);
        return new Snapshot(paused, shared, restricted, body, ids, recipients.size(), definitions);
    }
}
