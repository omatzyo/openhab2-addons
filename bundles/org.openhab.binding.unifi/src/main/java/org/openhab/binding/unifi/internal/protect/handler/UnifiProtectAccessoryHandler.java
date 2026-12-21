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

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Monitors Protect sirens, radio bridges and physical link stations with opt-in siren controls.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
public class UnifiProtectAccessoryHandler extends BaseThingHandler {
    private final Logger logger = LoggerFactory.getLogger(UnifiProtectAccessoryHandler.class);
    private volatile boolean active;

    public UnifiProtectAccessoryHandler(Thing thing) {
        super(thing);
    }

    @Override
    public synchronized void initialize() {
        generation++;
        nextStop = null;
        busy = stopping = false;
        active = String.valueOf(getConfig().get("deviceId")).matches("[A-Za-z0-9_-]+")
                && getConfig().get("deviceId") != null;
        if (!active) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR);
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
    }

    @Override
    public synchronized void dispose() {
        generation++;
        nextStop = null;
        active = false;
        super.dispose();
    }

    private volatile long generation;
    private boolean busy;
    private boolean stopping;
    private @Nullable Change nextStop;

    record Change(String operation, int level, long started) {
        boolean fresh() {
            return System.nanoTime() - started < TimeUnit.SECONDS.toNanos(4);
        }
    }

    static @Nullable Change change(String channel, Command command) {
        if ("alarm-signal".equals(channel) && command instanceof OnOffType signal) {
            return new Change(signal == OnOffType.ON ? "PLAY" : "STOP", 0, System.nanoTime());
        }
        if ("set-volume".equals(channel) && command instanceof DecimalType number) {
            try {
                int level = number.toBigDecimal().intValueExact();
                if (level >= 1 && level <= 100) {
                    return new Change("VOLUME", level, System.nanoTime());
                }
            } catch (ArithmeticException e) {
                return null;
            }
        }
        return null;
    }

    private Set<String> configuredIds(String key) {
        Object value = getConfig().get(key);
        if (value == null || value.toString().isBlank()) {
            return Set.of();
        }
        String[] ids = value.toString().split(",", -1);
        if (!Arrays.stream(ids).allMatch(v -> v.matches("[A-Za-z0-9_-]+"))) {
            throw new IllegalArgumentException("Invalid guard identifier");
        }
        return Set.of(ids);
    }

    static boolean safeProfiles(List<ExternalArmProfile> rows, Set<String> expected) {
        return rows.size() == expected.size()
                && expected.equals(rows.stream().map(ExternalArmProfile::id).collect(Collectors.toSet()))
                && rows.stream().allMatch(p -> p.state() == ExternalArmProfile.State.DISARMED);
    }

    static boolean safeDetectors(JsonArray rows, Set<String> expected) {
        var found = new HashSet<String>();
        for (var row : rows) {
            var sensor = row.getAsJsonObject();
            String id = ProtectTelemetry.string(sensor, "id");
            if (!expected.contains(id) && !ProtectTelemetry.yes(sensor, "smokeStatus.enabled")) {
                continue;
            }
            if (!found.add(id) || !ProtectTelemetry.matches(sensor, "sensor", id)
                    || !"CONNECTED".equals(ProtectTelemetry.string(sensor, "state"))
                    || !ProtectTelemetry.yes(sensor, "smokeStatus.enabled")
                    || !ProtectTelemetry.yes(sensor, "smokeStatus.ready")) {
                return false;
            }
            for (String key : List.of("smokeAlarm", "coAlarm", "testing", "smokeSensorFault", "coSensorFault")) {
                if (!Boolean.FALSE.equals(flag(sensor, "smokeStatus." + key))) {
                    return false;
                }
            }
        }
        return found.equals(expected);
    }

    private static @Nullable Boolean flag(JsonObject row, String key) {
        var value = ProtectTelemetry.field(row, key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() ? value.getAsBoolean()
                : null;
    }

    static boolean valid(JsonObject row, String id) {
        return id.equals(ProtectTelemetry.string(row, "id")) && "siren".equals(ProtectTelemetry.string(row, "modelKey"))
                && "CONNECTED".equals(ProtectTelemetry.string(row, "state")) && !ProtectTelemetry.yes(row, "isUpdating")
                && flag(row, "sirenStatus.isActive") != null;
    }

    static boolean matches(Change change, JsonObject row, String id) {
        if (!valid(row, id)) {
            return false;
        }
        if ("VOLUME".equals(change.operation())) {
            var level = row.get("volume");
            return level != null && level.isJsonPrimitive() && level.getAsJsonPrimitive().isNumber()
                    && level.getAsBigDecimal().compareTo(java.math.BigDecimal.valueOf(change.level())) == 0;
        }
        return ProtectTelemetry.yes(row, "sirenStatus.isActive") == "PLAY".equals(change.operation());
    }

    private boolean available(long token, UnifiProtectNVRHandler nvr, Change change) {
        Bridge parent = getBridge();
        return token == generation && active && change.fresh() && parent != null && nvr.equals(parent.getHandler())
                && parent.getStatus() == ThingStatus.ONLINE && getThing().getStatus() == ThingStatus.ONLINE
                && Boolean.TRUE.equals(getConfig().get("allowCommands"));
    }

    private synchronized boolean current(long token, UnifiProtectNVRHandler nvr, Change change) {
        return nextStop == null && available(token, nvr, change);
    }

    private String execute(long token, UnifiProtectNVRHandler nvr, Change change) {
        boolean attempted = false;
        try {
            if (!current(token, nvr, change)) {
                return "REFUSED";
            }
            var api = nvr.getApiClient();
            if (api == null) {
                return "REFUSED";
            }
            String id = String.valueOf(getConfig().get("deviceId"));
            var detectors = configuredIds("smokeSensorIds");
            var profiles = configuredIds("alarmProfileIds");
            var client = api.getPublicClient();
            JsonObject before = client.getSiren(id);
            if (!valid(before, id)
                    || (!"STOP".equals(change.operation()) && ProtectTelemetry.yes(before, "sirenStatus.isActive"))) {
                return "REFUSED";
            }
            if ("VOLUME".equals(change.operation()) && matches(change, before, id)) {
                return "UNCHANGED";
            }
            var sensors = api.getPrivateClient().apiRequest(HttpMethod.GET, "sensors", null, JsonArray.class).get(3,
                    TimeUnit.SECONDS);
            if (!safeDetectors(sensors, detectors) || !safeProfiles(client.listExternalArmProfiles(), profiles)) {
                return "REFUSED";
            }
            attempted = true;
            if (!client.controlSiren(id, change.operation(), change.level(),
                    () -> current(token, nvr, change) && api.equals(nvr.getApiClient()))) {
                return "REFUSED";
            }
            return matches(change, client.getSiren(id), id) ? "REPORTED" : "UNCONFIRMED";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | ExecutionException | TimeoutException | RuntimeException e) {
            logger.debug("Siren {} could not be verified ({})", change.operation(), e.getClass().getSimpleName());
        }
        return attempted ? "UNCONFIRMED" : "REFUSED";
    }

    private synchronized void submit(long token, UnifiProtectNVRHandler nvr, Change change) {
        if (token != generation || !active) {
            return;
        }
        if (busy) {
            // A fresh stop supersedes an unsent play, or follows a play already on the wire.
            if ("STOP".equals(change.operation()) && !stopping && nextStop == null) {
                nextStop = change;
            } else {
                result(change.operation(), "BUSY");
            }
            return;
        }
        busy = true;
        stopping = "STOP".equals(change.operation());
        scheduler.execute(() -> {
            String outcome = execute(token, nvr, change);
            synchronized (this) {
                if (token != generation || !active) {
                    return;
                }
                busy = false;
                stopping = false;
                Change stop = nextStop;
                nextStop = null;
                result(change.operation(), outcome);
                if (stop != null) {
                    submit(token, nvr, stop);
                }
            }
            nvr.requestTelemetry();
        });
    }

    private void result(String operation, String status) {
        updateState("command-result", new StringType(operation + "|" + status + "|" + System.currentTimeMillis()));
    }

    @Override
    public void handleCommand(ChannelUID uid, Command command) {
        long token = generation;
        Bridge parent = getBridge();
        if (command instanceof RefreshType) {
            if (parent != null && parent.getHandler() instanceof UnifiProtectNVRHandler nvr) {
                nvr.requestTelemetry();
            }
            return;
        }
        if (!active || !"siren".equals(getThing().getThingTypeUID().getId())
                || !Set.of("alarm-signal", "set-volume").contains(uid.getId())) {
            return;
        }
        Change edit = change(uid.getId(), command);
        if (edit != null && parent != null && parent.getHandler() instanceof UnifiProtectNVRHandler nvr
                && available(token, nvr, edit)) {
            submit(token, nvr, edit);
        } else {
            result(uid.getId(), "REFUSED");
        }
    }

    synchronized void pressed(@Nullable String name) {
        if (active && "fob".equals(getThing().getThingTypeUID().getId()) && name != null
                && Set.of("function", "alarmHubButton", "arm", "disarm", "night", "panic", "left", "right", "input1",
                        "input2", "main").contains(name))
            triggerChannel("button", name);
    }

    synchronized void observe(String type, @Nullable JsonObject row) {
        if (!active)
            return;
        if (row == null) {
            getThing().getChannels().stream().filter(ch -> !"button".equals(ch.getUID().getId()))
                    .forEach(c -> updateState(c.getUID(), UnDefType.UNDEF));
            updateStatus(ThingStatusDetail.COMMUNICATION_ERROR);
            return;
        }
        ProtectTelemetry.publish(type, row, true, false, this::updateState);
        updateStatus(
                "CONNECTED".equals(ProtectTelemetry.string(row, "state")) ? ThingStatus.ONLINE : ThingStatus.OFFLINE);
    }
}
