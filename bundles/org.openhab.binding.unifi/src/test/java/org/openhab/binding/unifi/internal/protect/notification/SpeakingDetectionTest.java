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

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.storage.Storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Exercises detection changes against an isolated controller and restartable journal.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class SpeakingDetectionTest implements SpeakingDetection.Access {
    private static final String MAC = "000000000001";
    private static final String SECOND = "000000000002";
    private static final String ID = "000000000000000000000001";
    private final Map<String, String> journal = new HashMap<>();
    private final Storage<String> storage = new Storage<String>() {
        @Override
        public @Nullable String get(String k) {
            return journal.get(k);
        }

        @Override
        public @Nullable String put(String k, @Nullable String v) {
            return v == null ? journal.remove(k) : journal.put(k, v);
        }

        @Override
        public @Nullable String remove(String k) {
            return journal.remove(k);
        }

        @Override
        public boolean containsKey(String k) {
            return journal.containsKey(k);
        }

        @Override
        public Collection<String> getKeys() {
            return journal.keySet();
        }

        @Override
        public Collection<String> getValues() {
            return journal.values();
        }
    };
    private final JsonArray data = new JsonArray();
    private boolean armed = true;
    private int writes;
    private boolean drop;
    private boolean lose;

    SpeakingDetectionTest() {
        for (int i = 1; i <= 3; i++) {
            var row = JsonParser
                    .parseString(
                            """
                                    {"isAdopted":true,"isConnected":true,"state":"CONNECTED",
                                    "smartDetectSettings":{"audioTypes":["alrmSmoke","alrmCmonx","alrmBabyCry","alrmSpeak","smoke_cmonx"],"objectTypes":["person"]},
                                    "featureFlags":{"smartDetectAudioTypes":["alrmSmoke","alrmCmonx","alrmBabyCry","alrmSpeak"]}}
                                    """)
                    .getAsJsonObject();
            row.addProperty("id", ID.substring(0, 23) + i);
            row.addProperty("mac", MAC.substring(0, 11) + i);
            if (i == 2) {
                row.getAsJsonObject("smartDetectSettings").getAsJsonArray("audioTypes").remove(3);
            }
            data.add(row);
        }
    }

    private SpeakingDetection controller() {
        return new SpeakingDetection(storage, Set.of(MAC, SECOND));
    }

    @Override
    public JsonArray cameras() {
        return data.deepCopy();
    }

    @Override
    public boolean active() {
        return armed;
    }

    @Override
    public void update(String id, JsonObject body) throws Exception {
        assertEquals(ID, id);
        assertEquals(Set.of("smartDetectSettings"), body.keySet());
        var s = body.getAsJsonObject("smartDetectSettings");
        assertEquals(Set.of("audioTypes"), s.keySet());
        assertTrue(journal.containsKey(MAC));
        writes++;
        if (drop) {
            throw new java.io.IOException();
        }
        var audio = s.getAsJsonArray("audioTypes");
        assertEquals(JsonParser.parseString(armed ? "[\"alrmSmoke\",\"alrmCmonx\",\"alrmBabyCry\"]"
                : "[\"alrmSmoke\",\"alrmCmonx\",\"alrmBabyCry\",\"alrmSpeak\"]"), audio);
        data.get(0).getAsJsonObject().getAsJsonObject("smartDetectSettings").add("audioTypes", audio);
        if (lose) {
            throw new java.io.IOException();
        }
    }

    @Test
    void pauseRestartAndRestore() throws Exception {
        var outside = data.get(2).deepCopy();
        var quiet = data.get(1).deepCopy();
        assertEquals(new SpeakingDetection.Status(0, 1, true), controller().reconcile(this, true, true));
        controller().reconcile(this, true, true);
        armed = false;
        assertEquals(new SpeakingDetection.Status(1, 0, true), controller().reconcile(this, false, true));
        controller().reconcile(this, false, true);
        assertEquals(2, writes);
        assertEquals(outside, data.get(2));
        assertEquals(quiet, data.get(1));
    }

    @Test
    void readOnly() throws Exception {
        assertFalse(controller().reconcile(this, true, false).synced());
        assertEquals(0, writes);
    }

    @Test
    void transition() {
        armed = false;
        assertThrows(IllegalStateException.class, () -> controller().reconcile(this, true, true));
        assertEquals(0, writes);
    }

    @Test
    void incomplete() {
        data.remove(1);
        assertThrows(IllegalStateException.class, () -> controller().reconcile(this, true, true));
        assertEquals(0, writes);
    }

    @Test
    void uncertain() {
        drop = true;
        assertThrows(java.io.IOException.class, () -> controller().reconcile(this, true, true));
        assertThrows(IllegalStateException.class, () -> controller().reconcile(this, true, true));
        assertEquals(1, writes);
    }

    @Test
    void lostReceipt() throws Exception {
        lose = true;
        assertThrows(java.io.IOException.class, () -> controller().reconcile(this, true, true));
        lose = false;
        assertTrue(controller().reconcile(this, true, true).synced());
        assertEquals(1, writes);
        armed = false;
        assertEquals(0, controller().reconcile(this, false, true).held());
    }

    @Test
    void replacement() throws Exception {
        controller().reconcile(this, true, true);
        data.get(0).getAsJsonObject().addProperty("id", "ffffffffffffffffffffffff");
        armed = false;
        assertThrows(IllegalStateException.class, () -> controller().reconcile(this, false, true));
        assertEquals(1, writes);
    }

    @Test
    void incompatible() {
        data.get(0).getAsJsonObject().getAsJsonObject("featureFlags").getAsJsonArray("smartDetectAudioTypes").remove(0);
        assertThrows(IllegalStateException.class, () -> controller().reconcile(this, true, true));
        assertEquals(0, writes);
    }
}
