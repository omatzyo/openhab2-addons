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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.storage.Storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Holds only the Speaking detectors that were enabled at the start of suppression.
 * Persist each intended change before dispatch so a restart can reconcile an uncertain response.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class SpeakingDetection {
    static final String SPEAK = "alrmSpeak";
    private final Storage<String> storage;
    private final Set<String> selected;

    interface Access {
        JsonArray cameras() throws Exception;

        boolean active() throws Exception;

        void update(String id, JsonObject body) throws Exception;
    }

    record Status(int enabled, int held, boolean synced) {
    }

    record Camera(String id, List<String> types, Set<String> supported, boolean writable) {
        JsonObject payload(boolean pause, int position) {
            require(writable && supported.contains(SPEAK));
            List<String> next = new ArrayList<>(types);
            if (pause) {
                require(next.remove(SPEAK));
            } else {
                require(!next.contains(SPEAK));
                next.add(Math.min(position, next.size()), SPEAK);
            }
            // Some consoles return a legacy alias that is rejected on PATCH.
            if (next.contains("alrmSmoke") && next.contains("alrmCmonx")) {
                next.remove("smoke_cmonx");
            }
            require(supported.containsAll(next));
            JsonArray audio = new JsonArray();
            next.forEach(audio::add);
            JsonObject settings = new JsonObject();
            settings.add("audioTypes", audio);
            JsonObject patch = new JsonObject();
            patch.add("smartDetectSettings", settings);
            return patch;
        }
    }

    SpeakingDetection(Storage<String> storage, Set<String> selected) {
        this.storage = storage;
        this.selected = Set.copyOf(selected);
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new IllegalStateException("Cannot confirm Protect Speaking detector state");
        }
    }

    private static List<String> strings(JsonArray data) {
        List<String> result = new ArrayList<>();
        for (JsonElement e : data) {
            require(e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() && !result.contains(e.getAsString()));
            result.add(e.getAsString());
        }
        return List.copyOf(result);
    }

    private static boolean flag(JsonObject data, String key) {
        require(data.getAsJsonPrimitive(key).isBoolean());
        return data.get(key).getAsBoolean();
    }

    private Map<String, Camera> inspect(JsonArray data) {
        Map<String, Camera> cameras = new HashMap<>();
        Set<String> ids = new HashSet<>();
        for (JsonElement element : data) {
            JsonObject row = element.getAsJsonObject();
            if (!flag(row, "isAdopted")) {
                continue;
            }
            String mac = row.get("mac").getAsString().toUpperCase(Locale.ROOT);
            String id = row.get("id").getAsString();
            require(ids.add(id));
            if (!selected.contains(mac)) {
                continue;
            }
            require(id.matches("[0-9a-f]{24}") && !cameras.containsKey(mac));
            boolean available = flag(row, "isConnected") && "CONNECTED".equals(row.get("state").getAsString())
                    && (!row.has("useGlobal") || row.get("useGlobal").isJsonNull() || !flag(row, "useGlobal"));
            var supported = strings(row.getAsJsonObject("featureFlags").getAsJsonArray("smartDetectAudioTypes"));
            var types = strings(row.getAsJsonObject("smartDetectSettings").getAsJsonArray("audioTypes"));
            cameras.put(mac, new Camera(id, types, Set.copyOf(supported), available));
        }
        require(cameras.keySet().equals(selected) && selected.containsAll(storage.getKeys()));
        for (var entry : cameras.entrySet()) {
            String saved = storage.get(entry.getKey());
            if (saved != null) {
                require(saved.matches(entry.getValue().id() + ":[0-9]{1,5}:[PHR]"));
            }
        }
        return cameras;
    }

    private void remember(String mac, String value) {
        storage.put(mac, value);
        require(value.equals(storage.get(mac)));
    }

    private void clear(String mac) {
        storage.remove(mac);
        require(!storage.containsKey(mac));
    }

    Status reconcile(Access access, boolean pause, boolean write) throws Exception {
        var cameras = inspect(access.cameras());
        int enabled = 0;
        for (String mac : selected) {
            Camera camera = cameras.get(mac);
            if (camera == null) {
                throw new IllegalStateException();
            }
            int index = camera.types().indexOf(SPEAK);
            @Nullable
            String saved = storage.get(mac);
            if (write && (pause ? index >= 0 : saved != null && index < 0)) {
                // A pending operation in the same direction needs readback, never a blind repeat.
                require(saved == null || !saved.endsWith(pause ? ":P" : ":R"));
                int pos = saved == null ? index : Integer.parseInt(saved.split(":")[1]);
                JsonObject body = camera.payload(pause, pos);
                require(access.active() == pause);
                String key = camera.id() + ":" + pos;
                remember(mac, key + (pause ? ":P" : ":R"));
                access.update(camera.id(), body);
                cameras = inspect(access.cameras());
                Camera actual = cameras.get(mac);
                if (actual == null) {
                    throw new IllegalStateException();
                }
                Set<String> expected = new HashSet<>(
                        strings(body.getAsJsonObject("smartDetectSettings").getAsJsonArray("audioTypes")));
                Set<String> observed = new HashSet<>(actual.types());
                if (observed.contains("alrmSmoke") && observed.contains("alrmCmonx")) {
                    observed.remove("smoke_cmonx");
                }
                require(expected.equals(observed));
                index = actual.types().indexOf(SPEAK);
                saved = storage.get(mac);
            }
            if (write && saved != null) {
                if (!pause && index >= 0) {
                    clear(mac);
                } else if (pause && index < 0 && !saved.endsWith(":H")) {
                    remember(mac, saved.substring(0, saved.length() - 1) + "H");
                }
            }
            if (index >= 0) {
                enabled++;
            }
        }
        int held = storage.getKeys().size();
        require(access.active() == pause);
        return new Status(enabled, held, pause ? enabled == 0 : held == 0);
    }
}
