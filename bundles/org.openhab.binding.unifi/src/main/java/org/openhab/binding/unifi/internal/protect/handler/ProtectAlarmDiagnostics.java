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

import static org.openhab.binding.unifi.internal.protect.handler.ProtectTelemetry.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.State;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Read-only projection of Protect alarm routes. Never publish identities of recipients or integration credentials.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class ProtectAlarmDiagnostics {
    private ProtectAlarmDiagnostics() {
    }

    record Snapshot(@Nullable JsonArray integrations, @Nullable JsonArray profiles, @Nullable JsonArray alarms,
            @Nullable JsonArray pending) {
        Map<String, State> states(String profileId) {
            Map<String, State> states = new HashMap<>();
            if (pending != null)
                states.put("dispatch-pending", new DecimalType(pending.size()));
            if (integrations == null)
                return states;
            JsonObject service = null;
            for (var raw : integrations) {
                if (!raw.isJsonObject())
                    return states;
                var row = raw.getAsJsonObject();
                if ("noonlight".equals(string(row, "vendor")) && "protect".equals(string(row, "unifiApplication"))) {
                    if (service != null)
                        return states;
                    service = row;
                }
            }
            if (service == null)
                return states;
            var id = string(service, "id");
            String status = string(service, "status");
            if (id.isBlank() || !status.matches("[a-zA-Z_-]{1,32}") || "unknown".equals(status))
                return states;
            states.put("monitoring-status", new StringType(status));
            states.put("monitoring-refresh", new DateTimeType(Instant.now()));
            String mode = string(service, "vendorDetails.mode");
            if (mode.matches("[a-zA-Z_-]{1,32}"))
                states.put("monitoring-mode", new StringType(mode));
            if (profiles != null) {
                var matching = profiles.asList().stream()
                        .filter(x -> x.isJsonObject() && profileId.equals(string(x.getAsJsonObject(), "id"))).toList();
                if (matching.size() == 1) {
                    var profile = matching.getFirst().getAsJsonObject();
                    var link = profile.get("dispatch_service");
                    String target = string(profile, "dispatch_service.id");
                    if (link != null && (link.isJsonNull() || !target.isBlank()))
                        states.put("monitoring-linked", OnOffType.from(id.equals(target)));
                }
            }
            var definitions = alarms;
            if (definitions != null) {
                for (String kind : List.of("smoke", "co")) {
                    try {
                        route(states, definitions, id, kind);
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        // Leave an unsupported route unknown without losing the other route.
                    }
                }
            }
            return states;
        }
    }

    private static JsonArray array(JsonObject row, String path) {
        var value = field(row, path);
        if (value == null || !value.isJsonArray())
            throw new IllegalArgumentException("Missing collection");
        return value.getAsJsonArray();
    }

    private static boolean triggered(JsonObject row, String type) {
        for (var group : array(row, "trigger_categories"))
            for (var trigger : array(group.getAsJsonObject(), "triggers"))
                if (type.equals(string(trigger.getAsJsonObject(), "id")))
                    return true;
        return false;
    }

    private static void route(Map<String, State> states, JsonArray rules, String id, String kind) {
        Set<String> references = new TreeSet<>();
        Set<String> actions = new TreeSet<>();
        Set<Integer> delays = new TreeSet<>();
        for (var raw : rules) {
            var row = raw.getAsJsonObject();
            if (yes(row, "is_paused") || !triggered(row, "protect:sensors." + kind))
                continue;
            var invalid = row.get("validation_failure");
            if (invalid != null && !invalid.isJsonNull() && !"false".equals(invalid.toString()))
                return;
            for (var group : array(row, "action_categories")) {
                for (var element : array(group.getAsJsonObject(), "actions")) {
                    var action = element.getAsJsonObject();
                    if (!"protect:dispatch.trigger".equals(string(action, "id")))
                        continue;
                    String destination = string(action, "data.alarmIntegrationId.variant");
                    if (destination.isBlank())
                        return;
                    if (!("noonlight:" + id).equals(destination) && !destination.equals(id))
                        continue;
                    if (!"include".equals(string(row, "scope.mode")))
                        return;
                    for (var sensor : array(row, "scope.data.scope_all_" + kind + "_sensors")) {
                        if (!sensor.isJsonPrimitive() || !sensor.getAsJsonPrimitive().isString()
                                || sensor.getAsString().isBlank())
                            return;
                        references.add(sensor.getAsString());
                    }
                    actions.add(string(action, "data.noResponseAction"));
                    String number = string(action, "data.confirmationWindow.primaryInput");
                    int multiplier = switch (string(action, "data.confirmationWindow.primarySelector")) {
                        case "minutes" -> 60;
                        case "seconds" -> 1;
                        default -> -1;
                    };
                    delays.add(multiplier > 0 && number.matches("[0-9]{1,5}") ? multiplier * Integer.parseInt(number)
                            : -1);
                }
            }
        }
        states.put(kind + "-dispatch-count", new DecimalType(references.size()));
        if (delays.size() == 1 && delays.iterator().next() >= 0)
            states.put(kind + "-dispatch-delay", new DecimalType(delays.iterator().next()));
        if (actions.size() == 1 && actions.iterator().next().matches("[a-zA-Z_-]{1,32}"))
            states.put(kind + "-no-response", new StringType(actions.iterator().next()));
    }

    record Coverage(Map<String, String> devices, JsonArray rules, Map<String, JsonObject> sensors,
            Map<String, String> cameraIds, Map<String, String> zoneIds) {
        Map<String, State> cameras(List<String> links, Map<String, String> groups) {
            Map<String, State> states = new HashMap<>();
            Set<String> paired = new TreeSet<>();
            Set<String> targets = new TreeSet<>();
            Set<String> detections = new TreeSet<>();
            Set<String> zones = new TreeSet<>();
            boolean complete = true;
            for (String group : groups.values()) {
                for (String id : group.split(",")) {
                    if (id.isEmpty())
                        continue;
                    var sensor = sensors.get(id);
                    if (sensor == null || !sensor.has("camera")) {
                        complete = false;
                        continue;
                    }
                    String camera = string(sensor, "camera");
                    if (!camera.isBlank())
                        paired.add(camera);
                    else if (!sensor.get("camera").isJsonNull())
                        complete = false;
                }
            }
            if (complete) {
                states.put("paired-cameras", new StringType(String.join(",", paired)));
                states.put("paired-camera-count", new DecimalType(paired.size()));
            }
            try {
                for (var raw : rules) {
                    var row = raw.getAsJsonObject();
                    if (!links.contains(string(row, "id")) || yes(row, "is_paused"))
                        continue;
                    var scope = field(row, "scope.data");
                    if (scope == null || !scope.isJsonObject())
                        return states;
                    for (String key : scope.getAsJsonObject().keySet()) {
                        if (!key.contains("camera"))
                            continue;
                        if (!Set.of("scope_all_smart_cameras_with_zones", "scope_all_cameras",
                                "scope_all_smart_cameras").contains(key))
                            return states;
                        for (var entry : array(row, "scope.data." + key)) {
                            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString())
                                return states;
                            var camera = cameraIds.get(entry.getAsString());
                            if (camera == null || camera.isBlank())
                                return states;
                            targets.add(camera);
                        }
                        for (var group : array(row, "trigger_categories")) {
                            for (var trigger : array(group.getAsJsonObject(), "triggers")) {
                                var name = string(trigger.getAsJsonObject(), "id");
                                if (name.matches("protect:(objects|activity|id)[.][a-zA-Z0-9.]+"))
                                    detections.add(name);
                            }
                        }
                    }
                }
                states.put("trigger-cameras", new StringType(String.join(",", targets)));
                states.put("trigger-camera-count", new DecimalType(targets.size()));
                states.put("camera-triggers", new StringType(String.join(",", detections)));
                if (complete) {
                    targets.addAll(paired);
                    for (String id : targets) {
                        String ids = zoneIds.get(id);
                        if (ids == null)
                            return states;
                        if (!ids.isBlank())
                            zones.add(id + "=" + ids);
                    }
                    states.put("camera-zones", new StringType(String.join(",", zones)));
                }
            } catch (IllegalStateException | IllegalArgumentException e) {
                // Camera scopes are optional and must not invalidate sensor coverage.
            }
            return states;
        }
    }
}
