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

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * State projection for complete recorder reads and sparse private websocket updates.
 * A missing field on a delta is not a clearing event.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class ProtectTelemetry {
    private ProtectTelemetry() {
    }

    private record Field(String group, String id, String kind, String path) {
        boolean applies(String type) {
            return group.equals(type) || "all".equals(group) && !"armprofile".equals(type)
                    || "wire".equals(group) && ("sensor".equals(type) || "siren".equals(type) || "fob".equals(type));
        }
    }

    private static final List<Field> FIELDS = List.of(new Field("all", "connected", "Switch", "state"),
            new Field("all", "last-seen", "DateTime", "lastSeen"),
            new Field("all", "connected-since", "DateTime", "connectedSince"),
            new Field("all", "last-disconnect", "DateTime", "lastDisconnect"),
            new Field("all", "firmware", "String", "firmwareVersion"),
            new Field("all", "firmware-status", "String", "fwUpdateState"),
            new Field("all", "updating", "Switch", "isUpdating"), new Field("all", "model", "String", "type"),
            new Field("all", "device-name", "String", "name"),
            new Field("wire", "battery-low", "Switch", "wirelessConnectionState.batteryStatus.isLow"),
            new Field("wire", "radio-quality", "Number", "wirelessConnectionState.signalState.signalQuality"),
            new Field("wire", "radio-rssi", "Number", "wirelessConnectionState.signalState.signalStrength"),
            new Field("wire", "radio-snr", "Number", "wirelessConnectionState.signalState.signalNoiseRatio"),
            new Field("wire", "connection-type", "String", "connectionType"),
            new Field("wire", "led-enabled", "Switch", "ledSettings.isEnabled"),
            new Field("wire", "button-pressed-at", "DateTime", "functionButtonPressedAt"),
            new Field("sensor", "reporting-interval", "Number", "updateInterval"),
            new Field("sensor", "mounted-incorrectly", "Switch", "isMountedIncorrectly"),
            new Field("sensor", "mount", "String", "mountType"),
            new Field("sensor", "test-mode", "Switch", "isTestModeActive"),
            new Field("sensor", "tamper-pending", "Switch", "tamperingDetectedAt"),
            new Field("sensor", "tamper-time", "DateTime", "tamperingDetectedAt"),
            new Field("sensor", "open-changed-at", "DateTime", "openStatusChangedAt"),
            new Field("sensor", "motion-active", "Switch", "isMotionDetected"),
            new Field("sensor", "motion-at", "DateTime", "motionDetectedAt"),
            new Field("sensor", "motion-enabled", "Switch", "motionSettings.isEnabled"),
            new Field("sensor", "motion-sensitivity", "Number", "motionSettings.sensitivity"),
            new Field("sensor", "motion-sensitivity-armed", "Number", "motionSettings.sensitivityWhenArmed"),
            new Field("sensor", "glass-break-at", "DateTime", "glassBreakTriggeredAt"),
            new Field("sensor", "glass-break-enabled", "Switch", "glassBreakSettings.isEnabled"),
            new Field("sensor", "glass-break-sensitivity", "Number", "glassBreakSettings.sensitivity"),
            new Field("sensor", "glass-break-sensitivity-armed", "Number", "glassBreakSettings.sensitivityWhenArmed"),
            new Field("sensor", "alarm-at", "DateTime", "alarmTriggeredAt"),
            new Field("sensor", "alarm-enabled", "Switch", "alarmSettings.isEnabled"),
            new Field("sensor", "extreme-value-at", "DateTime", "extremeValueDetectedAt"),
            new Field("sensor", "leak-at", "DateTime", "leakDetectedAt"),
            new Field("sensor", "external-leak-at", "DateTime", "externalLeakDetectedAt"),
            new Field("sensor", "leak-enabled", "Switch", "leakSettings.isInternalEnabled"),
            new Field("sensor", "external-leak-enabled", "Switch", "leakSettings.isExternalEnabled"),
            new Field("sensor", "temperature-status", "String", "stats.temperature.status"),
            new Field("sensor", "humidity-status", "String", "stats.humidity.status"),
            new Field("sensor", "light-status", "String", "stats.light.status"),
            new Field("sensor", "smoke-ready", "Switch", "smokeStatus.ready"),
            new Field("sensor", "smoke-enabled", "Switch", "smokeStatus.enabled"),
            new Field("sensor", "smoke-alarm", "Switch", "smokeStatus.smokeAlarm"),
            new Field("sensor", "co-alarm", "Switch", "smokeStatus.coAlarm"),
            new Field("sensor", "smoke-alarm-at", "DateTime", "smokeAlarmTriggeredAt"),
            new Field("sensor", "co-alarm-at", "DateTime", "coAlarmTriggeredAt"),
            new Field("sensor", "smoke-fault", "Switch", "smokeStatus.smokeSensorFault"),
            new Field("sensor", "co-fault", "Switch", "smokeStatus.coSensorFault"),
            new Field("sensor", "smoke-clean", "Switch", "smokeStatus.cleanSmokeSensor"),
            new Field("sensor", "smoke-end-of-life", "Switch", "smokeStatus.endOfLife"),
            new Field("sensor", "smoke-testing", "Switch", "smokeStatus.testing"),
            new Field("sensor", "alarm-silenced", "Switch", "smokeStatus.alarmSilenced"),
            new Field("sensor", "trouble-hushed", "Switch", "smokeStatus.troubleHushed"),
            new Field("sensor", "smoke-battery-low", "Switch", "smokeStatus.batteryLow"),
            new Field("sensor", "aqi", "Number", "airQuality.aqi.value"),
            new Field("sensor", "co2", "Number", "airQuality.co2.value"),
            new Field("sensor", "voc", "Number", "airQuality.voc.value"),
            new Field("sensor", "tvoc", "Number", "airQuality.tvoc.value"),
            new Field("sensor", "pm1", "Number", "airQuality.pm1p0.value"),
            new Field("sensor", "pm25", "Number", "airQuality.pm2p5.value"),
            new Field("sensor", "pm10", "Number", "airQuality.pm10p0.value"),
            new Field("sensor", "nox", "Number", "airQuality.nox.value"),
            new Field("siren", "sounding", "Switch", "sirenStatus.isActive"),
            new Field("siren", "activated-at", "DateTime", "sirenStatus.activatedAt"),
            new Field("siren", "volume", "Number", "volume"),
            new Field("siren", "battery", "Number", "wirelessConnectionState.batteryStatus.percentage"),
            new Field("siren", "input", "String", "sirenStatus.alarmInputState"),
            new Field("siren", "sound-on-input", "Switch", "alarmInputSettings.soundAlarmEnable"),
            new Field("siren", "light-on-input", "Switch", "alarmInputSettings.lightAlarmEnable"),
            new Field("linkstation", "alarm-hub", "Switch", "isAlarmHub"),
            new Field("sensor", "paired-camera", "String", "camera"),
            new Field("sensor", "radio-bridge", "String", "bridge"),
            new Field("sensor", "temperature-monitoring", "Switch", "temperatureSettings.isEnabled"),
            new Field("sensor", "temperature-low-limit", "Number", "temperatureSettings.lowThreshold"),
            new Field("sensor", "temperature-high-limit", "Number", "temperatureSettings.highThreshold"),
            new Field("sensor", "humidity-monitoring", "Switch", "humiditySettings.isEnabled"),
            new Field("sensor", "humidity-low-limit", "Number", "humiditySettings.lowThreshold"),
            new Field("sensor", "humidity-high-limit", "Number", "humiditySettings.highThreshold"),
            new Field("sensor", "light-monitoring", "Switch", "lightSettings.isEnabled"),
            new Field("sensor", "light-low-limit", "Number", "lightSettings.lowThreshold"),
            new Field("sensor", "light-high-limit", "Number", "lightSettings.highThreshold"),
            new Field("linkstation", "up-since", "DateTime", "upSince"),
            new Field("linkstation", "gateway-uptime", "Number", "uptime"),
            new Field("linkstation", "backup-battery", "Number", "power.battery.percentage"),
            new Field("linkstation", "backup-charging", "Switch", "power.battery.isCharging"),
            new Field("linkstation", "external-power", "Switch", "power.isExternalPowerConnected"),
            new Field("linkstation", "cellular-connected", "Switch", "cellular.isConnected"),
            new Field("linkstation", "cellular-since", "DateTime", "cellular.connectedSince"),
            new Field("linkstation", "cellular-signal", "Number", "cellular.signalStrength"),
            new Field("linkstation", "cellular-quality", "Number", "cellular.signalQuality"),
            new Field("linkstation", "cellular-carrier", "String", "cellular.carrier"),
            new Field("linkstation", "failover-active", "Switch", "failover.isActive"),
            new Field("linkstation", "hub-armed", "String", "alarmHub.armed"),
            new Field("linkstation", "hub-battery", "String", "alarmHub.battery.batteryStatus"),
            new Field("linkstation", "hub-voltage", "Number", "alarmHub.battery.voltage"),
            new Field("linkstation", "hub-charging", "String", "alarmHub.battery.charging"),
            new Field("linkstation", "hub-cover", "String", "alarmHub.cover.status"),
            new Field("linkstation", "hub-tamper", "String", "alarmHub.deviceTamperStatus"),
            new Field("fob", "has-keypad", "Switch", "featureFlags.hasKeypad"),
            new Field("fob", "fob-away", "String", "awayState"),
            new Field("fob", "fob-battery", "Number", "wirelessConnectionState.batteryStatus.percentage"),
            new Field("fob", "arm-control", "Switch", "armControlSettings.enabled"),
            new Field("fob", "arm-profile", "String", "armControlSettings.armProfileId"),
            new Field("fob", "night-profile", "String", "armControlSettings.nightProfileId"),
            new Field("fob", "keypad-beep", "Switch", "keypadSettings.beepEnabled"),
            new Field("fob", "keypad-volume", "Number", "keypadSettings.beepVolume"),
            new Field("fob", "arm-indicator-enabled", "Switch", "keypadSettings.armIndicatorEnabled"),
            new Field("fob", "arm-indicator-interval", "Number", "keypadSettings.armIndicatorInterval"),
            new Field("fob", "arm-indicator-brightness", "Number", "keypadSettings.armIndicatorBrightness"),
            new Field("fob", "night-indicator-enabled", "Switch", "keypadSettings.nightIndicatorEnabled"),
            new Field("fob", "night-indicator-interval", "Number", "keypadSettings.nightIndicatorInterval"),
            new Field("fob", "night-indicator-brightness", "Number", "keypadSettings.nightIndicatorBrightness"));

    static @Nullable JsonElement field(JsonObject data, String path) {
        JsonElement elem = data;
        for (String key : path.split("\\.")) {
            if (!elem.isJsonObject())
                return null;
            JsonElement next = elem.getAsJsonObject().get(key);
            if (next == null)
                return null;
            elem = next;
        }
        return elem;
    }

    static String string(JsonObject d, String k) {
        var v = field(d, k);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() ? v.getAsString() : "";
    }

    static boolean yes(JsonObject d, String k) {
        var v = field(d, k);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean() && v.getAsBoolean();
    }

    static boolean matches(JsonObject d, String type, String id) {
        return !id.isBlank() && id.equals(string(d, "id")) && type.equals(string(d, "modelKey"))
                && ("fob".equals(type) || yes(d, "isAdopted")) && !yes(d, "isAdoptedByOther");
    }

    private static State state(Field f, @Nullable JsonElement e) {
        if (e == null)
            return UnDefType.UNDEF;
        if ("tamper-pending".equals(f.id) && e.isJsonNull())
            return OnOffType.OFF;
        if (!e.isJsonPrimitive())
            return UnDefType.UNDEF;
        var p = e.getAsJsonPrimitive();
        if ("connected".equals(f.id))
            return switch (p.getAsString()) {
                case "CONNECTED" -> OnOffType.ON;
                case "DISCONNECTED" -> OnOffType.OFF;
                default -> UnDefType.UNDEF;
            };
        if ("tamper-pending".equals(f.id))
            return p.isNumber() && p.getAsDouble() >= 1000000000000L ? OnOffType.ON : UnDefType.UNDEF;
        if (Set.of("backup-battery", "cellular-quality", "fob-battery").contains(f.id)
                && (!p.isNumber() || p.getAsDouble() < 0 || p.getAsDouble() > 100))
            return UnDefType.UNDEF;
        if (("gateway-uptime".equals(f.id) && (!p.isNumber() || p.getAsDouble() < 0))
                || (Set.of("up-since", "cellular-since").contains(f.id) && (!p.isNumber()
                        || p.getAsLong() < 1000000000000L || p.getAsLong() > System.currentTimeMillis() + 60000)))
            return UnDefType.UNDEF;
        return switch (f.kind) {
            case "Switch" -> p.isBoolean() ? OnOffType.from(p.getAsBoolean()) : UnDefType.UNDEF;
            case "Number" -> p.isNumber() && Double.isFinite(p.getAsDouble()) ? new DecimalType(p.getAsBigDecimal())
                    : UnDefType.UNDEF;
            case "String" ->
                p.isString() && !p.getAsString().isBlank() ? new StringType(p.getAsString()) : UnDefType.UNDEF;
            case "DateTime" -> p.isNumber() && p.getAsLong() > 0 ? new DateTimeType(Instant.ofEpochMilli(p.getAsLong()))
                    : UnDefType.UNDEF;
            default -> UnDefType.UNDEF;
        };
    }

    static void publish(String type, JsonObject d, boolean full, boolean smoke, BiConsumer<String, State> sink) {
        boolean offline = full && !"CONNECTED".equals(string(d, "state")) || "DISCONNECTED".equals(string(d, "state"));
        for (Field f : FIELDS) {
            if (!f.applies(type))
                continue;
            JsonElement v = field(d, f.path);
            if ("battery-low".equals(f.id) && (v == null || v.isJsonNull()))
                v = field(d, "batteryStatus.isLow");
            if (v == null && !full && !offline)
                continue;
            boolean invalid = offline && !Set
                    .of("connected", "last-seen", "last-disconnect", "firmware", "device-name", "model").contains(f.id);
            if (!smoke
                    && (f.path.startsWith("smokeStatus.") || f.id.startsWith("smoke-") || f.id.startsWith("co-alarm")))
                invalid = true;
            try {
                if (f.id.startsWith("hub-") && !yes(d, "isAlarmHub"))
                    invalid = true;
                sink.accept(f.id, invalid ? UnDefType.UNDEF : state(f, v));
            } catch (ArithmeticException | NumberFormatException ex) {
                sink.accept(f.id, UnDefType.UNDEF);
            }
        }
        if ("linkstation".equals(type) && (full || offline || d.has("cellular") || d.has("failover"))) {
            sink.accept("backup-status", offline || !full ? UnDefType.UNDEF : backupStatus(d));
        }
        if (full && "linkstation".equals(type)) {
            for (String terminal : List.of("input", "output")) {
                sink.accept("hub-" + terminal + "s",
                        offline || !yes(d, "isAlarmHub") ? UnDefType.UNDEF : terminals(d, terminal));
            }
        }
        if (full)
            sink.accept("last-refresh", new DateTimeType(Instant.now()));
    }

    private static State backupStatus(JsonObject row) {
        var cellular = field(row, "cellular.isConnected");
        var failover = field(row, "failover.isActive");
        if (cellular == null || !cellular.isJsonPrimitive() || !cellular.getAsJsonPrimitive().isBoolean()
                || failover == null || !failover.isJsonPrimitive() || !failover.getAsJsonPrimitive().isBoolean()) {
            return UnDefType.UNDEF;
        }
        if (failover.getAsBoolean()) {
            return new StringType(cellular.getAsBoolean() ? "CELLULAR_ACTIVE" : "FAILOVER_WITHOUT_CELLULAR");
        }
        return new StringType(cellular.getAsBoolean() ? "CELLULAR_CONNECTED" : "CELLULAR_DISCONNECTED");
    }

    private static State terminals(JsonObject row, String kind) {
        var data = field(row, "alarmHub." + kind + "TerminalStatus");
        if (data == null || !data.isJsonObject())
            return UnDefType.UNDEF;
        var states = new TreeMap<String, String>();
        for (var e : data.getAsJsonObject().entrySet()) {
            if (!e.getKey().matches("[0-9]{1,3}") || !e.getValue().isJsonObject())
                return UnDefType.UNDEF;
            var entry = e.getValue().getAsJsonObject();
            String status = string(entry, "input".equals(kind) ? "terminalStatus" : "statusLabel");
            if (!status.matches("[a-z-]{1,32}"))
                return UnDefType.UNDEF;
            String idle = string(entry, "idleSubState");
            states.put(e.getKey(),
                    status + ("idle".equals(status) && Set.of("open", "closed").contains(idle) ? "/" + idle : ""));
        }
        return new StringType(
                states.entrySet().stream().map(Object::toString).collect(java.util.stream.Collectors.joining(",")));
    }

    static Map<String, JsonObject> index(JsonArray rows, String type) {
        Map<String, JsonObject> result = new HashMap<>();
        for (var raw : rows) {
            var d = raw.getAsJsonObject();
            String id = string(d, "id");
            if (matches(d, type, id) && result.put(id, d) != null)
                throw new IllegalArgumentException("Duplicate device");
        }
        return result;
    }

    static Map<String, String> scope(JsonArray rules, List<String> ids, Map<String, String> devices) {
        Set<String> remaining = new HashSet<>(ids);
        if (remaining.isEmpty() || remaining.size() != ids.size())
            throw new IllegalArgumentException("Invalid links");
        var groups = new TreeMap<String, Set<String>>();
        for (String k : List.of("entry", "motion", "glass_break", "tamper"))
            groups.put(k, new TreeSet<>());
        int active = 0;
        for (var row : rules) {
            var rule = row.getAsJsonObject();
            String key = string(rule, "id");
            if (!ids.contains(key))
                continue;
            if (!remaining.remove(key))
                throw new IllegalArgumentException("Duplicate link");
            if (yes(rule, "is_paused"))
                continue;
            if (!"include".equals(string(rule, "scope.mode"))
                    || rule.has("validation_failure") && !rule.get("validation_failure").isJsonNull()
                            && !rule.get("validation_failure").toString().equals("false"))
                throw new IllegalArgumentException("Unsupported scope");
            JsonElement data = field(rule, "scope.data");
            if (data == null || !data.isJsonObject())
                throw new IllegalArgumentException("Missing scope");
            active++;
            groups.forEach((kind, set) -> {
                var list = field(rule, "scope.data.scope_all_" + kind + "_sensors");
                if (list != null)
                    for (var entry : list.getAsJsonArray()) {
                        String id = devices.get(entry.getAsString());
                        if (id == null)
                            throw new IllegalArgumentException("Unknown sensor");
                        set.add(id);
                    }
            });
        }
        if (active == 0 || !remaining.isEmpty())
            throw new IllegalArgumentException("Unverified links");
        Map<String, String> result = new HashMap<>();
        groups.forEach((k, v) -> result.put(k.replace('_', '-') + "-sensors", String.join(",", v)));
        return result;
    }
}
