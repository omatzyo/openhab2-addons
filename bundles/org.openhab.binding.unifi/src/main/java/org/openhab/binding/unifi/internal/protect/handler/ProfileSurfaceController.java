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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.binding.unifi.internal.protect.api.hybrid.UniFiProtectHybridClient;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Kind;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Mode;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Panel;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Plan;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Policy;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Profile;
import org.openhab.binding.unifi.internal.protect.handler.ProfileSurfaces.Snapshot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Serializes profile display changes across all opted-in panels on one NVR.
 * A transport failure never authorizes a repeat without a fresh comparison.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class ProfileSurfaceController {
    private volatile long next;
    private boolean stable;
    private int failures;
    private boolean busy;
    private String blocked = "";
    private long lastSequence = -1;

    private static void check(boolean valid) {
        ProfileSurfaces.require(valid);
    }

    private static String value(JsonObject row, String key) {
        var field = row.get(key);
        check(field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isString());
        return java.util.Objects.requireNonNull(field).getAsString();
    }

    private static boolean flag(JsonObject row, String key) {
        var field = row.get(key);
        check(field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isBoolean());
        return java.util.Objects.requireNonNull(field).getAsBoolean();
    }

    static JsonObject one(JsonArray list, String id) {
        JsonObject found = null;
        for (var element : list) {
            var row = element.getAsJsonObject();
            if (id.equals(value(row, "id"))) {
                check(found == null);
                found = row;
            }
        }
        if (found == null)
            throw new IllegalArgumentException("Missing profile");
        return found;
    }

    private static List<String> strings(JsonArray list) {
        var values = new ArrayList<String>();
        for (var item : list) {
            check(item.isJsonPrimitive() && item.getAsJsonPrimitive().isString());
            String id = item.getAsString();
            check(!id.isBlank() && !values.contains(id));
            values.add(id);
        }
        return values;
    }

    static Panel panel(JsonObject row, boolean keypad) {
        String mac = value(row, "mac");
        check(mac.matches("[0-9A-Fa-f]{12}"));
        check(value(row, "modelKey").equals(keypad ? "fob" : "viewer"));
        check(keypad ? flag(row.getAsJsonObject("featureFlags"), "hasKeypad")
                : "UA-Intercom-Viewer".equals(value(row, "type")) && flag(row, "isAdopted"));
        if (!"CONNECTED".equals(value(row, "state")) || (row.has("isUpdating") && flag(row, "isUpdating"))) {
            return new Panel(mac, List.of(), false);
        }
        JsonObject ctrl = row.getAsJsonObject("armControlSettings");
        check(flag(ctrl, "enabled"));
        return new Panel(mac, keypad ? List.of(value(ctrl, "armProfileId"), value(ctrl, "nightProfileId"))
                : strings(ctrl.getAsJsonArray("armProfileIds")), true);
    }

    static Snapshot project(Policy policy, JsonArray profiles, JsonObject viewer, JsonArray fobs) {
        Map<String, Profile> state = new HashMap<>();
        for (var node : profiles) {
            var row = node.getAsJsonObject();
            var w = row.get("walkthrough");
            boolean unsafe = (w != null && !w.isJsonNull()
                    && !(w.isJsonPrimitive() && w.getAsJsonPrimitive().isBoolean() && !w.getAsBoolean()))
                    || (row.has("active_breach_id") && !row.get("active_breach_id").isJsonNull());
            var interfaces = Set.copyOf(strings(row.getAsJsonArray("arming_interface_ids")));
            check(state.put(value(row, "id"),
                    new Profile(value(row, "state"), flag(row, "has_pin"), interfaces, unsafe)) == null);
        }
        Map<String, Panel> pads = new HashMap<>();
        for (var node : fobs) {
            var row = node.getAsJsonObject();
            String key = value(row, "id");
            if (policy.pads().contains(key))
                check(pads.put(key, panel(row, true)) == null);
        }
        check(policy.viewer().equals(value(viewer, "id")));
        return new Snapshot(state, panel(viewer, false), pads, true);
    }

    // Only an independently confirmed exit transition has a usable promotion time.
    static boolean exitWindow(String phase, String due, long now) {
        if (!"arming".equals(phase))
            return due.isEmpty();
        try {
            long remaining = java.time.Instant.parse(due).toEpochMilli() - now;
            return remaining > 4000 && remaining <= 120000;
        } catch (java.time.format.DateTimeParseException invalid) {
            return false;
        }
    }

    private static void checkPublic(UniFiProtectHybridClient api, Snapshot snapshot, JsonArray raw) throws Exception {
        var rows = api.getPublicClient().listExternalArmProfiles();
        check(rows.size() == snapshot.profiles().size());
        var seen = new HashSet<String>();
        for (var row : rows) {
            var src = one(raw, row.id());
            var profile = snapshot.profiles().get(row.id());
            check(profile != null && seen.add(row.id()) && row.state().name().equalsIgnoreCase(profile.phase())
                    && Boolean.valueOf(profile.pin()).equals(row.hasPin())
                    && exitWindow(profile.phase(), java.util.Objects.requireNonNullElse(row.statePromotionDueAt(), ""),
                            System.currentTimeMillis())
                    && value(src, "title").equals(row.title())
                    && Set.copyOf(strings(src.getAsJsonArray("alarm_ids"))).equals(Set.copyOf(row.alarmIds())));
        }
    }

    static final class Pins {
        private final Map<String, String> entries = new java.util.LinkedHashMap<>();

        private void add(String title, String code) {
            check(code.matches("[0-9]{4}") && !title.isBlank() && title.length() <= 64
                    && title.chars().noneMatch(Character::isISOControl));
            if (entries.containsKey(code)) {
                check(title.equals(entries.get(code)));
                return;
            }
            check(entries.size() < 32 && entries.values().stream().noneMatch(title::equalsIgnoreCase));
            entries.put(code, title);
        }

        static Pins parse(JsonArray input) {
            check(input.size() > 0 && input.size() <= 32);
            var pins = new Pins();
            for (var item : input) {
                var row = item.getAsJsonObject();
                check(row.keySet().equals(Set.of("title", "code")));
                pins.add(value(row, "title").trim(), value(row, "code"));
            }
            return pins;
        }

        static boolean protectedFile(int mode, int uid, int gid) {
            return uid == 0 && gid == 0 && (mode == 0400 || mode == 0440);
        }

        static Pins read(Policy policy, JsonArray raw) {
            check(policy.shared());
            if (!policy.credential().isEmpty()) {
                try {
                    String root = System.getenv("CREDENTIALS_DIRECTORY");
                    check(root != null && root.matches("/run/credentials/[A-Za-z0-9_@.-]+[.]service"));
                    var file = java.nio.file.Path.of(java.util.Objects.requireNonNull(root), policy.credential());
                    check(java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            && java.nio.file.Files.size(file) <= 8192);
                    var attrs = java.nio.file.Files.readAttributes(file, "unix:mode,uid,gid",
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    check(attrs.get("mode") instanceof Integer mode && attrs.get("uid") instanceof Integer uid
                            && attrs.get("gid") instanceof Integer gid && protectedFile(mode & 07777, uid, gid));
                    return parse(com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file))
                            .getAsJsonArray());
                } catch (Exception unavailable) {
                    throw new IllegalArgumentException("PIN credential unavailable");
                }
            }
            check(!policy.single());
            var source = new Pins();
            var first = one(raw, policy.normal().get(0));
            String code = onlyCode(first);
            check(code.equals(onlyCode(one(raw, policy.normal().get(1)))));
            source.add("Household", code);
            return source;
        }

        boolean same(Pins other) {
            return entries.equals(other.entries);
        }

        private List<Map<String, String>> merge(JsonObject row) {
            var out = new ArrayList<Map<String, String>>();
            var seen = new HashSet<String>();
            var names = new HashSet<String>();
            if (flag(row, "has_pin")) {
                var list = row.getAsJsonArray("pin_codes");
                check(list != null && !list.isEmpty());
                for (var element : java.util.Objects.requireNonNull(list)) {
                    var saved = element.getAsJsonObject();
                    String code = value(saved, "code");
                    check(entries.containsKey(code) && seen.add(code));
                    String title = saved.has("title") ? value(saved, "title")
                            : java.util.Objects.requireNonNull(entries.get(code));
                    check(!title.isBlank() && names.add(title.toLowerCase(java.util.Locale.ROOT)));
                    out.add(Map.of("title", title, "code", code));
                }
                if (row.has("pin_code") && !row.get("pin_code").isJsonNull())
                    check(seen.contains(value(row, "pin_code")));
            } else {
                check((!row.has("pin_codes") || row.get("pin_codes").isJsonNull()
                        || row.getAsJsonArray("pin_codes").isEmpty())
                        && (!row.has("pin_code") || row.get("pin_code").isJsonNull()));
            }
            entries.forEach((code, title) -> {
                if (!seen.contains(code)) {
                    check(names.add(title.toLowerCase(java.util.Locale.ROOT)));
                    out.add(Map.of("title", title, "code", code));
                }
            });
            return out;
        }

        boolean complete(JsonObject row) {
            var all = merge(row);
            return flag(row, "has_pin") && row.getAsJsonArray("pin_codes").size() == all.size();
        }

        Plan ensure(Policy p, Snapshot state, JsonArray raw, Plan plan) {
            if (plan.kind() == Kind.HOLD)
                return plan;
            if (!p.single() && "STANDARD_ARMED".equals(plan.status()))
                return plan;
            var incomplete = new HashSet<String>();
            for (String id : p.profiles()) {
                if (!complete(one(raw, id)))
                    incomplete.add(id);
            }
            if (plan.kind() == Kind.ENROLL)
                return plan;
            var required = new ArrayList<String>();
            for (String id : p.profiles())
                if ("armed".equals(state.profile(id).phase()))
                    required.add(id);
            if (required.isEmpty())
                required.addAll(p.normal());
            for (String id : required) {
                if (incomplete.contains(id)) {
                    var interim = new ArrayList<>(state.viewer().slots());
                    if (!interim.contains(id))
                        interim.add(id);
                    return new Plan(Kind.ENROLL, id, interim, "RESTORE_PIN");
                }
            }
            return plan;
        }
    }

    static boolean matchingCode(Policy policy, JsonArray rows, String special) {
        if (!policy.shared())
            return false;
        try {
            return compareCodes(policy, rows, special);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean compareCodes(Policy policy, JsonArray rows, String special) {
        String stay = onlyCode(one(rows, policy.normal().get(0)));
        String away = onlyCode(one(rows, policy.normal().get(1)));
        if (!stay.equals(away))
            return false;
        var row = one(rows, special);
        if (!flag(row, "has_pin"))
            return (!row.has("pin_codes") || row.get("pin_codes").isJsonNull()
                    || row.getAsJsonArray("pin_codes").isEmpty())
                    && (!row.has("pin_code") || row.get("pin_code").isJsonNull());
        return stay.equals(onlyCode(row));
    }

    private static String onlyCode(JsonObject row) {
        var list = row.getAsJsonArray("pin_codes");
        check(flag(row, "has_pin") && list != null && list.size() == 1);
        String code = value(java.util.Objects.requireNonNull(list).get(0).getAsJsonObject(), "code");
        check(code.matches("[0-9]{4}")
                && (!row.has("pin_code") || row.get("pin_code").isJsonNull() || code.equals(value(row, "pin_code"))));
        return code;
    }

    static Map<String, ?> body(Policy policy, Plan plan, Snapshot state, JsonArray raw) {
        return body(policy, plan, state, raw, Pins.read(policy, raw));
    }

    static Map<String, ?> body(Policy policy, Plan plan, Snapshot state, JsonArray raw, Pins pins) {
        if (plan.kind() == Kind.NIGHT)
            return Map.of("armControlSettings", Map.of("nightProfileId", plan.slots().get(1)));
        if (plan.kind() == Kind.VIEWER)
            return Map.of("armControlSettings", Map.of("armProfileIds", plan.slots()));
        check(plan.kind() == Kind.ENROLL && policy.shared());
        var target = plan.device();
        check(policy.profiles().contains(target) && plan.slots().contains(target));
        var row = one(raw, target);
        check(!pins.complete(row));
        var ids = new ArrayList<>(strings(row.getAsJsonArray("arming_interface_ids")));
        // Profile edits and button assignments are separate operations on Protect 7.4.
        check(ids.contains(state.viewer().mac()) == state.viewer().slots().contains(target));
        return Map.of("arming_interface_ids", ids, "pin_codes", pins.merge(row));
    }

    static String target(Plan plan) {
        return switch (plan.kind()) {
            case NIGHT -> "/proxy/protect/api/fobs/" + plan.device();
            case VIEWER -> "/proxy/protect/api/viewers/" + plan.device();
            case ENROLL -> "/api/v2/alarms/profiles/" + plan.device() + "?partial=true";
            default -> throw new IllegalArgumentException("Not a display change");
        };
    }

    static boolean applied(Plan plan, Snapshot after) {
        var panel = plan.kind() == Kind.NIGHT ? after.pads().get(plan.device()) : after.viewer();
        return panel != null && panel.available()
                && (plan.kind() == Kind.ENROLL
                        ? (Set.copyOf(panel.slots()).equals(Set.copyOf(plan.slots()))
                                || (!panel.slots().contains(plan.device()) && plan.slots().contains(plan.device())
                                        && panel.slots().size() + 1 == plan.slots().size()
                                        && plan.slots().containsAll(panel.slots())))
                        : panel.slots().equals(plan.slots()))
                && (plan.kind() == Kind.ENROLL ? after.profile(plan.device()).pin()
                        : plan.slots().stream().allMatch(id -> after.profile(id).pin()))
                && after.profiles().entrySet().stream().allMatch(
                        e -> e.getValue().interfaces().contains(panel.mac()) == panel.slots().contains(e.getKey()));
    }

    private static Snapshot devices(UniFiProtectHybridClient api, Policy policy, JsonArray raw) throws Exception {
        var client = api.getPrivateClient();
        var viewers = client.getSecurityDevices("viewers").get(3, TimeUnit.SECONDS);
        var pads = policy.pads().isEmpty() ? new JsonArray() : api.getPublicClient().listFobs();
        return project(policy, raw, one(viewers, policy.viewer()), pads);
    }

    private static Pins configured(Policy policy, JsonArray raw) {
        return policy.shared() ? Pins.read(policy, raw) : new Pins();
    }

    private String preparing = "";
    private long holdUntil;

    // The NVR can freeze the reverse assignment at arm time. Link and verify the panel first.
    boolean prepare(UniFiProtectHybridClient api, Policy policy, String fingerprint, BooleanSupplier current,
            String id) {
        synchronized (this) {
            if (busy || !current.getAsBoolean() || policy.mode() != Mode.MANAGE || !policy.shared() || !policy.single()
                    || !policy.specials().contains(id))
                return false;
            busy = true;
            preparing = id;
        }
        try {
            // Each successful result has current public, private, and Viewer evidence.
            String status = reconcile(api, policy, fingerprint, current);
            return current.getAsBoolean() && "PANEL_READY".equals(status);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception unavailable) {
            return false;
        } finally {
            synchronized (this) {
                preparing = "";
                busy = false;
                next = 0;
            }
        }
    }

    private Plan resolve(Policy policy, Snapshot state, JsonArray raw, Pins pins) {
        var plan = ProfileSurfaces.decide(policy, state);
        if (!policy.shared())
            return plan;
        try {
            if ("SPECIAL_VIEWER_ONLY".equals(plan.status()) || "SHOW_ACTIVE_VIEWER".equals(plan.status())
                    || "RESTORE_VIEWER".equals(plan.status()) && policy.single()) {
                for (String id : policy.profiles()) {
                    if (!pins.complete(one(raw, id)) && state.profile(id).pin())
                        return Plan.hold("PIN_CONFLICT");
                }
            }
            for (String id : policy.specials()) {
                if ("arming".equals(state.profile(id).phase()) && !pins.complete(one(raw, id)))
                    return Plan.hold("PIN_CONFLICT");
            }
            var verified = pins.ensure(policy, state, raw, plan);
            if (!preparing.isEmpty()) {
                if (state.profiles().values().stream().anyMatch(row -> !"disarmed".equals(row.phase()))
                        || !pins.complete(one(raw, preparing)))
                    return Plan.hold("PANEL_UNAVAILABLE");
                var order = new ArrayList<>(policy.normal());
                order.add(preparing);
                if ("NORMAL_VERIFIED".equals(verified.status())) {
                    holdUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                    return new Plan(Kind.VIEWER, policy.viewer(), order, "PREPARE_SPECIAL");
                }
                if ("RESTORE_VIEWER".equals(verified.status()) && state.viewer().slots().equals(order))
                    return Plan.idle("PANEL_READY");
                return Plan.hold("PANEL_UNAVAILABLE");
            }
            if (holdUntil != 0 && System.nanoTime() - holdUntil < 0 && "RESTORE_VIEWER".equals(verified.status()))
                return Plan.hold("PREPARING_SPECIAL");
            return verified;
        } catch (RuntimeException invalid) {
            return Plan.hold("PIN_CONFLICT");
        }
    }

    static boolean equivalent(JsonObject before, JsonObject after) {
        var first = before.deepCopy();
        var second = after.deepCopy();
        var ids = Set.copyOf(strings(first.remove("alarm_ids").getAsJsonArray()));
        return ids.equals(Set.copyOf(strings(second.remove("alarm_ids").getAsJsonArray()))) && first.equals(second);
    }

    private static boolean healthy(UniFiProtectHybridClient api, long gen, long seq) {
        var event = api.getPublicClient().alarmUpdates();
        return event.connected() && event.generation() == gen && event.sequence() == seq;
    }

    private String reconcile(UniFiProtectHybridClient api, Policy policy, String fingerprint, BooleanSupplier current)
            throws Exception {
        var event = api.getPublicClient().alarmUpdates();
        long gen = event.generation(), seq = event.sequence();
        check(event.connected() && current.getAsBoolean());
        var client = api.getPrivateClient();
        var raw = client.getMonitoringProfiles().get(3, TimeUnit.SECONDS);
        var state = devices(api, policy, raw);
        Pins pins;
        try {
            pins = configured(policy, raw);
        } catch (RuntimeException invalid) {
            return policy.credential().isEmpty() ? "PIN_CONFLICT" : "CREDENTIAL_UNAVAILABLE";
        }
        var plan = resolve(policy, state, raw, pins);
        if (plan.kind() == Kind.HOLD)
            return plan.status();
        checkPublic(api, state, raw);
        check(healthy(api, gen, seq) && current.getAsBoolean());
        if (!plan.edit()) {
            blocked = "";
            failures = 0;
            stable = true;
            if ("SPECIAL_VERIFIED".equals(plan.status())
                    && state.profiles().values().stream().anyMatch(x -> "arming".equals(x.phase())))
                return "SPECIAL_COUNTDOWN";
            if ("STANDARD_ARMED".equals(plan.status())
                    && state.profiles().values().stream().anyMatch(x -> "arming".equals(x.phase())))
                return "STANDARD_COUNTDOWN";
            return plan.status();
        }
        if (policy.mode() == Mode.PREVIEW)
            return "PREVIEW_" + plan.status();
        check(fingerprint.matches("[a-fA-F0-9]{64}"));
        String editKey = plan.kind().name() + ":" + plan.device() + ":" + plan.slots().toString();
        if (editKey.equals(blocked))
            return "CHECK_REJECTED_CHANGE";
        check(client.getPendingDispatches().get(2, TimeUnit.SECONDS).isEmpty());
        long start = System.nanoTime();
        var proof = client.getMonitoringProfiles().get(2, TimeUnit.SECONDS);
        var latest = devices(api, policy, proof);
        check(state.equals(latest) && pins.same(configured(policy, proof))
                && plan.equals(resolve(policy, latest, proof, pins)));
        for (String key : policy.profiles())
            check(equivalent(one(raw, key), one(proof, key)));
        checkPublic(api, latest, proof);

        var patch = body(policy, plan, latest, proof, pins);
        BooleanSupplier guard = () -> current.getAsBoolean() && healthy(api, gen, seq)
                && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4);
        check(guard.getAsBoolean());
        if (plan.kind() == Kind.ENROLL)
            blocked = editKey;
        try {
            client.patchAlarmSurface(target(plan), patch, fingerprint, guard).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception ex) {
            // Reconcile ambiguous delivery from the controller rather than assuming failure.

        }
        check(current.getAsBoolean());
        // Linking the Viewer normally advances the event stream. Require a fresh, stable
        // proof after that event, never another command or an assumption based on a PATCH.
        boolean preflight = !preparing.isEmpty();
        long readSequence = preflight ? event.sequence() : seq;
        var result = client.getMonitoringProfiles().get(3, TimeUnit.SECONDS);
        var after = devices(api, policy, result);
        checkPublic(api, after, result);
        check(current.getAsBoolean() && healthy(api, gen, readSequence));
        if (preflight) {
            check(applied(plan, after) && pins.same(configured(policy, result)));
            for (String key : policy.profiles()) {
                check(state.profile(key).phase().equals(after.profile(key).phase()));
                if (after.profile(key).pin())
                    pins.merge(one(result, key));
            }
            check(healthy(api, gen, readSequence));
            return resolve(policy, after, result, pins).status();
        }
        if ("SHOW_ACTIVE_VIEWER".equals(plan.status()) && policy.shared() && pins.same(configured(policy, result))) {
            var resultPlan = resolve(policy, after, result, pins);
            if ("SPECIAL_VIEWER_ONLY".equals(resultPlan.status())) {
                blocked = "";
                failures = 0;
                return resultPlan.status();
            }
        }
        if ("VERIFY_BEFORE_HIDE".equals(plan.status()) && policy.shared() && pins.same(configured(policy, result))
                && "SHOW_ACTIVE_VIEWER".equals(resolve(policy, after, result, pins).status())) {
            failures = 0;
            return "RECHECK";
        }
        if (!applied(plan, after)) {
            if (++failures >= 3)
                blocked = editKey;
            return "VERIFY_ASSIGNMENT";
        }
        if (policy.shared()) {
            if (!pins.same(configured(policy, result)))
                return "PIN_CONFLICT";
            for (String key : policy.profiles()) {
                if (!state.profile(key).phase().equals(after.profile(key).phase()))
                    return "RECHECK";
                if (after.profile(key).pin())
                    pins.merge(one(result, key));
            }
            if (plan.kind() == Kind.ENROLL && !pins.complete(one(result, plan.device())))
                return "PIN_CONFLICT";
        }
        failures = 0;
        blocked = "";
        return "READBACK_OK";
    }

    synchronized boolean begin(long seq) {
        long now = System.nanoTime();
        if (busy || seq == lastSequence && next != 0 && now - next < 0)
            return false;
        busy = true;
        stable = false;
        if (lastSequence != seq)
            failures = 0;
        lastSequence = seq;
        return true;
    }

    String run(UniFiProtectHybridClient api, Policy policy, String fingerprint, BooleanSupplier current) {
        try {
            return reconcile(api, policy, fingerprint, current);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "RECHECK";
        } catch (Exception unavailable) {
            failures = Math.min(failures + 1, 6);
            return "RECHECK";
        } finally {
            synchronized (this) {
                next = System.nanoTime() + TimeUnit.SECONDS
                        .toNanos(failures == 0 ? (stable ? 15 : 3) : Math.min(60, 3L << Math.min(5, failures)));
                busy = false;
            }
        }
    }
}
