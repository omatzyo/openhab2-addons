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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Computes one reversible assignment change from a complete, fresh alarm snapshot.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class ProfileSurfaces {
    enum Kind {
        HOLD,
        IDLE,
        VIEWER,
        NIGHT,
        ENROLL
    }

    enum Mode {
        PREVIEW,
        MANAGE
    }

    record Policy(Mode mode, String viewer, List<String> normal, List<String> specials, List<String> pads,
            boolean shared, boolean single, String credential) {
        Policy(Mode mode, String viewer, List<String> normal, List<String> specials, List<String> pads,
                boolean shared) {
            this(mode, viewer, normal, specials, pads, shared, false, "");
        }

        Policy {
            normal = List.copyOf(normal);
            specials = List.copyOf(specials);
            pads = List.copyOf(pads);
            require(!single || shared && !credential.isEmpty());
            require(credential.isEmpty() || shared && credential.matches("protect-pins-[a-zA-Z0-9_-]{1,45}"));
            require(normal.size() == 2 && !specials.isEmpty());
            var ids = new HashSet<String>();
            require(valid(viewer) && ids.add(viewer));
            for (var group : List.of(normal, specials, pads)) {
                for (String id : group)
                    require(valid(id) && ids.add(id));
            }
        }

        static boolean valid(String id) {
            return id.matches("[A-Za-z0-9_-]{1,96}");
        }

        static List<String> split(String value) {
            return value.isBlank() ? List.of() : Arrays.stream(value.split(",", -1)).map(String::trim).toList();
        }

        Set<String> profiles() {
            var ids = new HashSet<>(normal);
            ids.addAll(specials);
            return ids;
        }
    }

    record Profile(String phase, boolean pin, Set<String> interfaces, boolean testing) {
        Profile {
            interfaces = Set.copyOf(interfaces);
        }
    }

    record Panel(String mac, List<String> slots, boolean available) {
        Panel {
            slots = List.copyOf(slots);
        }
    }

    record Snapshot(Map<String, Profile> profiles, Panel viewer, Map<String, Panel> pads, boolean live) {
        Snapshot {
            profiles = Map.copyOf(profiles);
            pads = Map.copyOf(pads);
        }

        Profile profile(String key) {
            return java.util.Objects.requireNonNull(profiles.get(key));
        }
    }

    record Plan(Kind kind, String device, List<String> slots, String status) {
        Plan {
            slots = List.copyOf(slots);
        }

        static Plan hold(String status) {
            return new Plan(Kind.HOLD, "", List.of(), status);
        }

        static Plan idle(String status) {
            return new Plan(Kind.IDLE, "", List.of(), status);
        }

        boolean edit() {
            return kind != Kind.HOLD && kind != Kind.IDLE;
        }
    }

    static void require(boolean pass) {
        if (!pass)
            throw new IllegalArgumentException("Incomplete Protect assignment evidence");
    }

    private static boolean linked(Snapshot s, Panel panel) {
        return s.profiles.entrySet().stream()
                .allMatch(e -> e.getValue().interfaces.contains(panel.mac) == panel.slots.contains(e.getKey()));
    }

    private static boolean known(Policy policy, List<String> slots) {
        if (policy.single)
            return !slots.isEmpty() && policy.profiles().containsAll(slots) && slots.size() == Set.copyOf(slots).size()
                    && slots.stream().filter(policy.specials::contains).count() <= 1;
        return slots.size() == 2 && slots.containsAll(policy.normal) || slots.size() == 3
                && slots.containsAll(policy.normal) && slots.stream().filter(policy.specials::contains).count() == 1;
    }

    static Plan decide(Policy policy, Snapshot state) {
        if (!state.live || !policy.profiles().equals(state.profiles.keySet()))
            return Plan.hold("INCOMPLETE");
        String active = "";
        for (var e : state.profiles.entrySet()) {
            var profile = e.getValue();
            if (profile.testing)
                return Plan.hold("TEST_OR_BREACH");
            if ("disarmed".equals(profile.phase))
                continue;
            boolean countdown = policy.single
                    && (policy.normal.contains(e.getKey())
                            || (policy.specials.size() == 1 && policy.specials.contains(e.getKey())))
                    && "arming".equals(profile.phase) && profile.pin && policy.shared && state.pads.isEmpty();
            if ((!"armed".equals(profile.phase) && !countdown) || !active.isEmpty())
                return Plan.hold("TRANSITION_OR_ALARM");
            active = e.getKey();
        }
        if (!policy.single && policy.normal.contains(active))
            return Plan.idle("STANDARD_ARMED");
        if (!policy.single && policy.normal.stream().anyMatch(k -> !state.profile(k).pin))
            return Plan.hold("CHECK_BASE_PIN");
        var viewer = state.viewer;
        if (!viewer.available)
            return Plan.hold("VIEWER_OFFLINE");
        if (!known(policy, viewer.slots))
            return Plan.hold("LAYOUT_CONFLICT");
        if (!linked(state, viewer)) {
            // Protect can freeze the reverse direction during an app arm. Only the
            // existing special button may lack its backlink. Never infer PIN acceptance.
            if (!policy.single || !policy.shared || policy.specials.size() != 1 || !state.pads.isEmpty())
                return Plan.hold("ASSIGNMENT_MISMATCH");
            String special = policy.specials.get(0);
            var desired = new ArrayList<>(policy.normal);
            desired.add(special);
            boolean one = viewer.slots.equals(List.of(special));
            if ((!one && !viewer.slots.equals(desired)
                    && !viewer.slots.equals(List.of(special, policy.normal.get(0), policy.normal.get(1))))
                    || state.profile(special).interfaces.contains(viewer.mac)
                    || state.profiles.values().stream().anyMatch(p -> !p.pin || p.interfaces.isEmpty())
                    || policy.normal.stream().anyMatch(
                            k -> state.profile(k).interfaces.contains(viewer.mac) != viewer.slots.contains(k)))
                return Plan.hold("ASSIGNMENT_MISMATCH");
            if (active.isEmpty())
                return new Plan(Kind.VIEWER, policy.viewer, policy.normal, "RESTORE_VIEWER");
            if (!active.equals(special))
                return Plan.hold("ASSIGNMENT_MISMATCH");
            return one ? Plan.idle("SPECIAL_VIEWER_ONLY")
                    : new Plan(Kind.VIEWER, policy.viewer, List.of(special), "SHOW_ACTIVE_VIEWER");
        }
        boolean armed = !active.isEmpty();
        boolean show = policy.specials.contains(active);
        var desired = new ArrayList<>(policy.normal);
        if (policy.single && armed) {
            desired.clear();
            desired.add(active);
        } else if (show)
            desired.add(active);
        if (show && viewer.slots.stream().anyMatch(k -> policy.specials.contains(k) && !desired.contains(k)))
            return Plan.hold("UNEXPECTED_PROFILE");
        for (String id : desired) {
            if (!state.profile(id).pin) {
                if (!policy.shared)
                    return Plan.hold("PIN_REQUIRED");
                var interim = new ArrayList<>(viewer.slots);
                if (!interim.contains(id))
                    interim.add(id);
                return new Plan(Kind.ENROLL, id, interim, "RESTORE_PIN");
            }
        }
        if (policy.single && !viewer.slots.containsAll(desired)) {
            var interim = new ArrayList<>(viewer.slots);
            for (String id : desired)
                if (!interim.contains(id))
                    interim.add(id);
            return new Plan(Kind.VIEWER, policy.viewer, interim, "VERIFY_BEFORE_HIDE");
        }
        if ((policy.single || show) && !viewer.slots.equals(desired))
            return new Plan(Kind.VIEWER, policy.viewer, desired,
                    armed ? (policy.single ? "ACTIVE_ONLY" : "SHOW_SPECIAL") : "RESTORE_VIEWER");
        String stay = policy.normal.get(0), away = policy.normal.get(1);
        String night = show ? active : stay;
        boolean waiting = false;
        var addresses = new HashSet<String>();
        addresses.add(viewer.mac);
        for (String id : policy.pads) {
            Panel pad = state.pads.get(id);
            if (pad == null || !pad.available) {
                waiting = true;
                continue;
            }
            if (!addresses.add(pad.mac) || pad.slots.size() != 2 || !pad.slots.get(0).equals(away)
                    || !(pad.slots.get(1).equals(stay) || policy.specials.contains(pad.slots.get(1)))
                    || !linked(state, pad))
                return Plan.hold("KEYPAD_CONFLICT");
        }
        for (String id : policy.pads) {
            Panel pad = state.pads.get(id);
            if (pad != null && pad.available && !pad.slots.get(1).equals(night)) {
                if (!state.profile(night).pin || !state.profile(away).pin)
                    return Plan.hold("CHECK_BASE_PIN");
                if (show && !pad.slots.get(1).equals(stay))
                    return Plan.hold("KEYPAD_CONFLICT");
                return new Plan(Kind.NIGHT, id, List.of(away, night), show ? "SHOW_NIGHT" : "RESTORE_NIGHT");
            }
        }
        if (waiting)
            return Plan.hold("KEYPAD_OFFLINE");
        if (!viewer.slots.equals(desired)) {
            if (viewer.slots.size() == 3) {
                String special = viewer.slots.stream().filter(policy.specials::contains).findFirst().orElseThrow();
                if (!policy.shared && state.profile(special).pin)
                    return Plan.hold("PIN_RETENTION_UNPROVEN");
            }
            return new Plan(Kind.VIEWER, policy.viewer, desired, "RESTORE_VIEWER");
        }
        return Plan.idle(show ? "SPECIAL_VERIFIED" : armed ? "STANDARD_ARMED" : "NORMAL_VERIFIED");
    }

    private ProfileSurfaces() {
    }
}
