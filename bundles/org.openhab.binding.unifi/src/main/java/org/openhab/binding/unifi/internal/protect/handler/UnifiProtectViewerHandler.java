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

import static org.openhab.binding.unifi.internal.protect.UnifiProtectBindingConstants.DEVICE_ID;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.binding.unifi.internal.protect.api.hybrid.UniFiProtectHybridClient;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Protect Intercom Viewer. Each update is a single supported leaf followed by a full read.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
public class UnifiProtectViewerHandler extends BaseThingHandler {
    private static final Map<String, String> WRITABLE = Map.of("system-volume", "volumeSettings.systemVolume",
            "call-volume", "volumeSettings.callVolume", "brightness", "brightnessSettings.brightness",
            "auto-brightness", "brightnessSettings.autoBrightness", "weather", "interfaceSettings.showWeather",
            "camera-feeds", "cameraFeedSettings.enabled", "continuous-monitoring", "enableContinuousMonitoring");
    private static final Set<String> PERCENT = Set.of("system-volume", "call-volume", "brightness");
    private static final List<String> STATUS = List.of("arm-control", "arm-profile-count", "camera-count", "firmware",
            "firmware-status", "updating", "arm-blocked", "stream-limit", "last-seen", "last-refresh");
    private @Nullable ScheduledFuture<?> poll;
    private String deviceId = "";
    private long epoch;
    private boolean running;
    private boolean busy;
    private final java.util.LinkedHashMap<String, Change> pending = new java.util.LinkedHashMap<>();
    private @Nullable Guard guard;

    record Guard(Set<String> ids, int armed, int disarmed) {
        boolean allows(List<ExternalArmProfile> rows, int level) {
            if (ids.isEmpty() || rows.size() != ids.size()
                    || !ids.equals(rows.stream().map(ExternalArmProfile::id).collect(Collectors.toSet()))) {
                return false;
            }
            int active = 0;
            for (var row : rows) {
                switch (row.state()) {
                    case ARMING:
                        return false;
                    case ARMED, BREACHING, BREACHED:
                        active++;
                        break;
                    case DISARMED:
                        break;
                }
            }
            return active == 0 ? level == disarmed : active == 1 && level == armed;
        }
    }

    record Change(String channel, Object value, long start) {
        Map<String, Object> patch() {
            String[] path = java.util.Objects.requireNonNull(WRITABLE.get(channel)).split("[.]");
            return Map.of(path[0], path.length == 1 ? value : Map.of(path[1], value));
        }
    }

    public UnifiProtectViewerHandler(Thing thing) {
        super(thing);
    }

    static @Nullable Change change(String channel, Command command) {
        if (!WRITABLE.containsKey(channel))
            return null;
        if (PERCENT.contains(channel)) {
            if (command instanceof PercentType p && p.doubleValue() == p.intValue() && p.intValue() >= 0
                    && p.intValue() <= 100) {
                return new Change(channel, p.intValue(), System.nanoTime());
            }
            return null;
        }
        return command instanceof OnOffType flag ? new Change(channel, flag == OnOffType.ON, System.nanoTime()) : null;
    }

    private static @Nullable JsonElement leaf(JsonObject v, String path) {
        JsonElement e = v;
        for (String k : path.split("[.]")) {
            if (!e.isJsonObject() || !e.getAsJsonObject().has(k))
                return null;
            e = e.getAsJsonObject().get(k);
        }
        return e.isJsonNull() ? null : e;
    }

    private static boolean yes(JsonObject v, String path) {
        var e = leaf(v, path);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
    }

    private static String text(JsonObject v, String field) {
        var e = leaf(v, field);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : "";
    }

    static boolean matches(JsonObject v, String id) {
        return id.equals(text(v, "id")) && "viewer".equals(text(v, "modelKey"))
                && "UA-Intercom-Viewer".equals(text(v, "type")) && yes(v, "isAdopted") && !yes(v, "isAdoptedByOther");
    }

    static boolean connected(JsonObject v) {
        return "CONNECTED".equals(text(v, "state")) && yes(v, "isConnected") && !yes(v, "isRebooting")
                && !yes(v, "isRestoring") && !yes(v, "isAdopting");
    }

    static State setting(JsonObject v, String channel) {
        String capability = switch (channel) {
            case "system-volume", "call-volume" -> "supportAdjustSpeakerVolume";
            case "brightness", "auto-brightness" -> "supportAdjustBrightness";
            case "weather" -> "supportWeather";
            case "camera-feeds" -> "supportCameraFeeds";
            default -> "";
        };
        if (!capability.isEmpty() && !yes(v, "featureFlags." + capability))
            return UnDefType.UNDEF;
        var e = leaf(v, java.util.Objects.requireNonNull(WRITABLE.get(channel)));
        if (e == null || !e.isJsonPrimitive())
            return UnDefType.UNDEF;
        if (!PERCENT.contains(channel))
            return e.getAsJsonPrimitive().isBoolean() ? OnOffType.from(e.getAsBoolean()) : UnDefType.UNDEF;
        if (e.getAsJsonPrimitive().isNumber() && e.getAsDouble() >= 0 && e.getAsDouble() <= 100
                && e.getAsDouble() == e.getAsInt())
            return new PercentType(e.getAsInt());
        return UnDefType.UNDEF;
    }

    private void flag(JsonObject v, String channel, String field) {
        var e = leaf(v, field);
        updateState(channel,
                e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()
                        ? OnOffType.from(e.getAsBoolean())
                        : UnDefType.UNDEF);
    }

    private void count(JsonObject v, String channel, String field) {
        var e = leaf(v, field);
        updateState(channel,
                e != null && e.isJsonArray() ? new DecimalType(e.getAsJsonArray().size()) : UnDefType.UNDEF);
    }

    private void publish(JsonObject v) {
        flag(v, "connected", "isConnected");
        flag(v, "arm-control", "armControlSettings.enabled");
        flag(v, "arm-blocked", "isBlockedByArmMode");
        String fwState = text(v, "fwUpdateState");
        updateState("firmware-status", fwState.isBlank() ? UnDefType.UNDEF : new StringType(fwState));
        flag(v, "updating", "isUpdating");
        count(v, "arm-profile-count", "armControlSettings.armProfileIds");
        count(v, "camera-count", "cameraFeedSettings.cameraIds");
        String firmware = text(v, "firmwareVersion");
        updateState("firmware", firmware.isBlank() ? UnDefType.UNDEF : new StringType(firmware));
        var limit = leaf(v, "streamLimit");
        updateState("stream-limit",
                limit != null && limit.isJsonPrimitive() && limit.getAsJsonPrimitive().isNumber()
                        ? new DecimalType(limit.getAsNumber())
                        : UnDefType.UNDEF);
        var seen = leaf(v, "lastSeen");
        updateState("last-seen",
                seen != null && seen.isJsonPrimitive() && seen.getAsJsonPrimitive().isNumber() && seen.getAsLong() > 0
                        ? new DateTimeType(java.time.Instant.ofEpochMilli(seen.getAsLong()))
                        : UnDefType.UNDEF);
        for (String key : WRITABLE.keySet()) {
            updateState(key, connected(v) ? setting(v, key) : UnDefType.UNDEF);
        }
        updateStatus(connected(v) ? ThingStatus.ONLINE : ThingStatus.OFFLINE);
        updateState("last-refresh", new DateTimeType(ZonedDateTime.now()));
    }

    private void unavailable(ThingStatusDetail detail) {
        WRITABLE.keySet().forEach(k -> updateState(k, UnDefType.UNDEF));
        STATUS.forEach(k -> updateState(k, UnDefType.UNDEF));
        updateState("connected", UnDefType.UNDEF);
        updateStatus(detail);
    }

    @Override
    public synchronized void initialize() {
        stop();
        Object id = getConfig().get(DEVICE_ID);
        if (!(id instanceof String value) || !value.matches("[a-zA-Z0-9_-]+")) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR);
            return;
        }
        deviceId = value;
        guard = null;
        Object ids = getConfig().get("alarmProfileIds");
        if (ids != null && !ids.toString().isBlank()) {
            try {
                String[] list = ids.toString().split(",", -1);
                if (!Arrays.stream(list).allMatch(k -> k.matches("[A-Za-z0-9_-]+")))
                    throw new IllegalArgumentException();
                int high = Integer.parseInt(String.valueOf(getConfig().get("armedVolume")));
                int low = Integer.parseInt(String.valueOf(getConfig().get("disarmedVolume")));
                if (high < 0 || high > 100 || low < 0 || low > 100)
                    throw new IllegalArgumentException();
                guard = new Guard(Set.of(list), high, low);
            } catch (IllegalArgumentException e) {
                updateStatus(ThingStatusDetail.CONFIGURATION_ERROR);
                return;
            }
        }
        running = true;
        updateStatus(ThingStatus.UNKNOWN);
        long token = epoch;
        poll = scheduler.scheduleWithFixedDelay(() -> start(token, null), 0, 15, TimeUnit.SECONDS);
    }

    private void stop() {
        running = false;
        epoch++;
        pending.clear();
        busy = false;
        ScheduledFuture<?> old = poll;
        poll = null;
        if (old != null)
            old.cancel(false);
    }

    @Override
    public synchronized void dispose() {
        stop();
        super.dispose();
    }

    @Override
    public synchronized void bridgeStatusChanged(ThingStatusInfo info) {
        if (!running)
            return;
        if (info.getStatus() == ThingStatus.ONLINE) {
            initialize();
        } else {
            stop();
            running = true;
            unavailable(ThingStatusDetail.BRIDGE_OFFLINE);
        }
    }

    @Override
    public synchronized void handleCommand(ChannelUID uid, Command command) {
        if (!running || poll == null)
            return;
        long token = epoch;
        Change edit = change(uid.getId(), command);
        if (command == RefreshType.REFRESH || (edit != null && Boolean.TRUE.equals(getConfig().get("allowCommands")))) {
            scheduler.execute(() -> start(token, edit));
        }
    }

    private @Nullable UniFiProtectHybridClient client() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getStatus() == ThingStatus.ONLINE
                && bridge.getHandler() instanceof UnifiProtectNVRHandler nvr) {
            return nvr.getApiClient();
        }
        return null;
    }

    private synchronized void start(long token, @Nullable Change edit) {
        if (!running || token != epoch || poll == null)
            return;
        if (busy) {
            if (edit != null)
                pending.put(edit.channel(), edit);
            return;
        }
        var api = client();
        if (api == null) {
            unavailable(ThingStatusDetail.BRIDGE_OFFLINE);
            return;
        }
        busy = true;
        String id = deviceId;
        Guard policy = guard;
        try {
            var read = read(api, id);
            if (edit != null) {
                read = read.thenComposeAsync(v -> {
                    if (!matches(v, id) || !connected(v) || yes(v, "isUpdating")
                            || setting(v, edit.channel()) == UnDefType.UNDEF) {
                        return CompletableFuture.completedFuture(v);
                    }
                    if ("system-volume".equals(edit.channel()) && policy != null) {
                        try {
                            if (!yes(v, "armControlSettings.enabled") || !policy
                                    .allows(api.getPublicClient().listExternalArmProfiles(), (Integer) edit.value())) {
                                return CompletableFuture.completedFuture(v);
                            }
                        } catch (IOException ex) {
                            throw new CompletionException(ex);
                        }
                    }
                    synchronized (this) {
                        if (!running || epoch != token || !api.equals(client()) || pending.containsKey(edit.channel())
                                || System.nanoTime() - edit.start() > TimeUnit.SECONDS.toNanos(3)) {
                            return CompletableFuture.completedFuture(v);
                        }
                        return api.getPrivateClient().updateDevice("viewer", id, edit.patch(), JsonObject.class)
                                .handle((body, error) -> error).thenCompose(error -> read(api, id));
                    }
                }, scheduler);
            }
            read.whenComplete((v, error) -> finish(token, api, error == null ? v : null));
        } catch (RuntimeException e) {
            finish(token, api, null);
        }
    }

    private CompletableFuture<JsonObject> read(UniFiProtectHybridClient api, String id) {
        return api.getPrivateClient().apiRequest(HttpMethod.GET, "viewers/" + id, null, JsonObject.class);
    }

    private synchronized void finish(long token, UniFiProtectHybridClient api, @Nullable JsonObject v) {
        if (!running || epoch != token)
            return;
        busy = false;
        Change next = pending.isEmpty() ? null : pending.remove(pending.firstEntry().getKey());
        if (v == null || !api.equals(client()) || !matches(v, deviceId)) {
            pending.clear();
            unavailable(ThingStatusDetail.COMMUNICATION_ERROR);
            return;
        }
        publish(v);
        if (!connected(v))
            pending.clear();
        if (next != null && connected(v))
            scheduler.execute(() -> start(token, next));
    }
}
